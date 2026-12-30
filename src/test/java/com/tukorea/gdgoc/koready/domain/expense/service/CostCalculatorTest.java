package com.tukorea.gdgoc.koready.domain.expense.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tukorea.gdgoc.koready.domain.datalab.entity.Industry;
import com.tukorea.gdgoc.koready.domain.expense.config.ExpenseProperties;
import com.tukorea.gdgoc.koready.domain.expense.entity.ExpenseItem;
import com.tukorea.gdgoc.koready.domain.expense.repository.CostStatsRepository;
import com.tukorea.gdgoc.koready.domain.expense.repository.TripScheduleRepository;
import com.tukorea.gdgoc.koready.domain.place.entity.FeeType;
import com.tukorea.gdgoc.koready.domain.place.entity.Place;
import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import com.tukorea.gdgoc.koready.domain.trip.entity.Trip;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripDay;
import com.tukorea.gdgoc.koready.domain.trip.service.PlaceSpending;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 일정 장소로 항목별·일자별 경비를 가르는 규칙 (식비는 식사 수(적어도 두 끼), 쇼핑·기타는 해당 장소가 있는 날만).
 * 통계는 1인 1일 소비 10만원(방문자 수가 일자별 합계라 소비액 ÷ 방문자 수가 이미 1일 금액), 쇼핑 50%·레저 10%로 두어
 * 하루 쇼핑 5만원, 레저 1만원이 된다. 체류일로 다시 나누지 않는다 (API 명세 25 "데이터랩 1인 1일 업종 금액").
 * 쇼핑 장소가 전문상가(SH05)·시장(SH06)·기타쇼핑시설(SH07)뿐인 날은 가중치 0.3을 곱해 1만 5천원이다.
 */
class CostCalculatorTest {

	private static final long DAY1 = 1L;
	private static final long DAY2 = 2L;
	private static final long DAY3 = 3L;

	private TripScheduleRepository schedule;
	private CostCalculator calculator;
	private Trip trip;

	@BeforeEach
	void setUp() {
		schedule = mock(TripScheduleRepository.class);
		CostStatsRepository stats = mock(CostStatsRepository.class);
		ExpenseProperties properties = new ExpenseProperties(12, 8_000, 15_000, 10, 5, 5_000, 12_000, 37_500, 66_250, 0.3);
		calculator = new CostCalculator(schedule, stats, properties);

		trip = mock(Trip.class);
		when(trip.getId()).thenReturn(10L);
		when(trip.getNationalityCode()).thenReturn("JP");
		List<TripDay> days = List.of(day(DAY1), day(DAY2), day(DAY3));
		when(schedule.findDays(10L)).thenReturn(days);
		when(schedule.findLegFares(10L)).thenReturn(List.of());
		when(schedule.findFees(anyCollection())).thenReturn(List.of());

		CostStatsRepository.MonthStat month = mock(CostStatsRepository.MonthStat.class);
		when(month.getYm()).thenReturn("202501");
		when(month.getTotalSpendKrw()).thenReturn(100_000_000_000L);
		when(month.getTotalVisitors()).thenReturn(1_000_000L);
		when(month.getSpendSharePct()).thenReturn(BigDecimal.TEN);
		when(month.getVisitorSharePct()).thenReturn(BigDecimal.TEN);
		when(stats.findMonthStats(eq("JP"), any())).thenReturn(List.of(month));
		List<CostStatsRepository.IndustryShare> shares = List.of(
				share(Industry.SHOPPING, "50"), share(Industry.LEISURE, "10"), share(Industry.MEDICAL, "20"));
		when(stats.findIndustryShares(eq("JP"), anyCollection())).thenReturn(shares);
	}

	@Test
	void foodCountsMealTypeRestaurantsSnackPlacesAndBarsAsMealsAndCafesSeparately() {
		givenItems(
				item(DAY1, MealType.LUNCH, "FD", "FD01"),
				item(DAY1, MealType.DINNER, "FD", "FD02"),
				item(DAY1, null, "FD", "FD01"), // 식사류 음식점 (mealType 없이 고른 식당)
				item(DAY1, null, "FD", "FD03"), // 간이음식은 식사로 센다
				item(DAY1, null, "FD", "FD04"), // 주점도 식사로 센다
				item(DAY1, null, "FD", "FD05"), // 카페는 식사로 세지 않고 카페 단가로 더한다
				item(DAY2, MealType.LUNCH, "FD", "FD01"),
				item(DAY2, MealType.DINNER, "FD", "FD02"));

		CostEstimate estimate = calculator.calculate(trip);

		// 1일차: 식사 5끼 × 8,000~15,000 + 카페 1곳 5,000~12,000
		assertThat(food(estimate, 0)).isEqualTo(new CostEstimate.Range(45_000, 87_000));
		assertThat(food(estimate, 1)).isEqualTo(new CostEstimate.Range(16_000, 30_000));
		assertThat(estimate.sources().get(ExpenseItem.FOOD)).isEqualTo(CostEstimate.Source.MEAL_PRICE);
	}

	@Test
	void cafesAddTheirOwnPriceAndDoNotReplaceTheMinimumTwoMeals() {
		givenItems(
				item(DAY1, null, "FD", "FD05"),
				item(DAY1, null, "FD", "FD05"));

		CostEstimate estimate = calculator.calculate(trip);

		// 식사 일정이 없어도 두 끼는 세고, 카페 2곳이 더해진다
		assertThat(food(estimate, 0)).isEqualTo(new CostEstimate.Range(26_000, 54_000));
	}

	@Test
	void cafesAreNotLookedUpForAdmissionFees() {
		givenItems(
				item(DAY1, null, "FD", "FD05"),
				item(DAY1, null, "VE", "VE07"));

		calculator.calculate(trip);

		verify(schedule).findFees(argThat(ids -> ids.size() == 1));
	}

	@Test
	void everyDayCountsAtLeastTwoMeals() {
		// 저녁 음식점을 넣지 못한 날과 일정이 없는 날도 두 끼는 먹는다
		givenItems(item(DAY1, MealType.LUNCH, "FD", "FD01"));

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(food(estimate, 0)).isEqualTo(new CostEstimate.Range(16_000, 30_000));
		assertThat(food(estimate, 1)).isEqualTo(new CostEstimate.Range(16_000, 30_000));
	}

	@Test
	void shoppingIsOnlyOnDaysWithShoppingPlace() {
		givenItems(
				item(DAY1, null, "SH", "SH06"),
				item(DAY2, null, "VE", "VE07"));

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(shopping(estimate, 0)).isEqualTo(new CostEstimate.Range(15_000, 15_000));
		assertThat(shopping(estimate, 1)).isEqualTo(CostEstimate.Range.ZERO);
		assertThat(shopping(estimate, 2)).isEqualTo(CostEstimate.Range.ZERO);
	}

	@Test
	void reducedShoppingDayCountsOnceNoMatterHowManyPlaces() {
		givenItems(
				item(DAY1, null, "SH", "SH06"),
				item(DAY1, null, "SH", "SH06"),
				item(DAY1, null, "SH", "SH06"),
				item(DAY2, null, "SH", "SH05"),
				item(DAY2, null, "SH", "SH07"));

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(shopping(estimate, 0)).isEqualTo(new CostEstimate.Range(15_000, 15_000));
		assertThat(shopping(estimate, 1)).isEqualTo(new CostEstimate.Range(15_000, 15_000));
	}

	@Test
	void dayWithReducedPlaceAndDepartmentStoreOrMallIsNotReduced() {
		givenItems(
				item(DAY1, null, "SH", "SH06"),
				item(DAY1, null, "SH", "SH01"),
				item(DAY2, null, "SH", "SH07"),
				item(DAY2, null, "SH", "SH02"));

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(shopping(estimate, 0)).isEqualTo(new CostEstimate.Range(50_000, 50_000));
		assertThat(shopping(estimate, 1)).isEqualTo(new CostEstimate.Range(50_000, 50_000));
	}

	@Test
	void otherIsLeisureOnlyAndOnlyOnDaysWithLeisurePlace() {
		givenItems(
				item(DAY1, null, "LS", "LS01"),
				item(DAY2, null, "EX", "EX07"),
				item(DAY3, null, "VE", "VE02"),
				item(DAY3, null, "EV", "EV02")); // 축제·공연·행사는 기타에 넣지 않는다

		CostEstimate estimate = calculator.calculate(trip);

		// 의료(20%)는 빼고 레저(10%)만: 1인 1일 10만원 × 10% = 1만원
		assertThat(other(estimate, 0)).isEqualTo(new CostEstimate.Range(10_000, 10_000));
		assertThat(other(estimate, 1)).isEqualTo(new CostEstimate.Range(10_000, 10_000));
		assertThat(other(estimate, 2)).isEqualTo(new CostEstimate.Range(10_000, 10_000));
	}

	@Test
	void festivalOrPerformanceAloneDoesNotAddOther() {
		givenItems(item(DAY1, null, "EV", "EV02"));

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(other(estimate, 0)).isEqualTo(CostEstimate.Range.ZERO);
	}

	@Test
	void variesFeePlaceUsesClassRangeWhenEnoughSamples() {
		TripScheduleRepository.ClassFeeRange exhibition = classFee("VE07", 3_000, 10_000);
		when(schedule.findClassFeeRanges(5)).thenReturn(List.of(exhibition));
		givenItems(
				itemWithFee(DAY1, "VE", "VE07", FeeType.VARIES),
				itemWithFee(DAY2, "VE", "VE07", FeeType.FREE), // 무료는 그대로 0원
				itemWithFee(DAY3, "VE", "VE07", FeeType.UNKNOWN)); // 미상은 하한 0원, 상한만 분류 통계 상한

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(sightseeing(estimate, 0)).isEqualTo(new CostEstimate.Range(3_000, 10_000));
		assertThat(sightseeing(estimate, 1)).isEqualTo(CostEstimate.Range.ZERO);
		assertThat(sightseeing(estimate, 2)).isEqualTo(new CostEstimate.Range(0, 10_000));
		// 상이를 통계로 채운 장소는 요금 정보 없음에서 빠지고, 미상 장소만 센다
		assertThat(estimate.feeUnknownPlaces()).isEqualTo(1);
	}

	@Test
	void variesFeePerformancePlaceUsesPerformanceRangeButFreeAndUnknownStayZero() {
		givenItems(
				itemWithFee(DAY1, "VE", "VE06", FeeType.VARIES), // 공연시설: 요금을 몰라 공연 대표 구간
				itemWithFee(DAY2, "EV", "EV02", FeeType.FREE), // 무료 공연은 0원
				itemWithFee(DAY3, "EV", "EV02", FeeType.UNKNOWN)); // 요금이 미상인 공연은 하한 0원, 상한만 공연 대표 구간 상한

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(sightseeing(estimate, 0)).isEqualTo(new CostEstimate.Range(37_500, 66_250));
		assertThat(sightseeing(estimate, 1)).isEqualTo(CostEstimate.Range.ZERO);
		assertThat(sightseeing(estimate, 2)).isEqualTo(new CostEstimate.Range(0, 66_250));
		assertThat(estimate.feeUnknownPlaces()).isEqualTo(1);
	}

	@Test
	void knownAdultFeeWinsOverClassRange() {
		TripScheduleRepository.ClassFeeRange exhibition = classFee("VE07", 3_000, 10_000);
		when(schedule.findClassFeeRanges(5)).thenReturn(List.of(exhibition));
		TripScheduleRepository.ItemRef known = itemWithFee(DAY1, "VE", "VE07", FeeType.VARIES);
		TripScheduleRepository.FeeRow fee = mock(TripScheduleRepository.FeeRow.class);
		Long knownPlaceId = known.getPlaceId();
		when(fee.getPlaceId()).thenReturn(knownPlaceId);
		when(fee.getAudience()).thenReturn(com.tukorea.gdgoc.koready.domain.place.entity.FeeAudience.ADULT);
		when(fee.getAmountKrw()).thenReturn(7_000);
		when(schedule.findFees(anyCollection())).thenReturn(List.of(fee));
		givenItems(known);

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(sightseeing(estimate, 0)).isEqualTo(new CostEstimate.Range(7_000, 7_000));
	}

	@Test
	void shoppingPlacesAreNotLookedUpForAdmissionFeesNorCountedAsUnknown() {
		TripScheduleRepository.ItemRef market = itemWithFee(DAY1, "SH", "SH06", FeeType.UNKNOWN);
		TripScheduleRepository.ItemRef exhibition = itemWithFee(DAY1, "VE", "VE09", FeeType.UNKNOWN);
		givenItems(market, exhibition);

		CostEstimate estimate = calculator.calculate(trip);

		// 쇼핑 장소는 입장료 조회·요금 정보 없음 집계에서 빠지고, 쇼핑 항목(카드 통계)은 그대로 들어간다
		verify(schedule).findFees(argThat(ids -> ids.size() == 1));
		assertThat(estimate.feeUnknownPlaces()).isEqualTo(1);
		assertThat(sightseeing(estimate, 0)).isEqualTo(CostEstimate.Range.ZERO);
		assertThat(shopping(estimate, 0)).isEqualTo(new CostEstimate.Range(15_000, 15_000));
	}

	@Test
	void mealAndFeeAreNotCountedTwice() {
		// 식사 자리는 입장료 계산에서 빠지고, 식사가 아닌 장소만 요금을 조회한다
		givenItems(
				item(DAY1, MealType.LUNCH, "FD", "FD01"),
				item(DAY1, null, "VE", "VE07"));

		calculator.calculate(trip);

		verify(schedule).findFees(argThat(ids -> ids.size() == 1));
	}

	@Test
	void placeSpendingFollowsTheEstimateRules() {
		TripScheduleRepository.ClassFeeRange exhibition = classFee("VE07", 3_000, 10_000);
		when(schedule.findClassFeeRanges(5)).thenReturn(List.of(exhibition));
		List<Place> places = List.of(place(1, "SH", "SH01", FeeType.UNKNOWN), place(2, "SH", "SH06", FeeType.UNKNOWN),
				place(3, "EX", "EX07", FeeType.FREE), place(4, "FD", "FD05", FeeType.UNKNOWN),
				place(5, "VE", "VE07", FeeType.VARIES), place(6, "VE", "VE07", FeeType.UNKNOWN));

		PlaceSpending.Estimate estimate = calculator.placeSpending("JP", places);

		assertThat(estimate.dailyBaseKrw()).isEqualTo(23_000); // 두 끼 16,000~30,000의 중간값
		assertThat(estimate.byPlace()).isEqualTo(Map.of(
				1L, new PlaceSpending.Spend(50_000, 0, 0),
				2L, new PlaceSpending.Spend(15_000, 0, 0),
				3L, new PlaceSpending.Spend(0, 10_000, 0),
				4L, new PlaceSpending.Spend(0, 0, 8_500),
				5L, new PlaceSpending.Spend(0, 0, 3_000),
				6L, PlaceSpending.Spend.NONE)); // 요금 미상은 돈이 드는 곳으로 치지 않는다
	}

	private static Place place(long id, String class1, String class2, FeeType feeType) {
		Place place = mock(Place.class);
		when(place.getId()).thenReturn(id);
		when(place.getClass1Code()).thenReturn(class1);
		when(place.getClass2Code()).thenReturn(class2);
		when(place.getFeeType()).thenReturn(feeType);
		return place;
	}

	private void givenItems(TripScheduleRepository.ItemRef... items) {
		when(schedule.findItems(10L)).thenReturn(List.of(items));
	}

	private static CostEstimate.Range food(CostEstimate estimate, int dayIndex) {
		return estimate.days().get(dayIndex).items().get(ExpenseItem.FOOD);
	}

	private static CostEstimate.Range shopping(CostEstimate estimate, int dayIndex) {
		return estimate.days().get(dayIndex).items().get(ExpenseItem.SHOPPING);
	}

	private static CostEstimate.Range sightseeing(CostEstimate estimate, int dayIndex) {
		return estimate.days().get(dayIndex).items().get(ExpenseItem.SIGHTSEEING);
	}

	private static TripScheduleRepository.ClassFeeRange classFee(String class2, int min, int max) {
		TripScheduleRepository.ClassFeeRange range = mock(TripScheduleRepository.ClassFeeRange.class);
		when(range.getClass2Code()).thenReturn(class2);
		when(range.getMinKrw()).thenReturn(min);
		when(range.getMaxKrw()).thenReturn(max);
		return range;
	}

	private static TripScheduleRepository.ItemRef itemWithFee(long dayId, String class1, String class2, FeeType feeType) {
		TripScheduleRepository.ItemRef item = item(dayId, null, class1, class2);
		when(item.getFeeType()).thenReturn(feeType);
		return item;
	}

	private static CostEstimate.Range other(CostEstimate estimate, int dayIndex) {
		return estimate.days().get(dayIndex).items().get(ExpenseItem.OTHER);
	}

	private static TripDay day(long id) {
		TripDay day = mock(TripDay.class);
		when(day.getId()).thenReturn(id);
		return day;
	}

	private static long nextPlaceId = 100L;

	private static TripScheduleRepository.ItemRef item(long dayId, MealType mealType, String class1, String class2) {
		TripScheduleRepository.ItemRef item = mock(TripScheduleRepository.ItemRef.class);
		when(item.getDayId()).thenReturn(dayId);
		when(item.getMealType()).thenReturn(mealType);
		when(item.getPlaceId()).thenReturn(nextPlaceId++);
		when(item.getClass1Code()).thenReturn(class1);
		when(item.getClass2Code()).thenReturn(class2);
		return item;
	}

	private static CostStatsRepository.IndustryShare share(Industry industry, String pct) {
		CostStatsRepository.IndustryShare share = mock(CostStatsRepository.IndustryShare.class);
		when(share.getYm()).thenReturn("202501");
		when(share.getIndustry()).thenReturn(industry);
		when(share.getSharePct()).thenReturn(new BigDecimal(pct));
		return share;
	}
}
