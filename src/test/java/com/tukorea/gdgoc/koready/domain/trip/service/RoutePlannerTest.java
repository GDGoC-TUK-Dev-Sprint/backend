package com.tukorea.gdgoc.koready.domain.trip.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import com.tukorea.gdgoc.koready.domain.candidate.config.CandidateProperties;
import com.tukorea.gdgoc.koready.domain.place.entity.HoursType;
import com.tukorea.gdgoc.koready.domain.place.service.OpeningHours;
import com.tukorea.gdgoc.koready.domain.trip.config.RouteProperties;
import com.tukorea.gdgoc.koready.domain.trip.dto.UnscheduledReason;
import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import com.tukorea.gdgoc.koready.global.dto.LatLng;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * 동선 만들기 계산 (DB 없음). 숙소는 명동, 하루는 09:00~21:00, 하루 최대 6곳(자동으로는 5곳까지)이고,
 * 점심은 11:30~13:30, 저녁은 17:30~19:30에 시작한다. 추천 장소·음식점을 주지 않은 테스트는 담은 장소만 본다.
 * 위도 0.001 ≈ 110m라 0.002는 걸어서 가는 거리, 0.05(5.5km)는 다른 동네다.
 */
class RoutePlannerTest {

	private static final LatLng STAY = new LatLng(37.5636, 126.9826);
	/** 화·수·목 */
	private static final List<LocalDate> THREE_DAYS = List.of(
			LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 11), LocalDate.of(2026, 11, 12));
	private static final List<LocalDate> TWO_DAYS = THREE_DAYS.subList(0, 2);
	private static final List<LocalDate> ONE_DAY = THREE_DAYS.subList(0, 1);

	private final RouteProperties properties = new RouteProperties(LocalTime.of(9, 0), LocalTime.of(21, 0), 1000, 1.3,
			67, 333, 10, LocalTime.of(11, 30), LocalTime.of(13, 30), LocalTime.of(17, 30), LocalTime.of(19, 30), 60, 1000, 10_000);
	private final CandidateProperties candidateProperties = new CandidateProperties(3000, 1000, 3, 5, 6);
	private final DayTimeline timeline = new DayTimeline(new EstimatedLegRouter(properties), properties);
	private final RoutePlanner planner = new RoutePlanner(timeline,
			new DayFiller(timeline, properties, candidateProperties), properties, candidateProperties);

	private long nextId = 1;

	@Test
	void sameInputGivesSamePlan() {
		List<RoutePlanner.Stop> stops = List.of(
				stop(0.05, 0.0), stop(0.051, 0.002), stop(-0.04, 0.01), stop(-0.041, 0.012), stop(0.002, 0.03),
				stop(0.0, 0.031), stop(0.01, -0.02), stop(0.012, -0.021), stop(0.003, 0.0));

		assertThat(plan(THREE_DAYS, stops)).isEqualTo(plan(THREE_DAYS, stops));
	}

	@Test
	void separatedGroupsGoToTheirOwnDays() {
		List<RoutePlanner.Stop> north = List.of(stop(0.05, 0.0), stop(0.051, 0.001), stop(0.052, -0.001));
		List<RoutePlanner.Stop> south = List.of(stop(-0.05, 0.0), stop(-0.051, 0.001), stop(-0.052, -0.001));

		RoutePlanner.Plan plan = plan(TWO_DAYS, concat(north, south));

		assertThat(Set.of(ids(plan, 0), ids(plan, 1))).containsExactlyInAnyOrder(idSet(north), idSet(south));
		assertThat(plan.unscheduled()).isEmpty();
	}

	@Test
	void noDayGoesOverMaxPerDay() {
		List<RoutePlanner.Stop> stops = IntStream.range(0, 12).mapToObj(i -> stop(0.003 + i * 0.0002, 0.0)).toList();

		RoutePlanner.Plan plan = plan(TWO_DAYS, stops);

		assertThat(plan.days()).allSatisfy(day -> assertThat(day).hasSize(6));
		assertThat(plan.unscheduled()).isEmpty();
	}

	@Test
	void farPlaceDoesNotTakeADayAlone() {
		// 동쪽 4km에 하나, 북쪽·남쪽 2km에 넷씩. 9곳·3일이면 날마다 2곳 이상이다
		RoutePlanner.Stop far = stop(0.0, 0.045);
		List<RoutePlanner.Stop> stops = new ArrayList<>(List.of(far));
		IntStream.range(0, 4).forEach(i -> stops.add(stop(0.02 + i * 0.0005, 0.0)));
		IntStream.range(0, 4).forEach(i -> stops.add(stop(-0.02 - i * 0.0005, 0.0)));

		RoutePlanner.Plan plan = plan(THREE_DAYS, stops);

		assertThat(plan.days()).allSatisfy(day -> assertThat(day).hasSizeGreaterThanOrEqualTo(2));
		assertThat(plan.unscheduled()).isEmpty();
	}

	@Test
	void everyDayGetsLunchAndDinnerInMealTime() {
		List<RoutePlanner.Stop> restaurants = IntStream.range(0, 8).mapToObj(i -> restaurant(0.001 * i, 0.0)).toList();

		RoutePlanner.Plan plan = plan(THREE_DAYS, List.of(stop(0.002, 0.0)), List.of(), restaurants);

		assertThat(plan.days()).allSatisfy(day -> {
			assertThat(mealStart(day, MealType.LUNCH)).isBetween(11 * 60 + 30, 13 * 60 + 30);
			assertThat(mealStart(day, MealType.DINNER)).isBetween(17 * 60 + 30, 19 * 60 + 30);
		});
		assertThat(plan.days().stream().flatMap(List::stream).map(visit -> visit.stop().placeId())).doesNotHaveDuplicates();
	}

	@Test
	void spareTimeIsFilledByStayLengthNotByCount() {
		List<RoutePlanner.Stop> shortStays = IntStream.range(0, 10).mapToObj(i -> stop(0.001 * i, 0.001, 60,
				OpeningHours.UNRESTRICTED)).toList();
		List<RoutePlanner.Stop> longStays = IntStream.range(0, 10).mapToObj(i -> stop(0.001 * i, 0.001, 150,
				OpeningHours.UNRESTRICTED)).toList();
		List<RoutePlanner.Stop> restaurants = List.of(restaurant(0.001, 0.0), restaurant(0.002, 0.0));

		RoutePlanner.Plan shortDay = plan(ONE_DAY, List.of(), shortStays, restaurants);
		RoutePlanner.Plan longDay = plan(ONE_DAY, List.of(), longStays, restaurants);

		assertThat(sights(shortDay, 0)).hasSize(5);
		assertThat(sights(longDay, 0)).hasSizeLessThan(5).isNotEmpty();
	}

	@Test
	void bothMorningAndAfternoonAreFilledButNotAfterDinner() {
		List<RoutePlanner.Stop> recommended = IntStream.range(0, 10).mapToObj(i -> stop(0.001 * i, 0.001)).toList();

		List<RoutePlanner.Visit> day = plan(ONE_DAY, List.of(), recommended,
				List.of(restaurant(0.001, 0.0), restaurant(0.002, 0.0))).days().getFirst();

		int lunch = mealStart(day, MealType.LUNCH);
		assertThat(day).filteredOn(visit -> visit.meal() == null && visit.arrive() < lunch).isNotEmpty();
		assertThat(day).filteredOn(visit -> visit.meal() == null && visit.arrive() > lunch).isNotEmpty();
		assertThat(day.getLast().meal()).isEqualTo(MealType.DINNER);
	}

	@Test
	void popularPlaceIsFilledBeforeCloserPlace() {
		RoutePlanner.Stop popular = new RoutePlanner.Stop(nextId++, at(0.01, 0.0), 180, OpeningHours.UNRESTRICTED,
				RoutePlanner.Kind.SIGHT, 3, PlaceSpending.Spend.NONE, "VE");
		RoutePlanner.Stop near = stop(0.001, 0.0, 180, OpeningHours.UNRESTRICTED);

		RoutePlanner.Plan plan = plan(ONE_DAY, List.of(stop(0.002, 0.0, 180, OpeningHours.UNRESTRICTED)),
				List.of(near, popular), List.of());

		assertThat(ids(plan, 0)).contains(popular.placeId()).doesNotContain(near.placeId());
	}

	@Test
	void onlyOneCafeADayIsFilled() {
		List<RoutePlanner.Stop> cafes = IntStream.range(0, 5).mapToObj(i -> new RoutePlanner.Stop(nextId++,
				at(0.001 * i, 0.0), 30, OpeningHours.UNRESTRICTED, RoutePlanner.Kind.CAFE, 0, PlaceSpending.Spend.NONE, "VE")).toList();

		assertThat(sights(plan(ONE_DAY, List.of(), cafes, List.of()), 0)).hasSize(1);
	}

	@Test
	void selectedRestaurantTakesTheMealSlotFirst() {
		RoutePlanner.Stop selected = restaurant(0.003, 0.0);

		List<RoutePlanner.Visit> day = plan(ONE_DAY, List.of(stop(0.002, 0.0), selected), List.of(),
				List.of(restaurant(0.001, 0.0), restaurant(0.002, 0.0))).days().getFirst();

		assertThat(day).filteredOn(visit -> visit.stop().equals(selected)).singleElement()
				.satisfies(visit -> assertThat(visit.meal()).isNotNull());
		assertThat(day).filteredOn(visit -> visit.meal() != null).hasSize(2);
	}

	@Test
	void thirdSelectedRestaurantOfADayTripIsStillVisited() {
		List<RoutePlanner.Stop> selected = List.of(restaurant(0.001, 0.0), restaurant(0.002, 0.0), restaurant(0.003, 0.0));

		RoutePlanner.Plan plan = plan(ONE_DAY, selected);

		assertThat(ids(plan, 0)).isEqualTo(idSet(selected));
		assertThat(plan.days().getFirst()).filteredOn(visit -> visit.meal() != null).hasSize(2);
	}

	@Test
	void restaurantOnBreakOrTooFarIsNotSeated() {
		List<OpeningHours.Row> rows = IntStream.rangeClosed(1, 7).mapToObj(day -> new OpeningHours.Row(day, null, null,
				LocalTime.of(9, 0), LocalTime.of(22, 0), null, LocalTime.of(11, 0), LocalTime.of(20, 0))).toList();
		RoutePlanner.Stop onBreak = new RoutePlanner.Stop(nextId++, at(0.001, 0.0), 60,
				new OpeningHours(HoursType.STRUCTURED, rows, null, null), RoutePlanner.Kind.RESTAURANT, 5, PlaceSpending.Spend.NONE, "VE");
		RoutePlanner.Stop far = restaurant(0.02, 0.0);

		RoutePlanner.Plan plan = plan(ONE_DAY, List.of(stop(0.002, 0.0)), List.of(), List.of(onBreak, far));

		assertThat(plan.days().getFirst()).filteredOn(visit -> visit.meal() != null).isEmpty();
	}

	@Test
	void selectedPlaceIsKeptEvenWhenItLeavesNoTimeForDinner() {
		// 17:00~20:30에만 열고 210분 머문다. 저녁(17:30~19:30 시작)과 겹치지만 담은 장소를 남긴다
		RoutePlanner.Stop show = stop(0.002, 0.0, 210, everyDay(LocalTime.of(17, 0), LocalTime.of(20, 30)));

		RoutePlanner.Plan plan = plan(ONE_DAY, List.of(show), List.of(),
				List.of(restaurant(0.001, 0.0), restaurant(0.002, 0.0)));

		assertThat(plan.unscheduled()).isEmpty();
		assertThat(ids(plan, 0)).contains(show.placeId());
		assertThat(plan.days().getFirst()).extracting(RoutePlanner.Visit::meal).containsOnlyOnce(MealType.LUNCH)
				.doesNotContain(MealType.DINNER);
	}

	@Test
	void groupsAreMatchedToDaysTheyAreOpen() {
		// 북쪽 하나는 화요일 휴무, 남쪽 하나는 수요일 휴무 → 북쪽 묶음은 수요일, 남쪽 묶음은 화요일
		RoutePlanner.Stop closedTuesday = stop(0.05, 0.0, closedOn(2));
		List<RoutePlanner.Stop> north = List.of(closedTuesday, stop(0.051, 0.001));
		RoutePlanner.Stop closedWednesday = stop(-0.05, 0.0, closedOn(3));
		List<RoutePlanner.Stop> south = List.of(closedWednesday, stop(-0.051, 0.001));

		RoutePlanner.Plan plan = plan(TWO_DAYS, concat(north, south));

		assertThat(ids(plan, 0)).isEqualTo(idSet(south));
		assertThat(ids(plan, 1)).isEqualTo(idSet(north));
	}

	@Test
	void stopOnItsClosedDayMovesToAnOpenDay() {
		// 한 묶음 안에 화요일 휴무와 수요일 휴무가 같이 있으면 하나는 다른 날로 옮긴다
		List<RoutePlanner.Stop> north = List.of(stop(0.05, 0.0, closedOn(2)), stop(0.051, 0.001, closedOn(3)),
				stop(0.052, 0.0));
		List<RoutePlanner.Stop> south = List.of(stop(-0.05, 0.0), stop(-0.051, 0.001));

		RoutePlanner.Plan plan = plan(TWO_DAYS, concat(north, south));

		assertEveryVisitIsOpen(plan, TWO_DAYS);
		assertThat(plan.unscheduled()).isEmpty();
	}

	@Test
	void waitsUntilOpeningTime() {
		RoutePlanner.Stop opensAtTen = stop(0.002, 0.0, everyDay(LocalTime.of(10, 0), LocalTime.of(18, 0)));

		RoutePlanner.Plan plan = plan(ONE_DAY, List.of(opensAtTen));

		assertThat(plan.days().getFirst().getFirst().arrive()).isEqualTo(10 * 60);
	}

	@Test
	void twoPlacesWithTheSameShortHoursAreSplitAcrossDays() {
		// P·Q는 숙소에서 걸어서 10분 거리에 있고 09:00~10:30에만 열며 60분 머문다. 같은 날에는 둘 다 못 간다
		RoutePlanner.Stop p = stop(0.004, 0.0, 60, everyDay(LocalTime.of(9, 0), LocalTime.of(10, 30)));
		RoutePlanner.Stop q = stop(0.0045, 0.0, 60, everyDay(LocalTime.of(9, 0), LocalTime.of(10, 30)));
		List<RoutePlanner.Stop> north = List.of(p, q, stop(0.005, 0.0));
		List<RoutePlanner.Stop> south = List.of(stop(-0.05, 0.0), stop(-0.051, 0.0));

		RoutePlanner.Plan plan = plan(TWO_DAYS, concat(north, south));

		assertThat(plan.unscheduled()).isEmpty();
		assertThat(dayOf(plan, p)).isNotEqualTo(dayOf(plan, q));
		assertEveryVisitIsOpen(plan, TWO_DAYS);
	}

	@Test
	void secondPlaceWithTheSameShortHoursIsUnscheduledOnADayTrip() {
		RoutePlanner.Stop p = stop(0.002, 0.0, 60, everyDay(LocalTime.of(9, 0), LocalTime.of(10, 30)));
		RoutePlanner.Stop q = stop(0.0025, 0.0, 60, everyDay(LocalTime.of(9, 0), LocalTime.of(10, 30)));

		RoutePlanner.Plan plan = plan(ONE_DAY, List.of(p, q));

		assertThat(plan.days().getFirst()).hasSize(1);
		assertThat(plan.unscheduled()).hasSize(1).containsValue(UnscheduledReason.NOT_ENOUGH_TIME);
	}

	@Test
	void dayEndsBeforeDayEndTime() {
		// 150분짜리 6곳은 하루(12시간)에 다 못 넣는다
		List<RoutePlanner.Stop> stops = IntStream.range(0, 6).mapToObj(i -> stop(0.002 + i * 0.0005, 0.0, 150,
				OpeningHours.UNRESTRICTED)).toList();

		RoutePlanner.Plan plan = plan(ONE_DAY, stops);

		List<RoutePlanner.Visit> day = plan.days().getFirst();
		assertThat(day).hasSizeLessThan(6);
		assertThat(day.getLast().depart()).isLessThanOrEqualTo(21 * 60);
		assertThat(plan.unscheduled()).hasSize(6 - day.size()).containsOnlyKeys(
				stops.stream().map(RoutePlanner.Stop::placeId).filter(id -> !ids(plan, 0).contains(id)).toList());
		assertThat(plan.unscheduled().values()).containsOnly(UnscheduledReason.NOT_ENOUGH_TIME);
	}

	@Test
	void placeClosedForTheWholeTripIsUnscheduled() {
		RoutePlanner.Stop sundayOnly = stop(0.002, 0.0, 60, new OpeningHours(HoursType.STRUCTURED,
				List.of(row(7, LocalTime.of(9, 0), LocalTime.of(18, 0))), null, null));
		RoutePlanner.Stop afterTrip = stop(0.003, 0.0, 60, new OpeningHours(HoursType.ALWAYS_OPEN, List.of(),
				LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3)));

		RoutePlanner.Plan plan = plan(THREE_DAYS, List.of(sundayOnly, afterTrip));

		assertThat(plan.unscheduled()).containsEntry(sundayOnly.placeId(), UnscheduledReason.CLOSED_DURING_TRIP)
				.containsEntry(afterTrip.placeId(), UnscheduledReason.CLOSED_DURING_TRIP);
		assertThat(plan.days()).allSatisfy(day -> assertThat(day).isEmpty());
	}

	@Test
	void festivalGoesToADayInItsPeriod() {
		RoutePlanner.Stop festival = stop(0.002, 0.0, 60, new OpeningHours(HoursType.ALWAYS_OPEN, List.of(),
				LocalDate.of(2026, 11, 12), LocalDate.of(2026, 11, 20)));
		List<RoutePlanner.Stop> stops = List.of(stop(0.05, 0.0), stop(-0.05, 0.0), festival);

		RoutePlanner.Plan plan = plan(THREE_DAYS, stops);

		assertThat(dayOf(plan, festival)).isEqualTo(2);
	}

	@Test
	void everyDayIsInThePlanEvenWithoutPlaces() {
		RoutePlanner.Plan plan = plan(THREE_DAYS, List.of(stop(0.002, 0.0)));

		assertThat(plan.days()).hasSize(3);
		assertThat(plan.days().stream().mapToInt(List::size).sum()).isEqualTo(1);
	}

	@Test
	void timesAreChainedWithinTheDay() {
		RoutePlanner.Plan plan = plan(ONE_DAY, List.of(stop(0.002, 0.0), stop(0.004, 0.0),
				stop(0.03, 0.0)));

		List<RoutePlanner.Visit> day = plan.days().getFirst();
		assertThat(day.getFirst().arrive()).isGreaterThan(9 * 60);
		for (int i = 1; i < day.size(); i++) {
			assertThat(day.get(i).arrive()).isGreaterThan(day.get(i - 1).depart());
		}
		assertThat(day).allSatisfy(visit -> assertThat(visit.depart() - visit.arrive())
				.isEqualTo(visit.stop().stayMinutes()));
	}

	// --- 부르기

	private RoutePlanner.Plan plan(List<LocalDate> dates, List<RoutePlanner.Stop> selected) {
		return plan(dates, selected, List.of(), List.of());
	}

	/** 하루 장소가 많아도 순서 찾기가 끝나야 한다 (완전 탐색이면 12곳에서 몇 분이 넘는다) */
	@Test
	void orderOfManyPlacesIsFoundInTime() {
		List<DayTimeline.Slot> slots = new ArrayList<>(IntStream.range(0, 12)
				.mapToObj(i -> DayTimeline.Slot.of(stop(0.004 * ((i * 5) % 12 - 6), 0.003 * ((i * 7) % 12 - 6), 30,
						OpeningHours.UNRESTRICTED)))
				.toList());
		slots.add(DayTimeline.Slot.reserved(MealType.LUNCH));
		slots.add(DayTimeline.Slot.reserved(MealType.DINNER));

		List<DayTimeline.Slot> order = assertTimeoutPreemptively(Duration.ofSeconds(5),
				() -> timeline.bestOrder(STAY, ONE_DAY.getFirst(), slots));

		assertThat(order).containsExactlyInAnyOrderElementsOf(slots);
		assertThat(timeline.schedule(STAY, ONE_DAY.getFirst(), order)).isNotNull();
	}

	@Test
	void budgetWithRoomFillsSpendingPlaceBeforeCloserPlace() {
		RoutePlanner.Stop free = stop(0.001, 0.0, 180, OpeningHours.UNRESTRICTED);
		RoutePlanner.Stop mall = spending(0.01, 40_000, 0);
		RoutePlanner.Stop picked = stop(0.002, 0.0, 180, OpeningHours.UNRESTRICTED);

		assertThat(ids(budgetPlan(null, picked, free, mall), 0)).contains(free.placeId()).doesNotContain(mall.placeId());
		assertThat(ids(budgetPlan(250_000, picked, free, mall), 0)).contains(mall.placeId()).doesNotContain(free.placeId());
	}

	@Test
	void placeOverDailyBudgetIsNotFilledButPickedPlaceStays() {
		RoutePlanner.Stop free = stop(0.001, 0.0, 180, OpeningHours.UNRESTRICTED);
		RoutePlanner.Stop mall = spending(0.0011, 40_000, 0);
		RoutePlanner.Stop picked = stop(0.002, 0.0, 180, OpeningHours.UNRESTRICTED);
		RoutePlanner.Stop pickedShow = spending(0.002, 0, 60_000);

		// 하루 5만원 - 두 끼 2만 3천원 = 2만 7천원이 남아 4만원짜리는 넣지 않는다
		assertThat(ids(budgetPlan(50_000, picked, free, mall), 0)).contains(free.placeId()).doesNotContain(mall.placeId());
		assertThat(ids(budgetPlan(50_000, pickedShow, free), 0)).contains(pickedShow.placeId(), free.placeId());
	}

	@Test
	void budgetFillsMissingChosenCategoryFirstUnlessItIsOverBudget() {
		RoutePlanner.Stop picked = inCategory("HS", 0.002, 0, 0);
		RoutePlanner.Stop popularHistory = inCategory("HS", 0.001, 3, 0);
		RoutePlanner.Stop nature = inCategory("NA", 0.01, 0, 0);
		RoutePlanner.Stop costlyNature = inCategory("NA", 0.01, 0, 300_000);

		assertThat(ids(budgetPlan(null, picked, popularHistory, nature), 0))
				.contains(popularHistory.placeId()).doesNotContain(nature.placeId());
		assertThat(ids(budgetPlan(250_000, picked, popularHistory, nature), 0))
				.contains(nature.placeId()).doesNotContain(popularHistory.placeId());
		assertThat(ids(budgetPlan(250_000, picked, popularHistory, costlyNature), 0))
				.contains(popularHistory.placeId()).doesNotContain(costlyNature.placeId());
	}

	@Test
	void eveningAfterDinnerGetsOneOpenPlaceWithinBudget() {
		// 하루 권장 최대(5곳)를 낮에 채워 저녁 뒤에 남는 장소만 본다
		List<RoutePlanner.Stop> daytime = IntStream.range(0, 5).mapToObj(i -> stop(0.001 * i, 0.0)).toList();
		RoutePlanner.Stop open = evening("HS", HoursType.ALWAYS_OPEN, 20_000);
		RoutePlanner.Stop unknownHours = evening("HS", HoursType.UNKNOWN, 0);
		RoutePlanner.Stop nature = evening("NA", HoursType.ALWAYS_OPEN, 0);
		List<RoutePlanner.Stop> all = List.of(unknownHours, nature, open);

		assertThat(eveningPlan(250_000, daytime, all)).containsExactly(open.placeId());
		assertThat(eveningPlan(250_000, daytime, List.of(unknownHours, nature))).isEmpty();
		assertThat(eveningPlan(30_000, daytime, all)).isEmpty(); // 2만 3천원 + 2만원 > 3만원
		assertThat(eveningPlan(null, daytime, all)).isEmpty();
	}

	/** 저녁 식사 뒤에 들르는 장소 */
	private List<Long> eveningPlan(Integer perDayKrw, List<RoutePlanner.Stop> picked, List<RoutePlanner.Stop> recommended) {
		List<RoutePlanner.Visit> day = planner.plan(STAY, ONE_DAY, picked, recommended,
				perDayKrw == null ? null : new RoutePlanner.Budget(perDayKrw, 23_000, Set.of("HS", "NA")),
				points -> List.of(restaurant(0.001, 0.0), restaurant(0.002, 0.0))).days().getFirst();
		int dinner = IntStream.range(0, day.size()).filter(i -> day.get(i).meal() == MealType.DINNER).findFirst()
				.orElseThrow();
		return day.subList(dinner + 1, day.size()).stream().map(visit -> visit.stop().placeId()).toList();
	}

	private RoutePlanner.Stop evening(String category, HoursType hours, int ownKrw) {
		return new RoutePlanner.Stop(nextId++, at(0.001, 0.0), 60, new OpeningHours(hours, List.of(), null, null),
				RoutePlanner.Kind.SIGHT, 0, new PlaceSpending.Spend(0, 0, ownKrw), category);
	}

	private RoutePlanner.Stop inCategory(String category, double dLat, int signalCount, int ownKrw) {
		return new RoutePlanner.Stop(nextId++, at(dLat, 0.0), 180, OpeningHours.UNRESTRICTED, RoutePlanner.Kind.SIGHT,
				signalCount, new PlaceSpending.Spend(0, 0, ownKrw), category);
	}

	@Test
	void shoppingIsSpentOnceADay() {
		assertThat(PlaceSpending.Spend.ofDay(List.of(new PlaceSpending.Spend(10_000, 0, 0),
				new PlaceSpending.Spend(36_000, 0, 0), new PlaceSpending.Spend(0, 18_000, 3_000),
				new PlaceSpending.Spend(0, 0, 5_000)))).isEqualTo(36_000 + 18_000 + 8_000);
	}

	private RoutePlanner.Plan budgetPlan(Integer perDayKrw, RoutePlanner.Stop picked, RoutePlanner.Stop... recommended) {
		return planner.plan(STAY, ONE_DAY, List.of(picked), List.of(recommended),
				perDayKrw == null ? null : new RoutePlanner.Budget(perDayKrw, 23_000, Set.of("HS", "NA")), points -> List.of());
	}

	private RoutePlanner.Stop spending(double dLat, int shoppingKrw, int ownKrw) {
		return new RoutePlanner.Stop(nextId++, at(dLat, 0.0), 180, OpeningHours.UNRESTRICTED, RoutePlanner.Kind.SIGHT, 0,
				new PlaceSpending.Spend(shoppingKrw, 0, ownKrw), "SH");
	}

	private RoutePlanner.Plan plan(List<LocalDate> dates, List<RoutePlanner.Stop> selected,
			List<RoutePlanner.Stop> recommended, List<RoutePlanner.Stop> restaurants) {
		return planner.plan(STAY, dates, selected, recommended, null, points -> restaurants);
	}

	// --- 만들기

	private RoutePlanner.Stop stop(double dLat, double dLng) {
		return stop(dLat, dLng, 60, OpeningHours.UNRESTRICTED);
	}

	private RoutePlanner.Stop stop(double dLat, double dLng, OpeningHours hours) {
		return stop(dLat, dLng, 60, hours);
	}

	private RoutePlanner.Stop stop(double dLat, double dLng, int stayMinutes, OpeningHours hours) {
		return new RoutePlanner.Stop(nextId++, at(dLat, dLng), stayMinutes, hours, RoutePlanner.Kind.SIGHT, 0, PlaceSpending.Spend.NONE, "VE");
	}

	private RoutePlanner.Stop restaurant(double dLat, double dLng) {
		return new RoutePlanner.Stop(nextId++, at(dLat, dLng), 60, OpeningHours.UNRESTRICTED,
				RoutePlanner.Kind.RESTAURANT, 0, PlaceSpending.Spend.NONE, "VE");
	}

	private static LatLng at(double dLat, double dLng) {
		return new LatLng(STAY.lat() + dLat, STAY.lng() + dLng);
	}

	/** 09:00~18:00에 열고 그 요일(1 월 … 7 일)만 쉰다 */
	private static OpeningHours closedOn(int closedDayOfWeek) {
		List<OpeningHours.Row> rows = IntStream.rangeClosed(1, 7)
				.filter(dayOfWeek -> dayOfWeek != closedDayOfWeek)
				.mapToObj(dayOfWeek -> row(dayOfWeek, LocalTime.of(9, 0), LocalTime.of(18, 0)))
				.toList();
		return new OpeningHours(HoursType.STRUCTURED, rows, null, null);
	}

	private static OpeningHours everyDay(LocalTime open, LocalTime close) {
		return new OpeningHours(HoursType.STRUCTURED,
				IntStream.rangeClosed(1, 7).mapToObj(day -> row(day, open, close)).toList(), null, null);
	}

	private static OpeningHours.Row row(int dayOfWeek, LocalTime open, LocalTime close) {
		return new OpeningHours.Row(dayOfWeek, null, null, open, close, null, null, null);
	}

	private static List<RoutePlanner.Stop> concat(List<RoutePlanner.Stop> a, List<RoutePlanner.Stop> b) {
		List<RoutePlanner.Stop> all = new ArrayList<>(a);
		all.addAll(b);
		return all;
	}

	// --- 읽기

	private static int mealStart(List<RoutePlanner.Visit> day, MealType meal) {
		return day.stream().filter(visit -> visit.meal() == meal).findFirst().orElseThrow().arrive();
	}

	private static List<RoutePlanner.Visit> sights(RoutePlanner.Plan plan, int day) {
		return plan.days().get(day).stream().filter(visit -> visit.meal() == null).toList();
	}

	private static Set<Long> ids(RoutePlanner.Plan plan, int day) {
		return plan.days().get(day).stream().map(visit -> visit.stop().placeId()).collect(Collectors.toSet());
	}

	private static Set<Long> idSet(List<RoutePlanner.Stop> stops) {
		return stops.stream().map(RoutePlanner.Stop::placeId).collect(Collectors.toSet());
	}

	private static int dayOf(RoutePlanner.Plan plan, RoutePlanner.Stop stop) {
		for (int day = 0; day < plan.days().size(); day++) {
			if (ids(plan, day).contains(stop.placeId())) {
				return day;
			}
		}
		return -1;
	}

	private static void assertEveryVisitIsOpen(RoutePlanner.Plan plan, List<LocalDate> dates) {
		for (int day = 0; day < dates.size(); day++) {
			LocalDate date = dates.get(day);
			assertThat(plan.days().get(day)).allSatisfy(visit -> assertThat(visit.stop().hours().canStay(date,
					LocalTime.MIDNIGHT.plusMinutes(visit.arrive()), LocalTime.MIDNIGHT.plusMinutes(visit.depart())))
					.isTrue());
		}
	}
}
