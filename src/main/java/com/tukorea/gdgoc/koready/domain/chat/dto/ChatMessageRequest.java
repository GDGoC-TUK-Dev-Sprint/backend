package com.tukorea.gdgoc.koready.domain.chat.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * 챗봇 질문. 대화는 서버에 저장하지 않아 앱이 최근 대화를 함께 보낸다.
 *
 * @param tripId 일정 맥락으로 쓸 내 여행. 없으면 일정 질문에는 답하지 못한다
 * @param history 최근 대화 (오래된 것 먼저). 없으면 null
 */
public record ChatMessageRequest(
		Long tripId,
		@NotBlank @Size(max = 500) String message,
		@Size(max = 10) List<@NotNull @Valid Turn> history) {

	public ChatMessageRequest {
		history = history == null ? List.of() : history;
	}

	public record Turn(@NotNull Role role, @NotBlank @Size(max = 2000) String text) {
	}

	public enum Role {
		USER, ASSISTANT
	}
}
