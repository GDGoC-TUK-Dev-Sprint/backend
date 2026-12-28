package com.tukorea.gdgoc.koready.domain.trip.service;

import com.tukorea.gdgoc.koready.domain.place.entity.Place;
import com.tukorea.gdgoc.koready.domain.trip.entity.Trip;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 장소에 들르면 늘어나는 1인 예상 지출. 경비 도메인이 예상 경비와 같은 규칙으로 구현한다.
 * 동선 만들기가 희망 예산에 맞춰 남는 시간을 채우는 데 쓰고, trip이 expense를 부르지 않게 trip 쪽에 둔다 (expense → trip 한 방향).
 */
public interface PlaceSpending {

	/** 트랜잭션 안에서 부른다 */
	Estimate estimate(Trip trip, Collection<Place> places);

	/**
	 * @param dailyBaseKrw 장소와 상관없이 하루에 드는 돈 (두 끼 식비. 교통비는 순서를 정한 뒤에 알 수 있어 뺀다)
	 * @param byPlace 장소 ID마다 지출
	 */
	record Estimate(int dailyBaseKrw, Map<Long, Spend> byPlace) {
	}

	/**
	 * 장소 한 곳의 지출 (원).
	 *
	 * @param shoppingKrw 쇼핑 지출. 하루치 통계라 쇼핑 장소가 여럿이어도 하루에 가장 큰 값 한 번만 든다
	 * @param leisureKrw 체험·레저 지출. 쇼핑처럼 하루 한 번만 든다
	 * @param ownKrw 입장료·카페처럼 들를 때마다 드는 돈
	 */
	record Spend(int shoppingKrw, int leisureKrw, int ownKrw) {

		public static final Spend NONE = new Spend(0, 0, 0);

		/** 하루에 들르는 장소들의 지출 합 */
		static int ofDay(List<Spend> spends) {
			return spends.stream().mapToInt(Spend::shoppingKrw).max().orElse(0)
					+ spends.stream().mapToInt(Spend::leisureKrw).max().orElse(0)
					+ spends.stream().mapToInt(Spend::ownKrw).sum();
		}
	}
}
