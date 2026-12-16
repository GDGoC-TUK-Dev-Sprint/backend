package com.tukorea.gdgoc.koready.domain.chat.controller;

import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageRequest;
import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse;
import com.tukorea.gdgoc.koready.domain.chat.service.ChatService;
import com.tukorea.gdgoc.koready.global.auth.LoginUserId;
import com.tukorea.gdgoc.koready.global.dto.DisplayCurrency;
import com.tukorea.gdgoc.koready.global.web.Language;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
class ChatController {

	private final ChatService chatService;

	/** 챗봇 질문 보내기 */
	@PostMapping("/api/chat/messages")
	ChatMessageResponse send(@LoginUserId Long userId, @Valid @RequestBody ChatMessageRequest request,
			Language language, DisplayCurrency currency) {
		return chatService.answer(userId, request, language, currency);
	}
}
