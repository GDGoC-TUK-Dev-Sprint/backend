package com.tukorea.gdgoc.koready.infra.llm;

import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Component;

/**
 * LLM 호출. 어느 회사의 모델을 쓸지는 설정({@code spring.ai.model.chat})이 정하고, 실패는 {@code 503 LLM_UNAVAILABLE}로 바꾼다.
 */
@Slf4j
@Component
public class LlmClient {

	private final ChatClient chatClient;

	LlmClient(ChatClient.Builder builder) {
		this.chatClient = builder.build();
	}

	/** 답을 {@code type}의 JSON 모양으로 받는다 (모양은 제공자가 강제한다) */
	public <T> T ask(String system, String user, Class<T> type) {
		ResponseEntity<ChatResponse, T> response;
		try {
			response = chatClient.prompt()
					.system(spec -> spec.text("{system}").param("system", system))
					.user(spec -> spec.text("{user}").param("user", user))
					.call()
					.responseEntity(type, spec -> spec.useProviderStructuredOutput());
		} catch (RuntimeException e) {
			// 원인 예외는 넘기지 않는다: 인증 오류 메시지에 키 일부가 들어 있을 수 있다
			throw unavailable(e.getClass().getSimpleName());
		}
		if (response.entity() == null) {
			throw unavailable("빈 답변");
		}
		Usage usage = response.response().getMetadata().getUsage();
		log.info("LLM {} 입력 {} 출력 {} 토큰", response.response().getMetadata().getModel(), usage.getPromptTokens(),
				usage.getCompletionTokens());
		return response.entity();
	}

	private static ApiException unavailable(String reason) {
		return new ApiException(ErrorCode.LLM_UNAVAILABLE, "LLM 호출에 실패했습니다: " + reason);
	}
}
