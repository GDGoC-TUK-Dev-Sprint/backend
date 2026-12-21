package com.tukorea.gdgoc.koready.domain.expense.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 예상 경비 계산 설정 ({@code koready.expense.*}).
 *
 * @param referenceStayDays 카드 소비 통계의 "1인 평균 소비"를 하루 단위로 바꿀 때 나누는 체류일 가정값 (임시값 — 팀에서 근거 확인 필요)
 * @param statMonths        통계 범위를 잡을 때 쓰는 최근 월 수 (월별 1일 1인 평균의 최소~최대가 경비 범위가 된다)
 * @param mealPriceMinKrw   식사 1끼 1인 최소 단가 (원). 식비는 식사 수(적어도 하루 두 끼) × 1끼 단가 범위로 계산한다 (임시값 — 근거 데이터 필요)
 * @param mealPriceMaxKrw   식사 1끼 1인 최대 단가 (원) (임시값 — 근거 데이터 필요)
 * @param maxOtherItems     실제 지출 저장(API 명세 29)에서 받는 기타 항목 수 한도
 */
@ConfigurationProperties(prefix = "koready.expense")
public record ExpenseProperties(
		@DefaultValue("7") int referenceStayDays,
		@DefaultValue("12") int statMonths,
		@DefaultValue("8000") int mealPriceMinKrw,
		@DefaultValue("15000") int mealPriceMaxKrw,
		@DefaultValue("10") int maxOtherItems) {
}
