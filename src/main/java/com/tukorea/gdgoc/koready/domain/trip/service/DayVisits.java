package com.tukorea.gdgoc.koready.domain.trip.service;

import com.tukorea.gdgoc.koready.domain.trip.dto.TripDayResponse;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripDay;
import com.tukorea.gdgoc.koready.global.dto.LatLng;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * 하루에 들르는 곳과 도착 시각. 일정에 장소를 넣을 자리를 찾는다. 챗봇이 알려 주는 일자와 실제로 넣는 자리가 어긋나지 않게
 * 둘 다 이것으로 계산한다.
 */
public record DayVisits(LatLng stay, LocalDate date, List<Visit> visits) {

	/** @param meal 식사 자리인지 */
	public record Visit(LatLng location, LocalTime arriveTime, boolean meal) {
	}

	/**
	 * 장소를 넣을 자리.
	 *
	 * @param index 앞에 남는 항목 수 (0이면 맨 앞)
	 * @param detourM 넣어서 더 돌아가는 직선거리
	 */
	public record Insertion(int index, long detourM) {
	}

	public static DayVisits of(TripDayResponse day) {
		return new DayVisits(day.stay().location(), day.date(), day.items().stream()
				.map(item -> new Visit(item.place().location(), item.arriveTime(), item.mealType() != null))
				.toList());
	}

	static DayVisits of(TripDay day, LatLng stay) {
		return new DayVisits(stay, day.getTripDate(), day.getItems().stream()
				.map(item -> new Visit(LatLng.from(item.getPlace().getLocation()), item.getArriveTime(),
						item.getMealType() != null))
				.toList());
	}

	/** 하루 최대 장소 수와 견주는 장소 수. 동선 만들기처럼 식사 자리는 세지 않는다 */
	public long placeCount() {
		return visits.stream().filter(visit -> !visit.meal()).count();
	}

	/** 지금까지 도착한 항목 수 */
	public int arrivedBy(LocalDateTime now) {
		LocalDateTime arrival = date.atStartOfDay();
		for (int i = 0; i < visits.size(); i++) {
			// 시각만 저장돼 있어, 앞 항목보다 이르면 자정을 넘긴 것이다
			LocalDateTime sameDate = arrival.toLocalDate().atTime(visits.get(i).arriveTime());
			arrival = sameDate.isBefore(arrival) ? sameDate.plusDays(1) : sameDate;
			if (arrival.isAfter(now)) {
				return i;
			}
		}
		return visits.size();
	}

	/** 가장 덜 돌아가는 자리 (같으면 앞). 이미 도착한 항목보다 앞에는 넣지 않는다 */
	public Insertion leastDetour(LatLng place, LocalDateTime now) {
		Insertion best = null;
		for (int i = arrivedBy(now); i <= visits.size(); i++) {
			LatLng before = i == 0 ? stay : visits.get(i - 1).location();
			LatLng after = i == visits.size() ? stay : visits.get(i).location();
			long detour = Math.round(EstimatedLegRouter.distanceMeters(before, place)
					+ EstimatedLegRouter.distanceMeters(place, after)
					- EstimatedLegRouter.distanceMeters(before, after));
			if (best == null || detour < best.detourM()) {
				best = new Insertion(i, detour);
			}
		}
		return best;
	}
}
