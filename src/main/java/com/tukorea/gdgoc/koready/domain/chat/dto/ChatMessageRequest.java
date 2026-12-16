package com.tukorea.gdgoc.koready.domain.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * 챗봇 질문.
 *
 * @param conversationId 이어 갈 대화. 앞 응답에서 받은 값이고, 새 대화면 null
 * @param tripId 일정 맥락으로 쓸 내 여행. 없으면 일정 질문에는 답하지 못한다
 */
public record ChatMessageRequest(UUID conversationId, Long tripId,
		@NotBlank @Size(max = 500) @Pattern(regexp = "[^\\x00]*", message = "쓸 수 없는 문자가 있습니다") String message) {
}
