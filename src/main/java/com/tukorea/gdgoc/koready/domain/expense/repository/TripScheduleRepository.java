package com.tukorea.gdgoc.koready.domain.expense.repository;

import com.tukorea.gdgoc.koready.domain.place.entity.FeeAudience;
import com.tukorea.gdgoc.koready.domain.place.entity.FeeType;
import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripDay;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

/**
 * 예상 경비 계산용 여행 일정 조회 (읽기 전용). 일정을 만들고 바꾸는 일은 trip 도메인이 한다.
 */
public interface TripScheduleRepository extends Repository<TripDay, Long> {

	@Query("select d from TripDay d where d.trip.id = :tripId order by d.dayNumber")
	List<TripDay> findDays(Long tripId);

	/** 여행의 모든 이동 구간 운임 (운임을 못 받은 구간은 null) */
	@Query("select l.tripDay.id as dayId, l.fareKrw as fareKrw from Leg l where l.tripDay.trip.id = :tripId")
	List<LegFare> findLegFares(Long tripId);

	/** 여행의 모든 일정 항목 (식사 자리면 mealType이 있다). feeType은 장소의 요금 유형, class2Code는 장소의 중분류 */
	@Query("select i.tripDay.id as dayId, i.mealType as mealType, i.place.id as placeId, i.place.feeType as feeType, "
			+ "i.place.class1Code as class1Code, i.place.class2Code as class2Code "
			+ "from TripItem i where i.tripDay.trip.id = :tripId")
	List<ItemRef> findItems(Long tripId);

	@Query("select f.place.id as placeId, f.audience as audience, f.amountKrw as amountKrw "
			+ "from PlaceFee f where f.place.id in :placeIds")
	List<FeeRow> findFees(Collection<Long> placeIds);

	/**
	 * 중분류별 성인 입장료 범위 통계. 장소마다 성인 요금의 최소·최대를 구하고, 하한은 최소값들의 하위 25%, 상한은 최대값들의 상위 75%다.
	 * 성인 요금이 있는 장소가 minSamples곳 미만인 중분류는 나오지 않는다
	 */
	@Query(value = """
			select p.class2_code as class2Code,
			       cast(percentile_cont(0.25) within group (order by a.lo) as integer) as minKrw,
			       cast(percentile_cont(0.75) within group (order by a.hi) as integer) as maxKrw
			from (select f.place_id, min(f.amount_krw) as lo, max(f.amount_krw) as hi
			      from place_fees f where f.audience = 'ADULT' group by f.place_id) a
			join places p on p.id = a.place_id
			group by p.class2_code
			having count(*) >= :minSamples
			""", nativeQuery = true)
	List<ClassFeeRange> findClassFeeRanges(int minSamples);

	interface LegFare {
		Long getDayId();

		Integer getFareKrw();
	}

	interface ItemRef {
		Long getDayId();

		MealType getMealType();

		Long getPlaceId();

		FeeType getFeeType();

		String getClass1Code();

		String getClass2Code();
	}

	interface ClassFeeRange {
		String getClass2Code();

		Integer getMinKrw();

		Integer getMaxKrw();
	}

	interface FeeRow {
		Long getPlaceId();

		FeeAudience getAudience();

		Integer getAmountKrw();
	}
}
