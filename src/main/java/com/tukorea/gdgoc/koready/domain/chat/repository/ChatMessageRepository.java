package com.tukorea.gdgoc.koready.domain.chat.repository;

import com.tukorea.gdgoc.koready.domain.chat.entity.ChatMessage;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ChatMessageRepository extends JpaRepository<ChatMessage, Long> {

	/** 그 대화의 최근 질문과 답 5개 (새것 먼저). 남의 대화면 비어 있다 */
	List<ChatMessage> findTop5ByUserIdAndConversationIdOrderByIdDesc(Long userId, UUID conversationId);
}
