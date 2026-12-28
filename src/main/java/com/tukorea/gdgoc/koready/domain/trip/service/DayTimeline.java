package com.tukorea.gdgoc.koready.domain.trip.service;

import com.tukorea.gdgoc.koready.domain.place.service.OpeningHours;
import com.tukorea.gdgoc.koready.domain.trip.config.RouteProperties;
import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import com.tukorea.gdgoc.koready.global.dto.LatLng;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 동선 만들기에서 하루의 방문 시각을 이어 붙이고, 지킬 수 있는 방문 순서를 찾는다. 시각은 그날 0시부터의 분이다.
 * 장소는 영업시간 안에 머물러야 하고, 식사는 식사 시간대({@link RouteProperties#mealStart}~{@link RouteProperties#mealLatestStart})에
 * 시작해야 하며, 하루 끝 시각 전에 숙소로 돌아와야 한다. 이동시간은 좌표 추정값이다.
 */
@Component
@RequiredArgsConstructor
class DayTimeline {

	/** 방문 순서 탐색 한 번에 놓아 보는 자리 수의 한도. 하루 장소가 6~7곳이면 넘지 않는다 */
	private static final int MAX_STEPS = 50_000;

	private final EstimatedLegRouter legRouter;
	private final RouteProperties properties;

	/**
	 * 하루의 한 자리.
	 *
	 * @param stop 장소. 음식점을 아직 정하지 않은 식사 자리면 null (바로 앞 장소에서 식사 시간만 쓴다고 본다)
	 * @param meal 식사 자리면 점심·저녁, 아니면 null
	 */
	record Slot(RoutePlanner.Stop stop, MealType meal) {

		static Slot of(RoutePlanner.Stop stop) {
			return new Slot(stop, null);
		}

		static Slot reserved(MealType meal) {
			return new Slot(null, meal);
		}

		boolean isReserved() {
			return stop == null;
		}
	}

	/** 자리 하나의 시각. {@code waitMinutes}는 여는 시각·식사 시간대까지 기다린 시간이다 */
	record Timed(Slot slot, int arrive, int depart, int waitMinutes) {
	}

	/** 순서대로 이어 붙인 하루. 지킬 수 없는 순서면 null이고, 자리가 없으면 빈 목록이다 */
	List<Timed> schedule(LatLng stay, LocalDate date, List<Slot> slots) {
		List<Timed> timed = new ArrayList<>();
		int cursor = OpeningHours.minutes(properties.dayStart());
		LatLng here = stay;
		for (Slot slot : slots) {
			LatLng there = slot.isReserved() ? here : slot.stop().location();
			Timed next = visit(date, slot, cursor + minutes(here, there));
			if (next == null) {
				return null;
			}
			timed.add(next);
			cursor = next.depart();
			here = there;
		}
		return slots.isEmpty() || cursor + minutes(here, stay) <= dayEnd() ? timed : null;
	}

	/**
	 * 지킬 수 있는 순서 중 이동시간과 여는 시각을 기다리는 시간의 합이 가장 적은 것 (같으면 숙소 도착이 이른 것, 그다음 앞에 놓인 장소 먼저).
	 * 식사 시간대를 기다리는 시간은 세지 않는다 (남는 시간은 나중에 채운다). 가지치기한 완전 탐색으로 찾는다. 없으면 null이다.
	 * 하루 자리가 많으면 완전 탐색이 몇 초를 넘긴다. 한도를 넘으면 일찍 시작할 수 있는 곳부터 놓아 보며 한도 안에서 찾은 가장 나은 순서를 쓴다.
	 */
	List<Slot> bestOrder(LatLng stay, LocalDate date, List<Slot> slots) {
		if (slots.isEmpty()) {
			return List.of();
		}
		Search search = new Search(stay, date, slots);
		search.run();
		if (search.best == null) {
			return null;
		}
		List<Slot> ordered = new ArrayList<>();
		for (int index : search.best) {
			ordered.add(slots.get(index));
		}
		return ordered;
	}

	private Timed visit(LocalDate date, Slot slot, int arrive) {
		int from = slot.meal() == null ? arrive
				: Math.max(arrive, OpeningHours.minutes(properties.mealStart(slot.meal())));
		int stay = stayMinutes(slot);
		Integer start = slot.isReserved() ? Integer.valueOf(from)
				: slot.stop().hours().earliestStart(date, from, stay);
		if (start == null || start + stay > dayEnd()) {
			return null;
		}
		if (slot.meal() != null && (start > OpeningHours.minutes(properties.mealLatestStart(slot.meal()))
				|| (!slot.isReserved() && slot.stop().hours().overlapsBreak(date, start, start + stay)))) {
			return null;
		}
		return new Timed(slot, start, start + stay, start - arrive);
	}

	private int stayMinutes(Slot slot) {
		return slot.isReserved() ? properties.mealMinutes() : slot.stop().stayMinutes();
	}

	private int minutes(LatLng from, LatLng to) {
		return from.equals(to) ? 0 : legRouter.route(from, to).durationMinutes();
	}

	private int dayEnd() {
		return OpeningHours.minutes(properties.dayEnd());
	}

	/** 방문 순서 깊이 우선 탐색. 지금까지 찾은 가장 적은 이동·대기 시간을 넘는 가지는 버린다 */
	private final class Search {

		private final LocalDate date;
		private final List<Slot> slots;
		/** 자리 사이 이동시간. 위치 0~n-1은 자리, n은 숙소다. 정하지 않은 식사 자리의 칸은 쓰지 않는다 */
		private final int[][] travel;
		private final int[] order;
		private int[] best;
		private int bestCost = Integer.MAX_VALUE;
		private int bestBack = Integer.MAX_VALUE;
		private int steps;
		private boolean earliestFirst;

		private Search(LatLng stay, LocalDate date, List<Slot> slots) {
			this.date = date;
			this.slots = slots;
			this.order = new int[slots.size()];
			int n = slots.size();
			this.travel = new int[n + 1][n + 1];
			for (int from = 0; from <= n; from++) {
				for (int to = 0; to <= n; to++) {
					LatLng a = location(from, stay);
					LatLng b = location(to, stay);
					travel[from][to] = a == null || b == null ? 0 : minutes(a, b);
				}
			}
		}

		private LatLng location(int index, LatLng stay) {
			if (index == slots.size()) {
				return stay;
			}
			return slots.get(index).isReserved() ? null : slots.get(index).stop().location();
		}

		private void run() {
			int start = OpeningHours.minutes(properties.dayStart());
			int stays = slots.stream().mapToInt(DayTimeline.this::stayMinutes).sum();
			visit(0, 0, slots.size(), start, 0, stays);
			if (steps > MAX_STEPS) {
				steps = 0;
				earliestFirst = true;
				visit(0, 0, slots.size(), start, 0, stays);
			}
		}

		/** 다음에 놓아 볼 순서: 앞에 놓인 자리부터. 한도를 넘어 다시 찾을 때는 가장 일찍 시작할 수 있는 자리부터 */
		private int[] candidates(int here, int cursor) {
			IntStream all = IntStream.range(0, slots.size());
			return earliestFirst
					? all.boxed().sorted(Comparator.comparingInt(next -> earliestStart(here, cursor, next)))
							.mapToInt(Integer::intValue).toArray()
					: all.toArray();
		}

		private int earliestStart(int here, int cursor, int next) {
			Slot slot = slots.get(next);
			Timed timed = DayTimeline.this.visit(date, slot, cursor + (slot.isReserved() ? 0 : travel[here][next]));
			return timed == null ? Integer.MAX_VALUE : timed.arrive();
		}

		/**
		 * depth번째 자리를 고른다. used는 고른 자리 비트, here는 지금 위치, cursor는 지금 시각, cost는 지금까지의 이동·대기 시간,
		 * stays는 남은 자리의 체류시간 합
		 */
		private void visit(int depth, int used, int here, int cursor, int cost, int stays) {
			int home = slots.size();
			if (depth == home) {
				int back = cursor + travel[here][home];
				int total = cost + travel[here][home];
				if (back <= dayEnd() && (total < bestCost || (total == bestCost && back < bestBack))) {
					bestCost = total;
					bestBack = back;
					best = order.clone();
				}
				return;
			}
			if (cursor + stays > dayEnd()) {
				return;
			}
			for (int next : candidates(here, cursor)) {
				if ((used & (1 << next)) != 0) {
					continue;
				}
				if (++steps > MAX_STEPS) {
					return;
				}
				Slot slot = slots.get(next);
				int there = slot.isReserved() ? here : next;
				Timed timed = DayTimeline.this.visit(date, slot, cursor + travel[here][there]);
				if (timed == null) {
					continue;
				}
				int nextCost = cost + travel[here][there] + (slot.meal() == null ? timed.waitMinutes() : 0);
				if (nextCost > bestCost) {
					continue;
				}
				order[depth] = next;
				visit(depth + 1, used | (1 << next), there, timed.depart(), nextCost, stays - stayMinutes(slot));
			}
		}
	}
}
