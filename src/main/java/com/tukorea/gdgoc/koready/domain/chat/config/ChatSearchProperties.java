package com.tukorea.gdgoc.koready.domain.chat.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 챗봇 장소 검색 설정값 ({@code koready.chat.search.*}). 값이 빠지면 서버가 뜨지 않는다.
 *
 * @param semanticLimit 질문과 뜻이 가까운 순서로 고르는 장소 수
 * @param wordLimit 질문의 드문 낱말이 글에 들어 있어 더하는 최대 장소 수
 * @param rareWordMaxPlaces 이 수보다 많은 장소에 나오는 낱말은 흔한 말로 보고 쓰지 않는다
 */
@Validated
@ConfigurationProperties("koready.chat.search")
public record ChatSearchProperties(
		@Min(1) int semanticLimit,
		@Min(0) int wordLimit,
		@Min(1) int rareWordMaxPlaces) {
}
