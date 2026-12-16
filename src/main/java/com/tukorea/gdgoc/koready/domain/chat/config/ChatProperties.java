package com.tukorea.gdgoc.koready.domain.chat.config;

import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * 챗봇 설정값 ({@code koready.chat.*}).
 *
 * @param dailyLimit 사용자가 하루(서울 날짜)에 보낼 수 있는 질문 수
 */
@Validated
@ConfigurationProperties("koready.chat")
public record ChatProperties(@Min(1) int dailyLimit) {
}
