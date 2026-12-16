package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageRequest;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.RecommendedPlace;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.Reference;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.ReferenceType;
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
import com.tukorea.gdgoc.koready.global.dto.DisplayCurrency;
import com.tukorea.gdgoc.koready.global.dto.LatLng;
import com.tukorea.gdgoc.koready.global.util.SeoulTime;
import com.tukorea.gdgoc.koready.global.web.Language;
import com.tukorea.gdgoc.koready.infra.llm.LlmClient;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 챗봇 답변: 내 여행과 질문에 맞을 만한 장소를 찾아 LLM에 보내고, LLM이 고른 장소를 카드로 만든다.
 * LLM은 장소를 번호로만 고르고, 카드의 이름·거리·일정 포함은 서버가 채운다. 후보에 없는 번호는 버린다.
 * LLM을 기다리는 동안 DB 연결을 잡지 않게 이 클래스에는 트랜잭션을 두지 않는다 ({@code spring.jpa.open-in-view}도 끈다).
 */
@Service
@RequiredArgsConstructor
public class ChatService {

	private final TripService tripService;
	private final TripDayService tripDayService;
	private final ExchangeService exchangeService;
	private final PlaceSearchService placeSearchService;
	private final ChatPlaceReader placeReader;
	private final EstimatedLegRouter legRouter;
	private final LlmClient llmClient;
	private final ChatDailyLimit dailyLimit;
	private final Clock clock;

	/** 없는 여행·남의 여행이면 {@code 404 TRIP_NOT_FOUND}, 하루 한도를 넘으면 429, LLM이나 임베딩이 실패하면 503 */
	public ChatMessageResponse answer(Long userId, ChatMessageRequest request, Language language,
			DisplayCurrency currency) {
		ChatTrip trip = request.tripId() == null ? null : trip(userId, request.tripId(), language, currency);
		dailyLimit.count(userId);

		try {
			return answer(request, trip, language);
		} catch (RuntimeException e) {
			dailyLimit.cancel(userId);
			throw e;
		}
	}

	private ChatMessageResponse answer(ChatMessageRequest request, ChatTrip trip, Language language) {
		LocalDateTime now = LocalDateTime.now(clock);
		List<ChatPlace> places = placeReader.read(documents(request, trip, now.toLocalDate()), language, now);
		ChatAnswer answer = llmClient.ask(ChatPrompt.system(language), ChatPrompt.user(request, trip, places, now),
				ChatAnswer.class);

		return new ChatMessageResponse(answer.reply(), recommended(answer, places, trip, now),
				answer.suggestedQuestions().stream().limit(ChatPrompt.SUGGESTED_QUESTIONS).toList(),
				SeoulTime.of(clock.instant()));
	}

	/** 질문에 맞을 만한 장소와 내 일정의 장소. 행사는 남은 여행 기간에 여는 것만 찾는다 (여행이 없거나 끝났으면 오늘) */
	private List<PlaceDocument> documents(ChatMessageRequest request, ChatTrip trip, LocalDate today) {
		if (trip == null) {
			return placeSearchService.search(request.message(), recentTexts(request), today, today);
		}
		LocalDate startDate = latest(today, trip.trip().startDate());
		List<PlaceDocument> found = placeSearchService.search(request.message(), recentTexts(request), startDate,
				latest(startDate, trip.trip().endDate()));
		Set<Long> others = trip.placeIds();
		found.forEach(document -> others.remove(document.placeId()));
		return Stream.concat(found.stream(), placeSearchService.find(others).stream()).toList();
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

	/** "거기 몇 시까지 해?"처럼 앞 대화의 장소를 가리키는 질문에 쓸 마지막 질문과 답 */
	private static List<String> recentTexts(ChatMessageRequest request) {
		List<ChatMessageRequest.Turn> history = request.history();
		return history.subList(Math.max(0, history.size() - 2), history.size()).stream()
				.map(ChatMessageRequest.Turn::text)
				.toList();
	}

	private List<RecommendedPlace> recommended(ChatAnswer answer, List<ChatPlace> places, ChatTrip trip,
			LocalDateTime now) {
		Map<Long, PlaceSummary> candidates = places.stream()
				.map(ChatPlace::summary)
				.collect(Collectors.toMap(PlaceSummary::placeId, Function.identity()));
		Set<Long> used = new HashSet<>();
		return answer.places().stream()
				.filter(pick -> candidates.containsKey(pick.placeId()) && used.add(pick.placeId()))
				.limit(ChatPrompt.MAX_PLACES)
				.map(pick -> {
					PlaceSummary place = candidates.get(pick.placeId());
					return new RecommendedPlace(place, pick.summary(),
							pick.tags().stream().filter(Objects::nonNull).limit(ChatPrompt.MAX_TAGS).toList(),
							trip == null ? null : reference(trip, place, now),
							trip == null ? null : trip.find(place.placeId()));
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
