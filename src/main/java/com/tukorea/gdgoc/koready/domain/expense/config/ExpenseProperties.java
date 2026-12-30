package com.tukorea.gdgoc.koready.domain.expense.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 예상 경비 계산 설정 ({@code koready.expense.*}).
 *
 * @param statMonths        통계 범위를 잡을 때 쓰는 최근 월 수 (월별 1일 1인 평균의 최소~최대가 경비 범위가 된다)
 * @param mealPriceMinKrw   식사 1끼 1인 최소 단가 (원). 식비는 식사 수(적어도 하루 두 끼) × 1끼 단가 범위로 계산한다 (2026년 11월 서울 외식 평균 가격, 행정안전부 지방물가정보: 김치찌개 백반 8,923원을 반올림)
 * @param mealPriceMaxKrw   식사 1끼 1인 최대 단가 (원) (같은 자료의 삼겹살 200g 21,509원을 반올림)
 * @param maxOtherItems     실제 지출 저장(API 명세 29)에서 받는 기타 항목 수 한도
 * @param performanceFeeMinKrw 공연(공연시설·공연) 1회 관람 1인 최소 요금 (원). 요금을 모르는 공연 장소의 입장료로 쓴다 (임시값 — 확인된 공연 요금 12곳의 하위 25%, 외부 조사로 보강 필요)
 * @param performanceFeeMaxKrw 공연 1회 관람 1인 최대 요금 (원) (임시값 — 확인된 공연 요금 12곳의 상위 75%)
 * @param cafePriceMinKrw   카페 1곳 방문당 1인 최소 지출 (원) (임시값 — 근거 보강 필요)
 * @param cafePriceMaxKrw   카페 1곳 방문당 1인 최대 지출 (원) (임시값 — 근거 보강 필요)
 * @param reducedShoppingWeight 그날 쇼핑 장소가 전문상가(SH05)·시장(SH06)·기타쇼핑시설(SH07)뿐일 때 쇼핑 통계 금액에 곱하는 비율 (0~1, 임시값 — 근거 없음, 팀 확인 필요)
 * @param feeEstimateMinSamples 요금을 모르는 장소의 입장료를 중분류 통계로 채울 때, 그 중분류에 성인 요금이 있는 장소가 적어도 이만큼 있어야 한다 (임시값 — 팀 확인 필요)
 */
@ConfigurationProperties(prefix = "koready.expense")
public record ExpenseProperties(
		@DefaultValue("12") int statMonths,
		@DefaultValue("9000") int mealPriceMinKrw,
		@DefaultValue("21500") int mealPriceMaxKrw,
		@DefaultValue("10") int maxOtherItems,
		@DefaultValue("5") int feeEstimateMinSamples,
		@DefaultValue("5000") int cafePriceMinKrw,
		@DefaultValue("12000") int cafePriceMaxKrw,
		@DefaultValue("37500") int performanceFeeMinKrw,
		@DefaultValue("66250") int performanceFeeMaxKrw,
		@DefaultValue("0.3") double reducedShoppingWeight) {
}
