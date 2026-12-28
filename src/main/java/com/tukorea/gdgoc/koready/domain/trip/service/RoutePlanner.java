package com.tukorea.gdgoc.koready.domain.trip.service;

import com.tukorea.gdgoc.koready.domain.candidate.config.CandidateProperties;
import com.tukorea.gdgoc.koready.domain.place.service.OpeningHours;
import com.tukorea.gdgoc.koready.domain.trip.config.RouteProperties;
import com.tukorea.gdgoc.koready.domain.trip.dto.UnscheduledReason;
import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import com.tukorea.gdgoc.koready.domain.trip.service.DayTimeline.Slot;
import com.tukorea.gdgoc.koready.global.dto.LatLng;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntPredicate;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 동선 만들기의 계산: 휴무 → 일자 배정 → 식사 자리를 둔 하루 시간 맞추기 → 남는 시간 채우기 → 식사 자리 음식점.
 * DB 없이 좌표·체류시간·운영시간만으로 정한다. 이동시간은 좌표 추정값이고({@link EstimatedLegRouter}, 순서를 정할 때는 경로 API를
 * 부르지 않는다), 같은 입력이면 같은 결과다.
 * <ol>
 * <li>휴무: 여행 날짜 중 여는 날이 없는 장소는 넣지 않는다 ({@code CLOSED_DURING_TRIP})</li>
 * <li>일자 배정(담은 음식점 제외): 좌표 k-means(k = 일수와 장소 수 중 작은 값, 무작위 없음) → 하루 최대 수를 넘는 묶음은 중심에서
 * 먼 장소부터 가까운 묶음으로 → 장소가 적은 묶음은 다른 묶음의 가까운 장소를 받아 최소 수를 채움 → 묶음과 날짜를 그날 쉬는 장소가
 * 가장 적게 짝짓기 → 그래도 쉬는 날에 놓인 장소는 여는 날 중 자리가 있는 가까운 날로</li>
 * <li>방문 순서: 날마다 점심·저녁 자리를 두고 지킬 수 있는 순서 중 이동·대기가 가장 적은 것 ({@link DayTimeline#bestOrder}).
 * 담은 장소를 다 넣을 수 없으면 다른 날로 옮기고, 둘 날이 없으면 넣지 않는다 ({@code NOT_ENOUGH_TIME})</li>
 * <li>담은 음식점은 식사 자리에 먼저 넣는다</li>
 * <li>식사 전에 남는 시간은 추천 장소로(희망 예산이 있으면 예산에 맞춰), 비어 있는 식사 자리는 가까운 음식점으로 채운다
 * ({@link DayFiller})</li>
 * <li>희망 예산이 남는 날은 저녁 식사 뒤에 추천 장소를 한 곳 더 넣는다</li>
 * </ol>
 * 시각은 숙소 출발(하루 시작) + 이동 + 체류를 이어 붙인 것이고, 저장할 때 {@link DayRecalculator}가 같은 규칙으로 다시 계산한다.
 */
@Component
@RequiredArgsConstructor
class RoutePlanner {

	private static final int MAX_ITERATIONS = 100;
	private static final Set<MealType> BOTH_MEALS = Collections.unmodifiableSet(EnumSet.allOf(MealType.class));
	/** 담은 장소 때문에 두 끼를 다 둘 수 없는 날에 차례로 해 보는 식사 자리 */
	private static final List<Set<MealType>> FEWER_MEALS = List.of(Set.of(MealType.LUNCH), Set.of(MealType.DINNER),
			Set.of());

	private final DayTimeline timeline;
	private final DayFiller filler;
	private final RouteProperties properties;
	private final CandidateProperties candidateProperties;

	/** 식사 자리에 들어가는 음식점, 하루에 여럿 채우지 않는 카페, 그 밖의 장소 */
	enum Kind {
		SIGHT, RESTAURANT, CAFE
	}

	/**
	 * 동선에 넣을 장소.
	 *
	 * @param stayMinutes 체류시간 (장소의 체류시간)
	 * @param signalCount 인기도 신호 개수 (채울 장소를 고를 때 쓴다)
	 * @param spend 들르면 드는 1인 예상 지출 (희망 예산이 있을 때만 쓴다)
	 * @param category 카테고리 (대분류 코드)
	 */
	record Stop(long placeId, LatLng location, int stayMinutes, OpeningHours hours, Kind kind, int signalCount,
			PlaceSpending.Spend spend, String category) {
	}

	/**
	 * 희망 예산 (1인, 원).
	 *
	 * @param perDayKrw 하루에 쓸 수 있는 돈
	 * @param dailyBaseKrw 장소와 상관없이 하루에 드는 돈
	 * @param chosenCategories 여행에서 고른 카테고리 (대분류 코드). 동선에 하나도 없는 것부터 채운다
	 */
	record Budget(int perDayKrw, int dailyBaseKrw, Set<String> chosenCategories) {
	}

	/**
	 * 방문 하나. 시각은 그날 0시부터의 분이다.
	 *
	 * @param meal 식사 자리면 점심·저녁, 아니면 null
	 */
	record Visit(Stop stop, MealType meal, int arrive, int depart) {
	}

	/**
	 * 계산 결과.
	 *
	 * @param days 날짜마다 방문 순서 (장소가 없는 날은 빈 목록)
	 * @param unscheduled 넣지 못한 담은 장소 ID와 이유 (받은 순서)
	 */
	record Plan(List<List<Visit>> days, Map<Long, UnscheduledReason> unscheduled) {
	}

	/**
	 * @param selected 담은 장소. ID는 서로 달라야 한다
	 * @param recommended 남는 시간에 채울 추천 장소 (추천순, 담은 장소·음식점 제외)
	 * @param budget 희망 예산. 정하지 않았으면 null
	 * @param restaurantsNear 주어진 위치들 근처의 음식점
	 */
	Plan plan(LatLng stay, List<LocalDate> dates, List<Stop> selected, List<Stop> recommended, Budget budget,
			Function<List<LatLng>, List<Stop>> restaurantsNear) {
		Map<Long, UnscheduledReason> unscheduled = new HashMap<>();
		List<Stop> sights = new ArrayList<>();
		List<Stop> restaurants = new ArrayList<>();
		for (Stop stop : selected) {
			if (dates.stream().noneMatch(stop.hours()::opensOn)) {
				unscheduled.put(stop.placeId(), UnscheduledReason.CLOSED_DURING_TRIP);
			} else {
				(stop.kind() == Kind.RESTAURANT ? restaurants : sights).add(stop);
			}
		}
		List<List<Stop>> assigned = assignDays(stay, dates, sights, unscheduled);
		List<Set<MealType>> meals = fitTime(stay, dates, assigned, unscheduled);
		List<List<Slot>> days = new ArrayList<>();
		for (int d = 0; d < dates.size(); d++) {
			days.add(timeline.bestOrder(stay, dates.get(d), slots(assigned.get(d), meals.get(d))));
		}
		restaurants.forEach(restaurant -> seatSelected(stay, dates, days, restaurant, unscheduled));
		filler.fillSpareTime(stay, dates, days, recommended, budget);
		filler.seatMeals(stay, dates, days, restaurantsNear);
		filler.fillEvenings(stay, dates, days, recommended, budget);

		List<List<Visit>> visits = new ArrayList<>();
		for (int d = 0; d < dates.size(); d++) {
			visits.add(timeline.schedule(stay, dates.get(d), days.get(d)).stream()
					.map(timed -> new Visit(timed.slot().stop(), timed.slot().meal(), timed.arrive(), timed.depart()))
					.toList());
		}
		Map<Long, UnscheduledReason> inRequestOrder = new LinkedHashMap<>();
		selected.stream()
				.filter(stop -> unscheduled.containsKey(stop.placeId()))
				.forEach(stop -> inRequestOrder.put(stop.placeId(), unscheduled.get(stop.placeId())));
		return new Plan(visits, inRequestOrder);
	}

	// --- 일자 배정

	private List<List<Stop>> assignDays(LatLng stay, List<LocalDate> dates, List<Stop> stops,
			Map<Long, UnscheduledReason> unscheduled) {
		List<List<Stop>> days = new ArrayList<>();
		dates.forEach(date -> days.add(new ArrayList<>()));
		if (stops.isEmpty()) {
			return days;
		}
		List<Group> groups = cluster(stay, stops, Math.min(dates.size(), stops.size()));
		fitCapacity(groups);
		balance(groups, stops.size());
		int[] dateOf = matchDates(groups, dates);
		for (int g = 0; g < groups.size(); g++) {
			days.get(dateOf[g]).addAll(groups.get(g).stops);
		}
		moveOffClosedDays(stay, dates, days, unscheduled);
		return days;
	}

	/** 일자 배정 중인 묶음 */
	private static final class Group {

		private LatLng center;
		private final List<Stop> stops = new ArrayList<>();

		private Group(LatLng center) {
			this.center = center;
		}
	}

	/** 좌표 k-means. 중심을 정하면 각 장소를 가장 가까운 중심에 두고, 중심을 묶음의 가운데로 옮기기를 바뀌지 않을 때까지 되풀이한다 */
	private static List<Group> cluster(LatLng stay, List<Stop> stops, int k) {
		List<LatLng> centers = initialCenters(stay, stops, k);
		int[] assigned = new int[stops.size()];
		Arrays.fill(assigned, -1);
		for (int iteration = 0; iteration < MAX_ITERATIONS; iteration++) {
			boolean changed = false;
			for (int i = 0; i < stops.size(); i++) {
				int nearest = nearest(centers, stops.get(i).location());
				if (nearest != assigned[i]) {
					assigned[i] = nearest;
					changed = true;
				}
			}
			if (!changed) {
				break;
			}
			for (int c = 0; c < k; c++) {
				List<Stop> members = new ArrayList<>();
				for (int i = 0; i < stops.size(); i++) {
					if (assigned[i] == c) {
						members.add(stops.get(i));
					}
				}
				if (!members.isEmpty()) {
					centers.set(c, centroid(members, null));
				}
			}
		}
		List<Group> groups = centers.stream().map(Group::new).toList();
		for (int i = 0; i < stops.size(); i++) {
			groups.get(assigned[i]).stops.add(stops.get(i));
		}
		return groups;
	}

	/** 첫 중심은 숙소에서 가장 먼 장소, 다음부터는 이미 고른 중심들에서 가장 먼 장소다 (거리가 같으면 앞 장소) */
	private static List<LatLng> initialCenters(LatLng stay, List<Stop> stops, int k) {
		List<LatLng> centers = new ArrayList<>();
		double[] farness = stops.stream().mapToDouble(stop -> distance(stay, stop.location())).toArray();
		while (centers.size() < k) {
			int farthest = 0;
			for (int i = 1; i < stops.size(); i++) {
				if (farness[i] > farness[farthest]) {
					farthest = i;
				}
			}
			LatLng center = stops.get(farthest).location();
			for (int i = 0; i < stops.size(); i++) {
				double toCenter = distance(center, stops.get(i).location());
				farness[i] = centers.isEmpty() ? toCenter : Math.min(farness[i], toCenter);
			}
			centers.add(center);
		}
		return centers;
	}

	/** 가장 가까운 중심 (같으면 앞 중심) */
	private static int nearest(List<LatLng> centers, LatLng location) {
		int nearest = 0;
		for (int c = 1; c < centers.size(); c++) {
			if (distance(centers.get(c), location) < distance(centers.get(nearest), location)) {
				nearest = c;
			}
		}
		return nearest;
	}

	/**
	 * 하루 최대 수를 넘는 묶음에서 중심에서 먼 장소부터 자리가 있는 가장 가까운 묶음으로 옮긴다.
	 * 장소 수가 일수 × 하루 최대 수 이하라 자리는 늘 있다 (요청 검사).
	 */
	private void fitCapacity(List<Group> groups) {
		int max = candidateProperties.maxPerDay();
		for (Group group : groups) {
			while (group.stops.size() > max) {
				Stop farthest = group.stops.stream()
						.max(Comparator.comparingDouble(stop -> distance(group.center, stop.location())))
						.orElseThrow();
				Group target = groups.stream()
						.filter(other -> other != group && other.stops.size() < max)
						.min(Comparator.comparingDouble(other -> distance(other.center, farthest.location())))
						.orElseThrow();
				group.stops.remove(farthest);
				target.stops.add(farthest);
			}
		}
	}

	/**
	 * 장소가 적은 묶음에 다른 묶음의 가장 가까운 장소를 옮겨 묶음마다 최소 ⌊장소 수 ÷ 묶음 수⌋ − 1곳을 둔다
	 * (9곳·3일이면 하루 2곳 이상). 먼 장소 하나가 혼자 한 날을 차지하지 않게 한다. 주는 묶음은 옮긴 뒤에도 최소 수 이상이고,
	 * 받는 묶음은 최소 수보다 적으므로 하루 최대 수를 넘지 않는다.
	 */
	private static void balance(List<Group> groups, int stopCount) {
		int min = stopCount / groups.size() - 1;
		while (true) {
			Group small = groups.stream().filter(group -> group.stops.size() < min).findFirst().orElse(null);
			if (small == null) {
				return;
			}
			LatLng center = centroid(small.stops, small.center);
			Group donor = null;
			Stop nearest = null;
			for (Group group : groups) {
				if (group == small || group.stops.size() <= min) {
					continue;
				}
				for (Stop stop : group.stops) {
					if (nearest == null || distance(center, stop.location()) < distance(center, nearest.location())) {
						donor = group;
						nearest = stop;
					}
				}
			}
			donor.stops.remove(nearest);
			small.stops.add(nearest);
		}
	}

	/**
	 * 묶음마다 날짜 위치. 그날 쉬는 장소 수의 합이 가장 적은 짝을 날짜 부분집합 동적 계획법으로 찾는다
	 * (일수가 설정값 최대 일수 이하라 부분집합이 적다). 합이 같으면 앞 묶음을 앞 날짜에 둔다.
	 */
	private static int[] matchDates(List<Group> groups, List<LocalDate> dates) {
		int k = groups.size();
		int n = dates.size();
		int[][] closed = new int[k][n];
		for (int g = 0; g < k; g++) {
			for (int d = 0; d < n; d++) {
				LocalDate date = dates.get(d);
				closed[g][d] = (int) groups.get(g).stops.stream().filter(stop -> !stop.hours().opensOn(date)).count();
			}
		}
		int states = 1 << n;
		int[] cost = new int[states];
		int[] previous = new int[states];
		int[] lastDate = new int[states];
		Arrays.fill(cost, Integer.MAX_VALUE);
		cost[0] = 0;
		int best = -1;
		for (int used = 0; used < states; used++) {
			if (cost[used] == Integer.MAX_VALUE) {
				continue;
			}
			int group = Integer.bitCount(used);
			if (group == k) {
				if (best < 0 || cost[used] < cost[best]) {
					best = used;
				}
				continue;
			}
			for (int d = 0; d < n; d++) {
				int next = used | (1 << d);
				if (next != used && cost[used] + closed[group][d] < cost[next]) {
					cost[next] = cost[used] + closed[group][d];
					previous[next] = used;
					lastDate[next] = d;
				}
			}
		}
		int[] dateOf = new int[k];
		for (int used = best; used != 0; used = previous[used]) {
			dateOf[Integer.bitCount(used) - 1] = lastDate[used];
		}
		return dateOf;
	}

	/** 그날 쉬는 장소를 여는 날 중 자리가 있는 가장 가까운 날로 옮긴다. 둘 날이 없으면 넣지 않는다 */
	private void moveOffClosedDays(LatLng stay, List<LocalDate> dates, List<List<Stop>> days,
			Map<Long, UnscheduledReason> unscheduled) {
		for (int d = 0; d < days.size(); d++) {
			LocalDate date = dates.get(d);
			for (Stop stop : List.copyOf(days.get(d))) {
				if (stop.hours().opensOn(date)) {
					continue;
				}
				days.get(d).remove(stop);
				Integer target = nearestDay(stay, dates, days, stop, d, day -> true);
				if (target == null) {
					unscheduled.put(stop.placeId(), UnscheduledReason.NOT_ENOUGH_TIME);
				} else {
					days.get(target).add(stop);
				}
			}
		}
	}

	/**
	 * 장소를 옮길 날: 그 장소가 여는 날 중 자리가 있고 {@code accepts}를 지키는 날에서, 그날 장소들의 가운데(장소가 없으면 숙소)가
	 * 가장 가까운 날 (같으면 앞 날짜). 없으면 null
	 */
	private Integer nearestDay(LatLng stay, List<LocalDate> dates, List<List<Stop>> days, Stop stop, int except,
			IntPredicate accepts) {
		Integer best = null;
		double bestDistance = 0;
		for (int d = 0; d < days.size(); d++) {
			if (d == except || days.get(d).size() >= candidateProperties.maxPerDay()
					|| !stop.hours().opensOn(dates.get(d))) {
				continue;
			}
			double distance = distance(centroid(days.get(d), stay), stop.location());
			if ((best == null || distance < bestDistance) && accepts.test(d)) {
				best = d;
				bestDistance = distance;
			}
		}
		return best;
	}

	// --- 시간 맞추기

	/**
	 * 날마다 점심·저녁 자리를 두고도 지킬 수 있는 순서가 있게 맞춘다. 없으면 영업시간이 가장 빠듯한 장소를 다른 날로 옮기고,
	 * 옮길 날이 없으면 담은 장소를 지키려고 그날 식사 자리를 줄이고, 그래도 안 되면 그 장소를 넣지 않는다.
	 */
	private List<Set<MealType>> fitTime(LatLng stay, List<LocalDate> dates, List<List<Stop>> days,
			Map<Long, UnscheduledReason> unscheduled) {
		List<Set<MealType>> meals = new ArrayList<>(Collections.nCopies(days.size(), BOTH_MEALS));
		for (int d = 0; d < days.size(); d++) {
			LocalDate date = dates.get(d);
			while (timeline.bestOrder(stay, date, slots(days.get(d), meals.get(d))) == null) {
				List<Stop> all = List.copyOf(days.get(d));
				Stop tightest = tightest(date, all);
				days.get(d).remove(tightest);
				// 받는 날은 그 장소를 더해도 지킬 수 있는 순서가 있어야 한다 (한 번 받은 날은 끝까지 지킬 수 있다)
				Integer target = nearestDay(stay, dates, days, tightest, d, day -> timeline.bestOrder(stay, dates.get(day),
						slots(with(days.get(day), tightest), meals.get(day))) != null);
				if (target != null) {
					days.get(target).add(tightest);
					continue;
				}
				Optional<Set<MealType>> fewer = FEWER_MEALS.stream()
						.filter(set -> timeline.bestOrder(stay, date, slots(all, set)) != null)
						.findFirst();
				if (fewer.isPresent()) {
					days.set(d, new ArrayList<>(all));
					meals.set(d, fewer.get());
				} else {
					unscheduled.put(tightest.placeId(), UnscheduledReason.NOT_ENOUGH_TIME);
				}
			}
		}
		return meals;
	}

	private static List<Slot> slots(List<Stop> stops, Set<MealType> meals) {
		List<Slot> slots = new ArrayList<>();
		stops.forEach(stop -> slots.add(Slot.of(stop)));
		meals.forEach(meal -> slots.add(Slot.reserved(meal)));
		return slots;
	}

	/** 옮기거나 뺄 장소: 하루 시작~끝 시각 중 여는 시간이 가장 짧은 곳, 같으면 오래 머무는 곳, 같으면 뒤에 놓인 곳 */
	private Stop tightest(LocalDate date, List<Stop> stops) {
		int from = OpeningHours.minutes(properties.dayStart());
		int to = OpeningHours.minutes(properties.dayEnd());
		Comparator<Stop> tighter = Comparator.<Stop>comparingInt(stop -> stop.hours().openMinutesBetween(date, from, to))
				.thenComparing(Comparator.comparingInt(Stop::stayMinutes).reversed());
		Stop tightest = stops.getFirst();
		for (Stop stop : stops) {
			if (tighter.compare(stop, tightest) <= 0) {
				tightest = stop;
			}
		}
		return tightest;
	}

	// --- 담은 음식점

	/**
	 * 담은 음식점을 동선이 가장 가까운 날의 빈 식사 자리에 넣는다. 맞는 식사 자리가 없으면 보통 장소처럼 들를 수 있는 앞 날짜에 넣고,
	 * 그런 날도 없으면 넣지 않는다.
	 */
	private void seatSelected(LatLng stay, List<LocalDate> dates, List<List<Slot>> days, Stop restaurant,
			Map<Long, UnscheduledReason> unscheduled) {
		List<Slot> best = null;
		int bestDay = -1;
		double bestDistance = Double.POSITIVE_INFINITY;
		for (int d = 0; d < days.size(); d++) {
			List<Slot> day = days.get(d);
			double distance = distance(centroid(stops(day), stay), restaurant.location());
			for (int i = 0; i < day.size() && distance < bestDistance; i++) {
				if (!day.get(i).isReserved()) {
					continue;
				}
				List<Slot> seated = new ArrayList<>(day);
				seated.set(i, new Slot(restaurant, day.get(i).meal()));
				List<Slot> order = timeline.bestOrder(stay, dates.get(d), seated);
				if (order != null) {
					best = order;
					bestDay = d;
					bestDistance = distance;
				}
			}
		}
		for (int d = 0; best == null && d < days.size(); d++) {
			if (days.get(d).stream().filter(slot -> slot.meal() == null).count() < candidateProperties.maxPerDay()) {
				List<Slot> visited = new ArrayList<>(days.get(d));
				visited.add(Slot.of(restaurant));
				best = timeline.bestOrder(stay, dates.get(d), visited);
				bestDay = d;
			}
		}
		if (best == null) {
			unscheduled.put(restaurant.placeId(), UnscheduledReason.NOT_ENOUGH_TIME);
		} else {
			days.set(bestDay, best);
		}
	}

	private static List<Stop> stops(List<Slot> day) {
		return day.stream().filter(slot -> !slot.isReserved()).map(Slot::stop).toList();
	}

	// --- 좌표

	private static double distance(LatLng a, LatLng b) {
		return EstimatedLegRouter.distanceMeters(a, b);
	}

	/** 장소들의 가운데 (위도·경도 평균). 장소가 없으면 fallback */
	private static LatLng centroid(List<Stop> stops, LatLng fallback) {
		if (stops.isEmpty()) {
			return fallback;
		}
		double lat = stops.stream().mapToDouble(stop -> stop.location().lat()).average().orElseThrow();
		double lng = stops.stream().mapToDouble(stop -> stop.location().lng()).average().orElseThrow();
		return new LatLng(lat, lng);
	}

	private static List<Stop> with(List<Stop> stops, Stop added) {
		List<Stop> copy = new ArrayList<>(stops);
		copy.add(added);
		return copy;
	}
}
