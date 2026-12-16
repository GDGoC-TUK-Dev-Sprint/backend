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
import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import com.tukorea.gdgoc.koready.domain.trip.entity.Trip;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripDay;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 일정 장소로 항목별·일자별 경비를 가르는 규칙 (식비는 식사 수(적어도 두 끼), 쇼핑·기타는 해당 장소가 있는 날만).
 * 통계는 1인 월 평균 소비 70만원, 쇼핑 50%·레저 10%로 두어 하루 쇼핑 5만원, 레저 1만원이 된다 (체류일 7일 가정).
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
		ExpenseProperties properties = new ExpenseProperties(7, 12, 8_000, 15_000, 10);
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
		when(month.getTotalSpendKrw()).thenReturn(700_000_000_000L);
		when(month.getTotalVisitors()).thenReturn(1_000_000L);
		when(month.getSpendSharePct()).thenReturn(BigDecimal.TEN);
		when(month.getVisitorSharePct()).thenReturn(BigDecimal.TEN);
		when(stats.findMonthStats(eq("JP"), any())).thenReturn(List.of(month));
		List<CostStatsRepository.IndustryShare> shares = List.of(
				share(Industry.SHOPPING, "50"), share(Industry.LEISURE, "10"), share(Industry.MEDICAL, "20"));
		when(stats.findIndustryShares(eq("JP"), anyCollection())).thenReturn(shares);
	}

	@Test
	void foodCountsMealTypeAndRestaurantsButNotCafesOrSnacks() {
		givenItems(
				item(DAY1, MealType.LUNCH, "FD", "FD01"),
				item(DAY1, MealType.DINNER, "FD", "FD02"),
				item(DAY1, null, "FD", "FD01"), // 식사류 음식점 (mealType 없이 고른 식당)
				item(DAY1, null, "FD", "FD05"), // 카페
				item(DAY1, null, "FD", "FD03"), // 간이음식
				item(DAY2, MealType.LUNCH, "FD", "FD01"),
				item(DAY2, MealType.DINNER, "FD", "FD02"));

		CostEstimate estimate = calculator.calculate(trip);

		assertThat(food(estimate, 0)).isEqualTo(new CostEstimate.Range(24_000, 45_000));
		assertThat(food(estimate, 1)).isEqualTo(new CostEstimate.Range(16_000, 30_000));
		assertThat(estimate.sources().get(ExpenseItem.FOOD)).isEqualTo(CostEstimate.Source.MEAL_PRICE);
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

		assertThat(shopping(estimate, 0)).isEqualTo(new CostEstimate.Range(50_000, 50_000));
		assertThat(shopping(estimate, 1)).isEqualTo(CostEstimate.Range.ZERO);
		assertThat(shopping(estimate, 2)).isEqualTo(CostEstimate.Range.ZERO);
	}

	@Test
	void otherIsLeisureOnlyAndOnlyOnDaysWithLeisurePlace() {
		givenItems(
				item(DAY1, null, "LS", "LS01"),
				item(DAY2, null, "EX", "EX07"),
				item(DAY3, null, "VE", "VE02"),
				item(DAY3, null, "EV", "EV02")); // 축제·공연·행사는 기타에 넣지 않는다

		CostEstimate estimate = calculator.calculate(trip);

		// 의료(20%)는 빼고 레저(10%)만: 70만원 × 10% ÷ 7일 = 1만원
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
	void mealAndFeeAreNotCountedTwice() {
		// 식사 자리는 입장료 계산에서 빠지고, 식사가 아닌 장소만 요금을 조회한다
		givenItems(
				item(DAY1, MealType.LUNCH, "FD", "FD01"),
				item(DAY1, null, "VE", "VE07"));

		calculator.calculate(trip);

		verify(schedule).findFees(argThat(ids -> ids.size() == 1));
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
