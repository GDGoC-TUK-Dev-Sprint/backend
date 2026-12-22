package com.tukorea.gdgoc.koready.domain.exchange.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 환율 수집 설정 ({@code koready.exchange.*}).
 *
 * @param collectCron 빠진 날을 채우는 시각 (서울, Spring cron 6자리). 고시는 영업일 오전 11시쯤이다. 실패해도 다음 실행이 다시 받는다
 * @param backfillDays 오늘부터 거슬러 올라가 비어 있는 날을 채우는 일수 (오늘 포함). 0이면 서버를 켤 때 채우지 않고, 스케줄은 오늘만 받는다
 * @param staleDays 최근 고시일이 이 일수보다 오래되면 경고 로그를 남긴다 (연휴가 길어도 울리지 않게 넉넉히)
 */
@Validated
@ConfigurationProperties("koready.exchange")
public record ExchangeProperties(@NotBlank String collectCron, @Min(0) @Max(31) int backfillDays,
		@Min(1) @Max(31) int staleDays) {
}
