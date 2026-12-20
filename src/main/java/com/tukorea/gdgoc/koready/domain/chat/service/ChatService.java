package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageRequest;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.RecommendedPlace;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.Reference;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.ReferenceType;
import com.tukorea.gdgoc.koready.domain.chat.entity.ChatMessage;
import com.tukorea.gdgoc.koready.domain.chat.repository.ChatMessageRepository;
import com.tukorea.gdgoc.koready.domain.chat.repository.PlaceSearchRepository.PlaceDocument;
import com.tukorea.gdgoc.koready.domain.exchange.service.ExchangeService;
import com.tukorea.gdgoc.koready.domain.place.dto.PlaceSummary;
import com.tukorea.gdgoc.koready.domain.trip.dto.TripDayResponse;
import com.tukorea.gdgoc.koready.domain.trip.dto.TripResponse;
import com.tukorea.gdgoc.koready.domain.trip.entity.LegMode;
import com.tukorea.gdgoc.koready.domain.trip.service.EstimatedLegRouter;
import com.tukorea.gdgoc.koready.domain.trip.service.LegRoute;
import com.tukorea.gdgoc.koready.domain.trip.service.TripDayService;
import com.tukorea.gdgoc.koready.domain.trip.service.TripService;
import com.tukorea.gdgoc.koready.domain.user.repository.UserRepository;
import com.tukorea.gdgoc.koready.global.dto.DisplayCurrency;
import com.tukorea.gdgoc.koready.global.dto.LatLng;
import com.tukorea.gdgoc.koready.global.util.SeoulTime;
import com.tukorea.gdgoc.koready.global.web.Language;
import com.tukorea.gdgoc.koready.infra.llm.LlmClient;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 챗봇 답변: 내 여행과 질문에 맞을 만한 장소를 찾아 LLM에 보내고, LLM이 고른 장소를 카드로 만든다.
 * LLM은 장소를 번호로만 고르고, 카드의 이름·거리·일정 포함·넣을 일자는 서버가 채운다. 후보에 없는 번호는 버린다.
 * LLM을 기다리는 동안 DB 연결을 잡지 않게 이 클래스에는 트랜잭션을 두지 않는다 ({@code spring.jpa.open-in-view}도 끈다).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ChatService {

	private final TripService tripService;
	private final TripDayService tripDayService;
	private final ExchangeService exchangeService;
	private final PlaceSearchService placeSearchService;
	private final ChatPlaceReader placeReader;
	private final ChatDayFinder dayFinder;
	private final EstimatedLegRouter legRouter;
	private final LlmClient llmClient;
	private final ChatMessageRepository chatMessages;
	private final UserRepository users;
	private final ChatDailyLimit dailyLimit;
	private final Clock clock;

	/** 없는 여행·남의 여행이면 {@code 404 TRIP_NOT_FOUND}, 하루 한도를 넘으면 429, LLM이나 임베딩이 실패하면 503 */
	public ChatMessageResponse answer(Long userId, ChatMessageRequest request, Language language,
			DisplayCurrency currency) {
		ChatTrip trip = request.tripId() == null ? null : trip(userId, request.tripId(), language, currency);
		dailyLimit.count(userId);

		try {
			return answer(userId, request, trip, language);
		} catch (RuntimeException e) {
			dailyLimit.cancel(userId);
			throw e;
		}
	}

	private ChatMessageResponse answer(Long userId, ChatMessageRequest request, ChatTrip trip, Language language) {
		LocalDateTime now = LocalDateTime.now(clock);
		List<ChatMessage> history = request.conversationId() == null ? List.of()
				: chatMessages.findTop5ByUserIdAndConversationIdOrderByIdDesc(userId, request.conversationId()).reversed();
		List<ChatPlace> places = placeReader.read(documents(request.message(), history, trip, now.toLocalDate()),
				language, now);
		ChatAnswer answer = llmClient.ask(ChatPrompt.system(language),
				ChatPrompt.user(request.message(), history, trip, places, now), ChatAnswer.class);
		List<RecommendedPlace> recommended = recommended(answer, places, trip, now);
		String reply = answer.addToTrip() && !recommended.isEmpty() ? ChatAddGuide.reply(trip, recommended, language)
				: answer.reply();

		UUID conversationId = request.conversationId() == null ? UUID.randomUUID() : request.conversationId();
		save(new ChatMessage(users.getReferenceById(userId), conversationId, request.message(), reply,
				recommended.stream().map(place -> place.place().placeId()).toList()));
		return new ChatMessageResponse(conversationId, reply, recommended,
				answer.suggestedQuestions().stream().limit(ChatPrompt.SUGGESTED_QUESTIONS).toList(),
				SeoulTime.of(clock.instant()));
	}

	/** 저장하지 못해도 이미 받은 답은 준다 (다음 질문에서 이 대화를 모를 뿐이다) */
	private void save(ChatMessage message) {
		try {
			chatMessages.save(message);
		} catch (RuntimeException e) {
			log.warn("챗봇 대화를 저장하지 못했습니다: {}", e.getClass().getSimpleName());
		}
	}

	/**
	 * 질문에 맞을 만한 장소, 앞 대화에서 보여 준 장소("거기 몇 시까지 해?"), 내 일정의 장소.
	 * 행사는 남은 여행 기간에 여는 것만 찾는다 (여행이 없거나 끝났으면 오늘).
	 */
	private List<PlaceDocument> documents(String question, List<ChatMessage> history, ChatTrip trip, LocalDate today) {
		LocalDate startDate = trip == null ? today : latest(today, trip.trip().startDate());
		LocalDate endDate = trip == null ? today : latest(startDate, trip.trip().endDate());
		return Stream.of(
				placeSearchService.search(question, startDate, endDate),
				placeSearchService.searchHistory(history, startDate, endDate),
				trip == null ? List.<PlaceDocument>of() : placeSearchService.find(trip.placeIds()))
				.flatMap(List::stream)
				.collect(Collectors.toMap(PlaceDocument::placeId, Function.identity(), (first, same) -> first,
						LinkedHashMap::new))
				.values().stream().toList();
	}

	private static LocalDate latest(LocalDate a, LocalDate b) {
		return a.isAfter(b) ? a : b;
	}

	/** 표시 통화의 환율이 없으면 원화로 답한다 (챗봇이 운임 때문에 실패하지 않게) */
	private ChatTrip trip(Long userId, Long tripId, Language language, DisplayCurrency currency) {
		DisplayCurrency shown = exchangeService.findKrwPerUnit(currency).isPresent() ? currency : DisplayCurrency.KRW;
		TripResponse trip = tripService.get(userId, tripId, language, shown);
		List<TripDayResponse> days = !trip.routeCreated() ? List.of()
				: IntStream.rangeClosed(1, trip.days())
						.mapToObj(day -> tripDayService.getDay(userId, tripId, day, language, shown))
						.toList();
		return new ChatTrip(trip, days);
	}

	private List<RecommendedPlace> recommended(ChatAnswer answer, List<ChatPlace> places, ChatTrip trip,
			LocalDateTime now) {
		Map<Long, ChatPlace> candidates = places.stream()
				.collect(Collectors.toMap(place -> place.summary().placeId(), Function.identity()));
		Set<Long> used = new HashSet<>();
		return answer.places().stream()
				.filter(pick -> candidates.containsKey(pick.placeId()) && used.add(pick.placeId()))
				.limit(ChatPrompt.MAX_PLACES)
				.map(pick -> {
					ChatPlace candidate = candidates.get(pick.placeId());
					PlaceSummary place = candidate.summary();
					return new RecommendedPlace(place, pick.summary(),
							pick.tags().stream().filter(Objects::nonNull).limit(ChatPrompt.MAX_TAGS).toList(),
							trip == null ? null : reference(trip, place, now),
							trip == null ? null : trip.find(place.placeId()),
							trip == null ? null : dayFinder.find(trip, candidate, now));
				})
				.toList();
	}

	private Reference reference(ChatTrip trip, PlaceSummary place, LocalDateTime now) {
		return trip.nextItem(now)
				.map(item -> reference(ReferenceType.NEXT_ITEM, item.place().name(), item.place().location(), place))
				.orElseGet(() -> reference(ReferenceType.STAY, trip.trip().stay().name(), trip.trip().stay().location(),
						place));
	}

	private Reference reference(ReferenceType type, String label, LatLng from, PlaceSummary place) {
		LegRoute route = legRouter.route(from, place.location());
		return new Reference(type, label, route.distanceM(),
				route.mode() == LegMode.WALK ? route.durationMinutes() : null);
	}
}
