package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.InTrip;
import com.tukorea.gdgoc.koready.domain.trip.dto.TripDayResponse;
import com.tukorea.gdgoc.koready.domain.trip.dto.TripResponse;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 질문한 사용자의 여행.
 *
 * @param days 일자별 일정. 동선을 만들기 전이면 비어 있다
 */
record ChatTrip(TripResponse trip, List<TripDayResponse> days) {

	/** 아직 도착하지 않은 첫 일정 항목. 여행 전이면 1일차 첫 항목이고, 남은 항목이 없으면 비어 있다 */
	Optional<TripDayResponse.Item> nextItem(LocalDateTime now) {
		for (TripDayResponse day : days) {
			LocalDateTime arrival = day.date().atStartOfDay();
			for (TripDayResponse.Item item : day.items()) {
				// 시각만 저장돼 있어, 앞 항목보다 이르면 자정을 넘긴 것이다
				LocalDateTime sameDate = arrival.toLocalDate().atTime(item.arriveTime());
				arrival = sameDate.isBefore(arrival) ? sameDate.plusDays(1) : sameDate;
				if (arrival.isAfter(now)) {
					return Optional.of(item);
				}
			}
		}
		return Optional.empty();
	}

	/** 일정에 있는 장소 */
	Set<Long> placeIds() {
		return days.stream()
				.flatMap(day -> day.items().stream())
				.map(item -> item.place().placeId())
				.collect(Collectors.toSet());
	}

	/** 그 장소가 있는 첫 일자. 없으면 null */
	InTrip find(Long placeId) {
		return days.stream()
				.filter(day -> day.items().stream().anyMatch(item -> item.place().placeId().equals(placeId)))
				.findFirst()
				.map(day -> new InTrip(day.dayNumber()))
				.orElse(null);
	}
}
