package com.tukorea.gdgoc.koready.domain.expense.service;

import com.tukorea.gdgoc.koready.domain.datalab.entity.Industry;
import com.tukorea.gdgoc.koready.domain.expense.config.ExpenseProperties;
import com.tukorea.gdgoc.koready.domain.expense.entity.ExpenseItem;
import com.tukorea.gdgoc.koready.domain.expense.repository.CostStatsRepository;
import com.tukorea.gdgoc.koready.domain.expense.repository.TripScheduleRepository;
import com.tukorea.gdgoc.koready.domain.place.entity.FeeAudience;
import com.tukorea.gdgoc.koready.domain.place.entity.FeeType;
import com.tukorea.gdgoc.koready.domain.trip.entity.Trip;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripDay;
import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

/**
 * 여행 일정으로 항목별·일자별 1인 예상 경비 범위를 계산한다. 숙박·항공은 경비에 넣지 않는다.
 * <ul>
 *   <li>식비: 그날 식사 수 × 1끼 단가 범위(설정값). 식사 수는 식사 일정(mealType이 있거나 식사류 음식점(한식·외국식)인 일정) 수이고,
 *       음식점을 넣지 못했거나 지운 날도 점심·저녁 두 끼는 센다. 카페·간이음식은 식사로 세지 않는다</li>
 *   <li>기타: 레저 업종 카드 소비 통계(국적별 1일 1인)를 체험·레저 장소가 있는 날에만 넣는다. 의료·여행 업종은 넣지 않는다</li>
 *   <li>쇼핑: 쇼핑 업종 카드 소비 통계(국적별 1일 1인)를 쇼핑 장소가 있는 날에만 넣는다</li>
 *   <li>쇼핑·기타 공통: 방한 외국인 카드 소비 통계(국적별) → 1인 평균 소비 × 업종 비율 ÷ 체류일 가정. 최근 월들의 최소~최대가 범위</li>
 *   <li>교통: 이동 구간(Leg) 운임 합계 (택시 요금은 계산하지 않는다). 최소=최대</li>
 *   <li>관광·입장료: 식사 자리가 아닌 일정 장소의 성인 요금. 같은 장소의 성인 요금이 여럿이면 최소~최대</li>
 * </ul>
 * 데이터 한계(요금 정보 없는 장소 수, 운임을 받지 못한 구간 수)와 통계 기간도 함께 돌려준다.
 */
@Component
@RequiredArgsConstructor
class CostCalculator {

	private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

	/**
	 * 카드 통계 업종을 경비 항목으로 묶는 규칙. 숙박(LODGING)은 경비에서 빼고, 교통(TRANSPORT)은 이동 구간 운임으로 계산한다.
	 * 업종 묶음은 팀 확인이 필요하다.
	 */
	private static final Map<ExpenseItem, Set<Industry>> STAT_ITEMS = Map.of(
			ExpenseItem.SHOPPING, Set.of(Industry.SHOPPING),
			ExpenseItem.OTHER, Set.of(Industry.LEISURE));

	/**
	 * 식사로 세는 음식점 중분류: FD01(한식 등 식당), FD02(중식·일식·서양식 등 외국식).
	 * FD03(간이음식)·FD05(카페·찻집)는 식사로 세지 않는다. 간이음식 처리는 팀 확인이 필요하다.
	 */
	private static final Set<String> MEAL_CLASS2_CODES = Set.of("FD01", "FD02");

	/**
	 * 기타(레저)를 넣는 장소: 레저스포츠(LS)·체험관광(EX) 대분류, 테마공원(VE02) 중분류.
	 * 의료·여행 업종은 일정에 고를 장소가 없어 경비에서 뺀다. 축제·공연·행사(EV)는 팀 확인이 필요해 넣지 않았다.
	 */
	private static final Set<String> LEISURE_CLASS1_CODES = Set.of("LS", "EX");
	private static final Set<String> LEISURE_CLASS2_CODES = Set.of("VE02");

	/** 쇼핑을 넣는 장소: 쇼핑(SH) 대분류 전체 (백화점·쇼핑몰·면세점·전문상가·시장 등) */
	private static final Set<String> SHOPPING_CLASS1_CODES = Set.of("SH");

	/** 식사 일정이 적어도 하루에 세는 식사 수 (점심·저녁) */
	private static final int MIN_MEALS_PER_DAY = 2;

	private final TripScheduleRepository schedule;
	private final CostStatsRepository stats;
	private final ExpenseProperties properties;

	CostEstimate calculate(Trip trip) {
		List<TripDay> days = schedule.findDays(trip.getId());
		if (days.isEmpty()) {
			throw new ApiException(ErrorCode.ROUTE_NOT_CREATED);
		}
		Set<String> statMonths = new TreeSet<>();
		Map<ExpenseItem, CostEstimate.Range> statPerDay = statPerDay(trip.getNationalityCode(), statMonths);
		List<TripScheduleRepository.LegFare> legs = schedule.findLegFares(trip.getId());
		Map<Long, Integer> fareByDay = fareByDay(legs);
		int fareUnavailableLegs = (int) legs.stream().filter(leg -> leg.getFareKrw() == null).count();
		List<TripScheduleRepository.ItemRef> scheduleItems = schedule.findItems(trip.getId());
		Map<Long, CostEstimate.Range> foodByDay = foodByDay(days, scheduleItems);
		Set<Long> shoppingDays = scheduleItems.stream()
				.filter(CostCalculator::isShopping)
				.map(TripScheduleRepository.ItemRef::getDayId)
				.collect(Collectors.toSet());
		Set<Long> leisureDays = scheduleItems.stream()
				.filter(CostCalculator::isLeisure)
				.map(TripScheduleRepository.ItemRef::getDayId)
				.collect(Collectors.toSet());
		Fees fees = feeByDay(scheduleItems);

		List<CostEstimate.Day> result = new ArrayList<>();
		for (TripDay day : days) {
			Map<ExpenseItem, CostEstimate.Range> items = new EnumMap<>(ExpenseItem.class);
			for (ExpenseItem item : STAT_ITEMS.keySet()) {
				items.put(item, statPerDay.getOrDefault(item, CostEstimate.Range.ZERO));
			}
			if (!shoppingDays.contains(day.getId())) {
				items.put(ExpenseItem.SHOPPING, CostEstimate.Range.ZERO);
			}
			if (!leisureDays.contains(day.getId())) {
				items.put(ExpenseItem.OTHER, CostEstimate.Range.ZERO);
			}
			items.put(ExpenseItem.FOOD, foodByDay.get(day.getId()));
			int fare = fareByDay.getOrDefault(day.getId(), 0);
			items.put(ExpenseItem.TRANSPORT, new CostEstimate.Range(fare, fare));
			items.put(ExpenseItem.SIGHTSEEING, fees.byDay().getOrDefault(day.getId(), CostEstimate.Range.ZERO));
			result.add(new CostEstimate.Day(day, items));
		}

		CostEstimate.Source statSource = statPerDay.isEmpty() ? CostEstimate.Source.NO_DATA : CostEstimate.Source.CARD_STATS;
		Map<ExpenseItem, CostEstimate.Source> sources = new EnumMap<>(ExpenseItem.class);
		for (ExpenseItem item : STAT_ITEMS.keySet()) {
			sources.put(item, statSource);
		}
		sources.put(ExpenseItem.FOOD, CostEstimate.Source.MEAL_PRICE);
		sources.put(ExpenseItem.TRANSPORT, CostEstimate.Source.ROUTE_FARES);
		sources.put(ExpenseItem.SIGHTSEEING, CostEstimate.Source.PLACE_FEES);
		return new CostEstimate(result, sources, List.copyOf(statMonths), fees.unknownPlaces(), fareUnavailableLegs);
	}

	/** 쇼핑·기타의 1일 1인 범위. 통계가 없는 국적이면 빈 맵. 계산에 쓴 달을 usedMonths에 담는다 */
	private Map<ExpenseItem, CostEstimate.Range> statPerDay(String countryCode, Set<String> usedMonths) {
		List<CostStatsRepository.MonthStat> months =
				stats.findMonthStats(countryCode, PageRequest.of(0, Math.max(1, properties.statMonths())));
		if (months.isEmpty()) {
			return Map.of();
		}
		List<String> yms = months.stream().map(CostStatsRepository.MonthStat::getYm).toList();
		Map<String, Map<Industry, BigDecimal>> sharesByMonth = new HashMap<>();
		for (CostStatsRepository.IndustryShare share : stats.findIndustryShares(countryCode, yms)) {
			sharesByMonth.computeIfAbsent(share.getYm(), ym -> new EnumMap<>(Industry.class))
					.put(share.getIndustry(), share.getSharePct());
		}

		BigDecimal stayDays = BigDecimal.valueOf(Math.max(1, properties.referenceStayDays()));
		Map<ExpenseItem, int[]> bounds = new EnumMap<>(ExpenseItem.class);
		for (CostStatsRepository.MonthStat month : months) {
			Map<Industry, BigDecimal> shares = sharesByMonth.get(month.getYm());
			if (shares == null) {
				continue;
			}
			// 그 달 해당 국적 방문자 1인 평균 카드 소비 = (전체 소비액 × 소비 비율) ÷ (전체 방문자 × 방문 비율)
			BigDecimal numerator = BigDecimal.valueOf(month.getTotalSpendKrw()).multiply(month.getSpendSharePct());
			BigDecimal denominator = BigDecimal.valueOf(month.getTotalVisitors()).multiply(month.getVisitorSharePct());
			if (denominator.signum() <= 0) {
				continue;
			}
			usedMonths.add(month.getYm());
			BigDecimal perVisitor = numerator.divide(denominator, MathContext.DECIMAL64);
			for (Map.Entry<ExpenseItem, Set<Industry>> entry : STAT_ITEMS.entrySet()) {
				BigDecimal sharePct = entry.getValue().stream()
						.map(shares::get)
						.filter(java.util.Objects::nonNull)
						.reduce(BigDecimal.ZERO, BigDecimal::add);
				int perDay = perVisitor.multiply(sharePct).divide(HUNDRED, MathContext.DECIMAL64)
						.divide(stayDays, MathContext.DECIMAL64)
						.setScale(0, RoundingMode.HALF_UP).intValue();
				int[] bound = bounds.computeIfAbsent(entry.getKey(), item -> new int[] {perDay, perDay});
				bound[0] = Math.min(bound[0], perDay);
				bound[1] = Math.max(bound[1], perDay);
			}
		}
		return bounds.entrySet().stream().collect(Collectors.toMap(
				Map.Entry::getKey, e -> new CostEstimate.Range(e.getValue()[0], e.getValue()[1]),
				(a, b) -> a, () -> new EnumMap<>(ExpenseItem.class)));
	}

	/** 일자별 이동 운임 합계. 운임을 못 받은 구간은 0으로 본다 */
	private static Map<Long, Integer> fareByDay(List<TripScheduleRepository.LegFare> legs) {
		Map<Long, Integer> sums = new HashMap<>();
		for (TripScheduleRepository.LegFare leg : legs) {
			if (leg.getFareKrw() != null) {
				sums.merge(leg.getDayId(), leg.getFareKrw(), Integer::sum);
			}
		}
		return sums;
	}

	/** 일자별 식비 범위 = 식사 수(식사 일정 수, 적어도 두 끼) × 1끼 단가 범위 */
	private Map<Long, CostEstimate.Range> foodByDay(List<TripDay> days,
			List<TripScheduleRepository.ItemRef> scheduleItems) {
		int min = Math.max(0, properties.mealPriceMinKrw());
		int max = Math.max(min, properties.mealPriceMaxKrw());
		CostEstimate.Range perMeal = new CostEstimate.Range(min, max);
		Map<Long, Integer> mealCounts = new HashMap<>();
		for (TripScheduleRepository.ItemRef item : scheduleItems) {
			if (isMeal(item)) {
				mealCounts.merge(item.getDayId(), 1, Integer::sum);
			}
		}
		Map<Long, CostEstimate.Range> byDay = new HashMap<>();
		for (TripDay day : days) {
			byDay.put(day.getId(), perMeal.times(Math.max(MIN_MEALS_PER_DAY, mealCounts.getOrDefault(day.getId(), 0))));
		}
		return byDay;
	}

	private static boolean isShopping(TripScheduleRepository.ItemRef item) {
		return SHOPPING_CLASS1_CODES.contains(item.getClass1Code());
	}

	private static boolean isLeisure(TripScheduleRepository.ItemRef item) {
		return LEISURE_CLASS1_CODES.contains(item.getClass1Code()) || LEISURE_CLASS2_CODES.contains(item.getClass2Code());
	}

	private static boolean isMeal(TripScheduleRepository.ItemRef item) {
		return item.getMealType() != null || MEAL_CLASS2_CODES.contains(item.getClass2Code());
	}

	/** 일자별 입장료 범위와 성인 요금을 모르는 장소 수 (무료 장소 제외) */
	private record Fees(Map<Long, CostEstimate.Range> byDay, int unknownPlaces) {
	}

	/** 일자별 입장료 범위 (식사 자리는 식비로 보므로 뺀다) */
	private Fees feeByDay(List<TripScheduleRepository.ItemRef> scheduleItems) {
		List<TripScheduleRepository.ItemRef> items = scheduleItems.stream()
				.filter(item -> !isMeal(item))
				.toList();
		if (items.isEmpty()) {
			return new Fees(Map.of(), 0);
		}
		Set<Long> placeIds = items.stream().map(TripScheduleRepository.ItemRef::getPlaceId).collect(Collectors.toSet());
		// 무료 장소는 요금 행이 없어도 0원이 맞으므로 요금 정보 없음에 세지 않는다
		Set<Long> freePlaces = items.stream()
				.filter(item -> item.getFeeType() == FeeType.FREE)
				.map(TripScheduleRepository.ItemRef::getPlaceId)
				.collect(Collectors.toSet());
		Map<Long, List<Integer>> adultAmounts = new HashMap<>();
		for (TripScheduleRepository.FeeRow fee : schedule.findFees(placeIds)) {
			if (fee.getAudience() == FeeAudience.ADULT) {
				adultAmounts.computeIfAbsent(fee.getPlaceId(), id -> new ArrayList<>()).add(fee.getAmountKrw());
			}
		}
		// 성인 요금 범위. 성인 요금 정보가 없는 장소는 0원으로 본다
		Map<Long, CostEstimate.Range> feeByPlace = new HashMap<>();
		adultAmounts.forEach((placeId, list) ->
				feeByPlace.put(placeId, new CostEstimate.Range(Collections.min(list), Collections.max(list))));

		Map<Long, CostEstimate.Range> byDay = new HashMap<>();
		for (TripScheduleRepository.ItemRef item : items) {
			byDay.merge(item.getDayId(), feeByPlace.getOrDefault(item.getPlaceId(), CostEstimate.Range.ZERO),
					CostEstimate.Range::plus);
		}
		// 성인 요금을 모르는 유료·상이·미상 장소 (0원으로 계산했다)
		int unknownPlaces = (int) placeIds.stream()
				.filter(id -> !freePlaces.contains(id) && !feeByPlace.containsKey(id))
				.count();
		return new Fees(byDay, unknownPlaces);
	}
}
