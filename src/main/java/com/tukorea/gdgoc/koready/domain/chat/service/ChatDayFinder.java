package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.candidate.config.CandidateProperties;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.AddTo;
import com.tukorea.gdgoc.koready.domain.place.service.OpeningHours;
import com.tukorea.gdgoc.koready.domain.trip.config.RouteProperties;
import com.tukorea.gdgoc.koready.domain.trip.service.DayVisits;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 추천 장소를 일정에 바로 추가할 일자를 고른다 */
@Component
@RequiredArgsConstructor
class ChatDayFinder {

	private final CandidateProperties candidateProperties;
	private final RouteProperties routeProperties;

	/**
	 * 그 장소가 열고 자리가 남은 앞으로의 일자 중 가장 덜 돌아가는 날 (같으면 이른 날).
	 * 이미 일정에 있거나 그런 일자가 없으면 null
	 */
	AddTo find(ChatTrip trip, ChatPlace place, LocalDateTime now) {
		if (trip.find(place.summary().placeId()) != null) {
			return null;
		}
		return trip.days().stream()
				.map(day -> new Option(day.dayNumber(), DayVisits.of(day)))
				.filter(option -> option.visits().placeCount() < candidateProperties.maxPerDay()
						&& canVisit(place, option.visits().date(), now))
				.min(Comparator.comparingLong(
						option -> option.visits().leastDetour(place.summary().location(), now).detourM()))
				.map(option -> new AddTo(option.dayNumber()))
				.orElse(null);
	}

	/** 오늘이면 지금부터 하루 끝 시각까지 머물 시간이 남아 있어야 한다 */
	private boolean canVisit(ChatPlace place, LocalDate date, LocalDateTime now) {
		if (!date.equals(now.toLocalDate())) {
			return date.isAfter(now.toLocalDate()) && place.hours().opensOn(date);
		}
		Integer start = place.hours().earliestStart(date, OpeningHours.minutes(now.toLocalTime()), place.stayMinutes());
		return start != null && start + place.stayMinutes() <= OpeningHours.minutes(routeProperties.dayEnd());
	}

	private record Option(int dayNumber, DayVisits visits) {
	}
}
