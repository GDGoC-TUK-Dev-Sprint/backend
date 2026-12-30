package com.tukorea.gdgoc.koready.domain.expense.service;

import com.tukorea.gdgoc.koready.domain.datalab.entity.Industry;
import com.tukorea.gdgoc.koready.domain.expense.config.ExpenseProperties;
import com.tukorea.gdgoc.koready.domain.expense.entity.ExpenseItem;
import com.tukorea.gdgoc.koready.domain.expense.repository.CostStatsRepository;
import com.tukorea.gdgoc.koready.domain.expense.repository.TripScheduleRepository;
import com.tukorea.gdgoc.koready.domain.place.entity.FeeAudience;
import com.tukorea.gdgoc.koready.domain.place.entity.FeeType;
import com.tukorea.gdgoc.koready.domain.place.entity.Place;
import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import com.tukorea.gdgoc.koready.domain.trip.entity.Trip;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripDay;
import com.tukorea.gdgoc.koready.domain.trip.service.PlaceSpending;
import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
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
 *   <li>식비: 그날 식사 수 × 1끼 단가 범위(설정값) + 카페 수 × 카페 1곳 단가 범위(설정값). 식사 수는 식사 일정(mealType이 있거나
 *       한식·외국식·간이음식·주점인 일정) 수이고, 음식점을 넣지 못했거나 지운 날도 점심·저녁 두 끼는 센다.
 *       카페·찻집은 식사로 세지 않고 카페 수로 따로 센다</li>
 *   <li>기타: 레저 업종 카드 소비 통계(국적별 1일 1인)를 체험·레저 장소가 있는 날에만 넣는다. 의료·여행 업종은 넣지 않는다</li>
 *   <li>쇼핑: 쇼핑 업종 카드 소비 통계(국적별 1일 1인)를 쇼핑 장소가 있는 날에만 넣는다. 그날 쇼핑 장소가 전문상가·시장·기타쇼핑시설
 *       (SH05·SH06·SH07)뿐이면 가중치(설정값)를 곱해 줄이고, 백화점·쇼핑몰 같은 다른 쇼핑 장소가 하나라도 있으면 줄이지 않는다. 장소가 여럿이어도 하루에 한 번만 센다</li>
 *   <li>쇼핑·기타 공통: 방한 외국인 카드 소비 통계(국적별) → 1인 1일 소비 × 업종 비율. 데이터랩 방문자 수가 일자별 방문자 합계라 소비액 ÷ 방문자 수가 이미 1인 1일 금액이다
 *       (API 명세 25 "데이터랩 1인 1일 업종 금액"). 최근 월들의 최소~최대가 범위</li>
 *   <li>교통: 이동 구간(Leg) 운임 합계 (택시 요금은 계산하지 않는다). 최소=최대</li>
 *   <li>관광·입장료: 식사 자리·카페·쇼핑 장소가 아닌 일정 장소의 성인 요금. 같은 장소의 성인 요금이 여럿이면 최소~최대.
 *       요금 유형이 상이인데 성인 요금이 없는 장소는 같은 중분류의 성인 요금 통계(하위 25%~상위 75%)로 채운다. 표본이 적은 중분류는 채우지 않는다(0원).
 *       요금 유형이 미상인 장소는 무료인지 유료인지 단서가 없어, 하한은 0원(무료일 수 있음)이고 상한만 같은 분류의 통계 상한으로 둔다
 *       (요금 정보 없음으로도 센다). 통계가 없는 분류는 0~0원이다.
 *       공연시설·공연은 통계가 없어 확인된 공연 요금으로 정한 임시 대표 구간(설정값)으로 채운다</li>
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
	 * 식사로 세는 음식점 중분류: FD01(한식 등 식당), FD02(중식·일식·서양식 등 외국식), FD03(간이음식: 제과·분식·치킨 등), FD04(주점).
	 * FD03은 제과처럼 간식에 가까운 곳도, FD04는 술 위주 지출도 식사 단가로 센다 (팀 확인 필요).
	 */
	private static final Set<String> MEAL_CLASS2_CODES = Set.of("FD01", "FD02", "FD03", "FD04");

	/** 요금을 모르면 공연 대표 구간(설정값)으로 채우는 중분류: VE06(공연시설), EV02(공연) */
	private static final Set<String> PERFORMANCE_CLASS2_CODES = Set.of("VE06", "EV02");

	/** 카페로 세는 중분류: FD05(카페·찻집). 식사 단가가 아니라 카페 단가로 센다 */
	private static final Set<String> CAFE_CLASS2_CODES = Set.of("FD05");

	/**
	 * 기타(레저)를 넣는 장소: 레저스포츠(LS)·체험관광(EX) 대분류, 테마공원(VE02) 중분류.
	 * 의료·여행 업종은 일정에 고를 장소가 없어 경비에서 뺀다. 축제·공연·행사(EV)는 팀 확인이 필요해 넣지 않았다.
	 */
	private static final Set<String> LEISURE_CLASS1_CODES = Set.of("LS", "EX");
	private static final Set<String> LEISURE_CLASS2_CODES = Set.of("VE02");

	/** 쇼핑을 넣는 장소: 쇼핑(SH) 대분류 전체 (백화점·쇼핑몰·면세점·전문상가·시장 등) */
	private static final Set<String> SHOPPING_CLASS1_CODES = Set.of("SH");

	/**
	 * 쇼핑 통계에 가중치를 곱하는 중분류: SH05(전문매장/상가), SH06(시장), SH07(기타쇼핑시설: 팝업·브랜드 매장).
	 * 쇼핑·기타 통계는 하루치라 장소 수와 상관없이 하루 한 번 센다
	 */
	private static final Set<String> REDUCED_SHOPPING_CLASS2_CODES = Set.of("SH05", "SH06", "SH07");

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
		Map<Long, Double> shoppingWeightByDay = scheduleItems.stream()
				.filter(CostCalculator::isShopping)
				.collect(Collectors.toMap(TripScheduleRepository.ItemRef::getDayId, this::shoppingWeight, Math::max));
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
			Double shoppingWeight = shoppingWeightByDay.get(day.getId());
			if (shoppingWeight == null) {
				items.put(ExpenseItem.SHOPPING, CostEstimate.Range.ZERO);
			} else if (shoppingWeight < 1) {
				items.put(ExpenseItem.SHOPPING, items.get(ExpenseItem.SHOPPING).scaled(shoppingWeight));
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

	/**
	 * 장소마다 일정에 넣으면 늘어나는 지출. 쇼핑·기타·카페·식비는 범위의 중간값, 입장료는 하한이다
	 * (요금을 모르는 장소를 돈이 드는 곳으로 치지 않게).
	 */
	PlaceSpending.Estimate placeSpending(String countryCode, Collection<Place> places) {
		Map<ExpenseItem, CostEstimate.Range> statPerDay = statPerDay(countryCode, new TreeSet<>());
		CostEstimate.Range shopping = statPerDay.getOrDefault(ExpenseItem.SHOPPING, CostEstimate.Range.ZERO);
		CostEstimate.Range leisure = statPerDay.getOrDefault(ExpenseItem.OTHER, CostEstimate.Range.ZERO);
		List<TripScheduleRepository.ItemRef> items = places.stream()
				.<TripScheduleRepository.ItemRef>map(PlaceAsDay::new)
				.toList();
		Map<Long, CostEstimate.Range> fees = feeByDay(items).byDay();
		Map<Long, PlaceSpending.Spend> byPlace = new HashMap<>();
		for (TripScheduleRepository.ItemRef item : items) {
			int own = isCafe(item) ? (int) perCafe().mid()
					: fees.getOrDefault(item.getPlaceId(), CostEstimate.Range.ZERO).min();
			byPlace.put(item.getPlaceId(), new PlaceSpending.Spend(
					isShopping(item) ? (int) shopping.scaled(shoppingWeight(item)).mid() : 0,
					isLeisure(item) ? (int) leisure.mid() : 0,
					own));
		}
		return new PlaceSpending.Estimate((int) perMeal().times(MIN_MEALS_PER_DAY).mid(), byPlace);
	}

	/** 아직 일정에 넣지 않은 장소. 장소마다 하루로 보아 일자별 계산에서 장소별 금액을 얻는다 */
	private record PlaceAsDay(Place place) implements TripScheduleRepository.ItemRef {

		@Override
		public Long getDayId() {
			return place.getId();
		}

		@Override
		public MealType getMealType() {
			return null;
		}

		@Override
		public Long getPlaceId() {
			return place.getId();
		}

		@Override
		public FeeType getFeeType() {
			return place.getFeeType();
		}

		@Override
		public String getClass1Code() {
			return place.getClass1Code();
		}

		@Override
		public String getClass2Code() {
			return place.getClass2Code();
		}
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

		Map<ExpenseItem, int[]> bounds = new EnumMap<>(ExpenseItem.class);
		for (CostStatsRepository.MonthStat month : months) {
			Map<Industry, BigDecimal> shares = sharesByMonth.get(month.getYm());
			if (shares == null) {
				continue;
			}
			// 그 달 해당 국적 1인 1일 카드 소비 = (전체 소비액 × 소비 비율) ÷ (전체 방문자 × 방문 비율). 방문자 수가 일자별 합계라 이미 1일 기준이다
			BigDecimal numerator = BigDecimal.valueOf(month.getTotalSpendKrw()).multiply(month.getSpendSharePct());
			BigDecimal denominator = BigDecimal.valueOf(month.getTotalVisitors()).multiply(month.getVisitorSharePct());
			if (denominator.signum() <= 0) {
				continue;
			}
			usedMonths.add(month.getYm());
			BigDecimal perVisitorDay = numerator.divide(denominator, MathContext.DECIMAL64);
			for (Map.Entry<ExpenseItem, Set<Industry>> entry : STAT_ITEMS.entrySet()) {
				BigDecimal sharePct = entry.getValue().stream()
						.map(shares::get)
						.filter(java.util.Objects::nonNull)
						.reduce(BigDecimal.ZERO, BigDecimal::add);
				int perDay = perVisitorDay.multiply(sharePct).divide(HUNDRED, MathContext.DECIMAL64)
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

	/** 일자별 식비 범위 = 식사 수(식사 일정 수, 적어도 두 끼) × 1끼 단가 범위 + 카페 수 × 카페 1곳 단가 범위 */
	private Map<Long, CostEstimate.Range> foodByDay(List<TripDay> days,
			List<TripScheduleRepository.ItemRef> scheduleItems) {
		Map<Long, Integer> mealCounts = new HashMap<>();
		Map<Long, Integer> cafeCounts = new HashMap<>();
		for (TripScheduleRepository.ItemRef item : scheduleItems) {
			if (isMeal(item)) {
				mealCounts.merge(item.getDayId(), 1, Integer::sum);
			} else if (isCafe(item)) {
				cafeCounts.merge(item.getDayId(), 1, Integer::sum);
			}
		}
		Map<Long, CostEstimate.Range> byDay = new HashMap<>();
		for (TripDay day : days) {
			CostEstimate.Range meals = perMeal().times(Math.max(MIN_MEALS_PER_DAY, mealCounts.getOrDefault(day.getId(), 0)));
			CostEstimate.Range cafes = perCafe().times(cafeCounts.getOrDefault(day.getId(), 0));
			byDay.put(day.getId(), meals.plus(cafes));
		}
		return byDay;
	}

	/** 식사 1끼 단가 범위 */
	private CostEstimate.Range perMeal() {
		int min = Math.max(0, properties.mealPriceMinKrw());
		return new CostEstimate.Range(min, Math.max(min, properties.mealPriceMaxKrw()));
	}

	/** 카페 1곳 단가 범위 */
	private CostEstimate.Range perCafe() {
		int min = Math.max(0, properties.cafePriceMinKrw());
		return new CostEstimate.Range(min, Math.max(min, properties.cafePriceMaxKrw()));
	}

	/** 쇼핑 장소가 통계 금액에서 차지하는 비율. 전문상가·시장·기타쇼핑시설은 설정값(0~1), 나머지는 1 */
	private double shoppingWeight(TripScheduleRepository.ItemRef item) {
		if (!REDUCED_SHOPPING_CLASS2_CODES.contains(item.getClass2Code())) {
			return 1.0;
		}
		return Math.max(0.0, Math.min(1.0, properties.reducedShoppingWeight()));
	}

	private static boolean isShopping(TripScheduleRepository.ItemRef item) {
		return SHOPPING_CLASS1_CODES.contains(item.getClass1Code());
	}

	private static boolean isLeisure(TripScheduleRepository.ItemRef item) {
		return LEISURE_CLASS1_CODES.contains(item.getClass1Code()) || LEISURE_CLASS2_CODES.contains(item.getClass2Code());
	}

	/** 요금 유형이 미상이라 무료인지 유료인지 단서가 없는 장소 */
	private static boolean isFeeUnclear(TripScheduleRepository.ItemRef item) {
		return item.getFeeType() == FeeType.UNKNOWN;
	}

	/** 요금 유형이 상이(공연별·전시별로 다름)라 성인 요금이 하나로 정해지지 않는 장소. 미상은 단서가 없어 포함하지 않는다 */
	private static boolean isFeeVaries(TripScheduleRepository.ItemRef item) {
		return item.getFeeType() == FeeType.VARIES;
	}

	/** 중분류 코드별 성인 입장료 범위 (표본이 충분한 중분류만) */
	private Map<String, CostEstimate.Range> classFeeRanges() {
		Map<String, CostEstimate.Range> ranges = new HashMap<>();
		for (TripScheduleRepository.ClassFeeRange row : schedule.findClassFeeRanges(properties.feeEstimateMinSamples())) {
			ranges.put(row.getClass2Code(), new CostEstimate.Range(row.getMinKrw(), row.getMaxKrw()));
		}
		return ranges;
	}

	private static boolean isMeal(TripScheduleRepository.ItemRef item) {
		return item.getMealType() != null || MEAL_CLASS2_CODES.contains(item.getClass2Code());
	}

	/** 식사 자리가 아닌 카페·찻집 */
	private static boolean isCafe(TripScheduleRepository.ItemRef item) {
		return !isMeal(item) && CAFE_CLASS2_CODES.contains(item.getClass2Code());
	}

	/** 일자별 입장료 범위와 성인 요금을 모르는 장소 수 (무료 장소 제외) */
	private record Fees(Map<Long, CostEstimate.Range> byDay, int unknownPlaces) {
	}

	/** 일자별 입장료 범위 (식사 자리와 카페는 식비로, 쇼핑 장소는 쇼핑으로 보므로 뺀다) */
	private Fees feeByDay(List<TripScheduleRepository.ItemRef> scheduleItems) {
		List<TripScheduleRepository.ItemRef> items = scheduleItems.stream()
				.filter(item -> !isMeal(item) && !isCafe(item) && !isShopping(item))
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
		// 성인 요금 범위. 성인 요금 정보가 없는 장소는 0원으로 보되, 상이·미상 장소는 중분류 통계가 있으면 그 범위로 채운다
		Map<String, CostEstimate.Range> classRanges = classFeeRanges();
		Map<Long, CostEstimate.Range> feeByPlace = new HashMap<>();
		adultAmounts.forEach((placeId, list) ->
				feeByPlace.put(placeId, new CostEstimate.Range(Collections.min(list), Collections.max(list))));

		CostEstimate.Range performanceRange = new CostEstimate.Range(Math.max(0, properties.performanceFeeMinKrw()),
				Math.max(properties.performanceFeeMinKrw(), properties.performanceFeeMaxKrw()));
		Map<Long, CostEstimate.Range> estimatedByPlace = new HashMap<>();
		Map<Long, CostEstimate.Range> ceilingByPlace = new HashMap<>();
		for (TripScheduleRepository.ItemRef item : items) {
			boolean varies = isFeeVaries(item);
			if ((!varies && !isFeeUnclear(item)) || feeByPlace.containsKey(item.getPlaceId())) {
				continue;
			}
			CostEstimate.Range range = classRanges.get(item.getClass2Code());
			if (range == null && PERFORMANCE_CLASS2_CODES.contains(item.getClass2Code())) {
				range = performanceRange;
			}
			if (range == null) {
				continue;
			}
			if (varies) {
				estimatedByPlace.put(item.getPlaceId(), range);
			} else {
				ceilingByPlace.put(item.getPlaceId(), new CostEstimate.Range(0, range.max()));
			}
		}

		Map<Long, CostEstimate.Range> byDay = new HashMap<>();
		for (TripScheduleRepository.ItemRef item : items) {
			CostEstimate.Range fee = feeByPlace.getOrDefault(item.getPlaceId(),
					estimatedByPlace.getOrDefault(item.getPlaceId(),
							ceilingByPlace.getOrDefault(item.getPlaceId(), CostEstimate.Range.ZERO)));
			byDay.merge(item.getDayId(), fee, CostEstimate.Range::plus);
		}
		// 성인 요금을 모르는 유료·상이·미상 장소 (상이를 분류 통계로 채운 장소는 뺀다. 미상은 하한 0원으로 두므로 센다)
		int unknownPlaces = (int) placeIds.stream()
				.filter(id -> !freePlaces.contains(id) && !feeByPlace.containsKey(id) && !estimatedByPlace.containsKey(id))
				.count();
		return new Fees(byDay, unknownPlaces);
	}
}
