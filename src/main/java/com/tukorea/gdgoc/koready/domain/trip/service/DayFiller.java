package com.tukorea.gdgoc.koready.domain.trip.service;

import com.tukorea.gdgoc.koready.domain.candidate.config.CandidateProperties;
import com.tukorea.gdgoc.koready.domain.meta.entity.Category;
import com.tukorea.gdgoc.koready.domain.place.entity.HoursType;
import com.tukorea.gdgoc.koready.domain.trip.config.RouteProperties;
import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import com.tukorea.gdgoc.koready.domain.trip.service.DayTimeline.Slot;
import com.tukorea.gdgoc.koready.domain.trip.service.DayTimeline.Timed;
import com.tukorea.gdgoc.koready.domain.trip.service.RoutePlanner.Budget;
import com.tukorea.gdgoc.koready.domain.trip.service.RoutePlanner.Kind;
import com.tukorea.gdgoc.koready.domain.trip.service.RoutePlanner.Stop;
import com.tukorea.gdgoc.koready.global.dto.LatLng;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 담은 장소로 짠 하루의 빈 곳을 채운다: 식사 전에 남는 시간은 추천 장소로, 정하지 않은 식사 자리는 가까운 음식점으로.
 * 담은 장소의 순서는 바꾸지 않고, 지킬 수 없는 하루가 되는 것은 넣지 않는다.
 */
@Component
@RequiredArgsConstructor
class DayFiller {

	/** 하루에 자동으로 채우는 카페 수 (음식 카테고리만 고른 여행이 카페로만 차지 않게) */
	private static final int MAX_CAFES_PER_DAY = 1;

	private final DayTimeline timeline;
	private final RouteProperties properties;
	private final CandidateProperties candidateProperties;

	/**
	 * 식사 전에 기다리는 시간을 추천 장소로 채운다. 날마다 한 곳씩 돌아가며 넣어 앞 날짜가 좋은 장소를 다 가져가지 않게 한다.
	 * 하루 장소가 권장 최대가 되거나, 더 넣으면 식사가 기다리던 시간보다 더 늦어지면 멈춘다. 저녁 식사 뒤는 {@link #fillEvenings}가 채운다.
	 * 희망 예산이 있으면 아직 동선에 없는 고른 카테고리의 장소를, 그다음 돈을 쓰는 장소를 먼저 넣되, 하루 예산을 넘기게 되는 장소는
	 * 넣지 않는다.
	 *
	 * @param budget 희망 예산. 정하지 않았으면 null이고 지출을 보지 않는다
	 */
	void fillSpareTime(LatLng stay, List<LocalDate> dates, List<List<Slot>> days, List<Stop> recommended,
			Budget budget) {
		Set<Long> used = new HashSet<>();
		days.forEach(day -> markUsed(day, used));
		boolean filled = true;
		while (filled) {
			filled = false;
			for (int d = 0; d < days.size(); d++) {
				List<Stop> left = recommended.stream().filter(stop -> !used.contains(stop.placeId())).toList();
				List<Slot> day = budget == null ? null
						: withOneMore(stay, dates.get(d), days.get(d), ofMissingCategories(left, days, budget), budget);
				if (day == null) {
					day = withOneMore(stay, dates.get(d), days.get(d), left, budget);
				}
				if (day != null) {
					days.set(d, day);
					markUsed(day, used);
					filled = true;
				}
			}
		}
	}

	/** 여행에서 골랐지만 아직 어느 날에도 없는 카테고리의 장소. 음식은 식사 자리에 늘 들어가 카페는 뺀다 */
	private static List<Stop> ofMissingCategories(List<Stop> stops, List<List<Slot>> days, Budget budget) {
		Set<String> present = new HashSet<>();
		days.forEach(day -> day.stream()
				.filter(slot -> !slot.isReserved())
				.forEach(slot -> present.add(slot.stop().category())));
		return stops.stream()
				.filter(stop -> stop.kind() == Kind.SIGHT && budget.chosenCategories().contains(stop.category())
						&& !present.contains(stop.category()))
				.toList();
	}

	private static void markUsed(List<Slot> day, Set<Long> used) {
		day.stream().filter(slot -> !slot.isReserved()).forEach(slot -> used.add(slot.stop().placeId()));
	}

	/** 기다리는 식사 앞에 추천 장소 한 곳을 넣은 하루. 넣을 곳이 없으면 null이다 */
	private List<Slot> withOneMore(LatLng stay, LocalDate date, List<Slot> day, List<Stop> recommended,
			Budget budget) {
		if (day.stream().filter(slot -> slot.meal() == null).count() >= candidateProperties.recommendedMaxPerDay()) {
			return null;
		}
		List<Stop> allowed = withinCafeLimit(day, recommended);
		List<Timed> current = timeline.schedule(stay, date, day);
		int segmentStart = 0;
		for (int i = 0; i < day.size(); i++) {
			if (day.get(i).meal() == null) {
				continue;
			}
			if (current.get(i).waitMinutes() > 0) {
				List<Slot> filled = fillBefore(stay, date, day, segmentStart, i, current.get(i), allowed, budget);
				if (filled != null) {
					return filled;
				}
			}
			segmentStart = i + 1;
		}
		return null;
	}

	private static List<Stop> withinCafeLimit(List<Slot> day, List<Stop> stops) {
		boolean cafeAllowed = day.stream()
				.filter(slot -> !slot.isReserved() && slot.stop().kind() == Kind.CAFE)
				.count() < MAX_CAFES_PER_DAY;
		return stops.stream().filter(stop -> cafeAllowed || stop.kind() != Kind.CAFE).toList();
	}

	/**
	 * 희망 예산이 남는 날은 저녁 식사 뒤에 추천 장소를 한 곳 더 넣는다. 음식점을 정한 뒤에 부른다 (저녁 자리의 위치가 있어야 한다).
	 * 저녁이 일정의 끝이고 하루 최대 수에 자리가 있는 날만 채운다. 밤에 닫혀 있을 수 있는 운영시간 확인 필요 장소와
	 * 어두우면 위험할 수 있는 자연관광은 넣지 않는다.
	 */
	void fillEvenings(LatLng stay, List<LocalDate> dates, List<List<Slot>> days, List<Stop> recommended,
			Budget budget) {
		if (budget == null) {
			return;
		}
		Set<Long> used = new HashSet<>();
		days.forEach(day -> markUsed(day, used));
		for (int d = 0; d < days.size(); d++) {
			List<Slot> day = days.get(d);
			if (day.isEmpty() || day.getLast().meal() != MealType.DINNER
					|| day.stream().filter(slot -> slot.meal() == null).count() >= candidateProperties.maxPerDay()) {
				continue;
			}
			List<Stop> open = withinCafeLimit(day, recommended).stream()
					.filter(stop -> !used.contains(stop.placeId()) && stop.hours().type() != HoursType.UNKNOWN
							&& !Category.NA.name().equals(stop.category()))
					.toList();
			List<Slot> filled = withEvening(stay, dates.get(d), day, ofMissingCategories(open, days, budget), budget);
			if (filled == null) {
				filled = withEvening(stay, dates.get(d), day, open, budget);
			}
			if (filled != null) {
				days.set(d, filled);
				markUsed(filled, used);
			}
		}
	}

	/** 저녁 식사 뒤에 점수가 가장 높은 장소를 붙인 하루. 하루 예산 안에서 넣을 곳이 없으면 null이다 */
	private List<Slot> withEvening(LatLng stay, LocalDate date, List<Slot> day, List<Stop> stops, Budget budget) {
		int at = day.size();
		int spent = spentKrw(day);
		List<Slot> best = null;
		double bestScore = Double.NEGATIVE_INFINITY;
		for (Stop stop : stops) {
			List<Slot> candidate = with(day, at, stop);
			int total = spentKrw(candidate);
			List<Timed> timed = budget.dailyBaseKrw() + total > budget.perDayKrw() ? null
					: timeline.schedule(stay, date, candidate);
			if (timed == null) {
				continue;
			}
			double score = score(stay, candidate, at, timed.get(at).waitMinutes()) + spendScore(total - spent);
			if (score > bestScore) {
				best = candidate;
				bestScore = score;
			}
		}
		return best;
	}

	/** 예산 안에서 더 쓰는 만큼을 인기도 신호로 친다 */
	private double spendScore(int addedKrw) {
		return (double) addedKrw / properties.budgetSignalKrw() * candidateProperties.signalWeightM();
	}

	/** 앞 식사 다음({@code from})부터 기다리는 식사({@code mealAt}) 앞까지에서 점수가 가장 높은 장소와 자리 */
	private List<Slot> fillBefore(LatLng stay, LocalDate date, List<Slot> day, int from, int mealAt, Timed meal,
			List<Stop> recommended, Budget budget) {
		int spent = spentKrw(day);
		List<Slot> best = null;
		double bestScore = Double.NEGATIVE_INFINITY;
		for (Stop stop : recommended) {
			int added = budget == null ? 0 : spentKrw(with(day, from, stop)) - spent;
			if (added > 0 && budget.dailyBaseKrw() + spent + added > budget.perDayKrw()) {
				continue;
			}
			for (int at = from; at <= mealAt; at++) {
				List<Slot> candidate = with(day, at, stop);
				List<Timed> timed = timeline.schedule(stay, date, candidate);
				if (timed == null || timed.get(mealAt + 1).arrive() - meal.arrive() > meal.waitMinutes()) {
					continue;
				}
				double score = score(stay, candidate, at, timed.get(at).waitMinutes()) + spendScore(added);
				if (score > bestScore) {
					best = candidate;
					bestScore = score;
				}
			}
		}
		return best;
	}

	private static List<Slot> with(List<Slot> day, int at, Stop stop) {
		List<Slot> added = new ArrayList<>(day);
		added.add(at, Slot.of(stop));
		return added;
	}

	/** 그날 장소들에 드는 돈 (식사 자리 제외. 두 끼 식비는 예산의 하루 기본값에 있다) */
	private static int spentKrw(List<Slot> day) {
		return PlaceSpending.Spend.ofDay(day.stream()
				.filter(slot -> slot.meal() == null)
				.map(slot -> slot.stop().spend())
				.toList());
	}

	/**
	 * 추천 순위와 같은 저울(인기도 신호 개수 × 설정 거리 − 거리)에 숙소 거리 대신 돌아가는 거리의 절반을 쓴다
	 * (장소가 없는 날이면 숙소 거리와 같다). 여는 시각을 기다리는 시간은 그동안 걸을 거리로 친다.
	 */
	private double score(LatLng stay, List<Slot> day, int at, int waitMinutes) {
		Stop stop = day.get(at).stop();
		LatLng before = before(stay, day, at);
		LatLng after = after(stay, day, at);
		double detour = distance(before, stop.location()) + distance(stop.location(), after) - distance(before, after);
		return stop.signalCount() * (double) candidateProperties.signalWeightM() - detour / 2
				- waitMinutes * properties.walkMetersPerMinute();
	}

	/**
	 * 정하지 않은 식사 자리에 앞뒤 장소(없으면 숙소)에서 가까운 음식점을 넣는다. 인기도 신호가 많은 곳, 같으면 가까운 곳이고
	 * 한 여행에서 같은 음식점을 두 번 넣지 않는다. 넣을 곳이 없는 식사 자리는 뺀다.
	 *
	 * @param restaurantsNear 주어진 위치들 근처의 음식점
	 */
	void seatMeals(LatLng stay, List<LocalDate> dates, List<List<Slot>> days,
			Function<List<LatLng>, List<Stop>> restaurantsNear) {
		Set<LatLng> anchors = new HashSet<>();
		Set<Long> used = new HashSet<>();
		for (List<Slot> day : days) {
			markUsed(day, used);
			for (int i = 0; i < day.size(); i++) {
				if (day.get(i).isReserved()) {
					anchors.add(before(stay, day, i));
					anchors.add(after(stay, day, i));
				}
			}
		}
		if (anchors.isEmpty()) {
			return;
		}
		List<Stop> restaurants = restaurantsNear.apply(List.copyOf(anchors));
		for (int d = 0; d < days.size(); d++) {
			List<Slot> day = new ArrayList<>(days.get(d));
			for (int i = 0; i < day.size(); i++) {
				if (day.get(i).isReserved()) {
					seat(stay, dates.get(d), day, i, restaurants, used);
				}
			}
			day.removeIf(Slot::isReserved);
			days.set(d, day);
		}
	}

	private void seat(LatLng stay, LocalDate date, List<Slot> day, int at, List<Stop> restaurants, Set<Long> used) {
		LatLng before = before(stay, day, at);
		LatLng after = after(stay, day, at);
		Function<Stop, Double> nearest = stop -> Math.min(distance(before, stop.location()),
				distance(after, stop.location()));
		List<Stop> ranked = restaurants.stream()
				.filter(stop -> !used.contains(stop.placeId()) && nearest.apply(stop) <= properties.mealMaxDistanceM())
				.sorted(Comparator.comparingInt(Stop::signalCount).reversed()
						.thenComparing(nearest)
						.thenComparing(Stop::placeId))
				.toList();
		Slot reserved = day.get(at);
		for (Stop stop : ranked) {
			day.set(at, new Slot(stop, reserved.meal()));
			if (timeline.schedule(stay, date, day) != null) {
				used.add(stop.placeId());
				return;
			}
		}
		day.set(at, reserved);
	}

	/** 앞쪽에서 가장 가까운, 위치가 있는 자리. 없으면 숙소 */
	private static LatLng before(LatLng stay, List<Slot> day, int at) {
		for (int i = at - 1; i >= 0; i--) {
			if (!day.get(i).isReserved()) {
				return day.get(i).stop().location();
			}
		}
		return stay;
	}

	private static LatLng after(LatLng stay, List<Slot> day, int at) {
		for (int i = at + 1; i < day.size(); i++) {
			if (!day.get(i).isReserved()) {
				return day.get(i).stop().location();
			}
		}
		return stay;
	}

	private static double distance(LatLng a, LatLng b) {
		return EstimatedLegRouter.distanceMeters(a, b);
	}
}
