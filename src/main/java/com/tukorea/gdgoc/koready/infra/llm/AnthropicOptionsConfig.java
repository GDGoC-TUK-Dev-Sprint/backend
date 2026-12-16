package com.tukorea.gdgoc.koready.infra.llm;

import com.anthropic.models.messages.OutputConfig;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.client.ChatClientBuilderCustomizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Claude의 추론 설정. 프로퍼티로 넣을 수 없는 타입이라 코드로 넣는다 */
@Configuration
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "anthropic")
class AnthropicOptionsConfig {

	@Bean
	ChatClientBuilderCustomizer anthropicOptions(@Value("${spring.ai.anthropic.chat.model}") String model,
			@Value("${spring.ai.anthropic.chat.max-tokens}") int maxTokens) {
		return builder -> builder.defaultOptions(AnthropicChatOptions.builder()
				.model(model)
				.maxTokens(maxTokens)
				.thinkingAdaptive()
				.effort(OutputConfig.Effort.LOW));
	}
}
