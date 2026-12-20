package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.chat.repository.PlaceSearchRepository.PlaceDocument;
import com.tukorea.gdgoc.koready.domain.place.dto.PlaceSummary;
import com.tukorea.gdgoc.koready.domain.place.entity.FeeType;
import com.tukorea.gdgoc.koready.domain.place.entity.Place;
import com.tukorea.gdgoc.koready.domain.place.repository.PlaceOpeningHourRepository;
import com.tukorea.gdgoc.koready.domain.place.repository.PlaceRepository;
import com.tukorea.gdgoc.koready.domain.place.service.OpeningHours;
import com.tukorea.gdgoc.koready.global.web.Language;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 찾은 장소에 LLM이 답할 때 쓸 사실(운영시간·요금·예약 안내)을 붙인다 */
@Component
@RequiredArgsConstructor
class ChatPlaceReader {

	/** 소개·운영시간·요금 원문이 긴 장소가 있어 LLM에 보내는 길이를 자른다 */
	private static final int MAX_CONTENT_LENGTH = 1000;
	private static final int MAX_FACT_LENGTH = 200;
	/** TourAPI 음식점 소개정보의 예약 안내 ("가능", "전화" 등) */
	private static final String RESERVATION_FIELD = "reservationfood";

	private final PlaceRepository places;
	private final PlaceOpeningHourRepository openingHours;
	private final JsonMapper jsonMapper;

	/** 찾은 순서대로 준다 */
	@Transactional(readOnly = true)
	public List<ChatPlace> read(List<PlaceDocument> documents, Language language, LocalDateTime now) {
		Map<Long, Place> found = places.findAllById(documents.stream().map(PlaceDocument::placeId).toList()).stream()
				.collect(Collectors.toMap(Place::getId, Function.identity()));
		Map<Long, OpeningHours> hours = OpeningHours.byPlace(found.values(), openingHours);
		return documents.stream()
				.map(document -> {
					Place place = found.get(document.placeId());
					OpeningHours placeHours = hours.get(place.getId());
					return new ChatPlace(PlaceSummary.of(place, language), placeHours, place.getStayMinutes(),
							facts(place, document.content(), placeHours.now(now)));
				})
				.toList();
	}

	private String facts(Place place, String content, OpeningHours.Now now) {
		StringBuilder facts = new StringBuilder(cut(content, MAX_CONTENT_LENGTH));
		append(facts, "운영시간", place.getHoursTextKo());
		append(facts, "쉬는 날", place.getRestTextKo());
		append(facts, "지금", switch (now.status()) {
			case OPEN -> "운영 중" + (now.closesAt() == null ? "" : ", " + now.closesAt() + "까지");
			case BREAK -> "쉬는 시간";
			case CLOSED -> "운영 안 함";
			case UNKNOWN -> null;
		});
		append(facts, "요금", place.getFeeType() == FeeType.FREE ? "무료" : place.getFeeTextKo());
		append(facts, "예약 안내", reservation(place));
		return facts.toString();
	}

	private String reservation(Place place) {
		if (place.getIntroRaw() == null) {
			return null;
		}
		JsonNode value = jsonMapper.readTree(place.getIntroRaw()).path(RESERVATION_FIELD);
		return value.isString() ? value.stringValue() : null;
	}

	private static void append(StringBuilder facts, String label, String value) {
		if (value != null && !value.isBlank()) {
			facts.append("\n  ").append(label).append(": ").append(cut(value.strip().replaceAll("\\s+", " "), MAX_FACT_LENGTH));
		}
	}

	private static String cut(String text, int length) {
		return text.length() <= length ? text : text.substring(0, length) + "…";
	}
}
