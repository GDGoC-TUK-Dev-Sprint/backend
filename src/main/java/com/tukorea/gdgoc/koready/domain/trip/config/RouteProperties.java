package com.tukorea.gdgoc.koready.domain.trip.config;

import com.tukorea.gdgoc.koready.domain.trip.entity.MealType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.LocalTime;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 동선 계산 설정값 ({@code koready.route.*}). 이동 구간을 좌표로 추정할 때와 시각을 이어 붙일 때 쓴다.
 *
 * @param dayStart 숙소 출발 시각이 없을 때 쓰는 하루 시작 시각
 * @param dayEnd 동선 만들기에서 숙소에 돌아와야 하는 시각. 넘기면 하루 시간이 모자란 것이다
 * @param walkMaxDistanceM 직선거리가 이 값(m) 이하면 도보, 넘으면 대중교통으로 추정한다
 * @param detourFactor 직선거리를 실제 이동 거리로 바꾸는 보정 배수
 * @param walkMetersPerMinute 도보 속도
 * @param transitMetersPerMinute 대중교통 속도 (타고 있는 동안)
 * @param transitWaitMinutes 대중교통 대기·환승·역까지 걷는 시간
 * @param lunchStart 점심을 시작할 수 있는 가장 이른 시각
 * @param lunchLatestStart 동선 만들기에서 점심을 시작할 수 있는 가장 늦은 시각
 * @param dinnerStart 저녁을 시작할 수 있는 가장 이른 시각
 * @param dinnerLatestStart 동선 만들기에서 저녁을 시작할 수 있는 가장 늦은 시각
 * @param mealMinutes 음식점을 정하기 전 식사 자리에 잡아 두는 시간
 * @param mealMaxDistanceM 식사 자리 음식점을 찾는, 앞뒤 장소에서의 직선거리(m)
 * @param budgetSignalKrw 희망 예산이 남는 날을 채울 때 인기도 신호 1개와 같게 치는 예상 지출(원). 작을수록 돈을 쓰는 장소를 먼저 넣는다
 *     (임시값 — 근거 없음, 팀 확인 필요)
 */
@Validated
@ConfigurationProperties("koready.route")
public record RouteProperties(
		@NotNull LocalTime dayStart,
		@NotNull LocalTime dayEnd,
		@Min(1) int walkMaxDistanceM,
		@DecimalMin("1.0") double detourFactor,
		@DecimalMin("1.0") double walkMetersPerMinute,
		@DecimalMin("1.0") double transitMetersPerMinute,
		@Min(0) int transitWaitMinutes,
		@NotNull LocalTime lunchStart,
		@NotNull LocalTime lunchLatestStart,
		@NotNull LocalTime dinnerStart,
		@NotNull LocalTime dinnerLatestStart,
		@Min(1) int mealMinutes,
		@Min(1) int mealMaxDistanceM,
		@Min(1) int budgetSignalKrw) {

	public LocalTime mealStart(MealType meal) {
		return meal == MealType.LUNCH ? lunchStart : dinnerStart;
	}

	public LocalTime mealLatestStart(MealType meal) {
		return meal == MealType.LUNCH ? lunchLatestStart : dinnerLatestStart;
	}
}
