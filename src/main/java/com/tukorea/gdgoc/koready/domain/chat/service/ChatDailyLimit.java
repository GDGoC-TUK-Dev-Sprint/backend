package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.chat.config.ChatProperties;
import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 사용자마다 하루에 보낼 수 있는 질문 수. 서버가 한 대라 메모리에 세고, 서버를 다시 띄우면 처음부터 센다.
 */
@Component
@RequiredArgsConstructor
class ChatDailyLimit {

	private final ChatProperties properties;
	private final Clock clock;
	private final Map<Long, Integer> counts = new HashMap<>();
	private LocalDate countedOn;

	/** 질문 하나를 센다. 한도를 넘으면 {@code 429 TOO_MANY_REQUESTS} */
	synchronized void count(Long userId) {
		LocalDate today = LocalDate.now(clock);
		if (!today.equals(countedOn)) {
			counts.clear();
			countedOn = today;
		}
		if (counts.getOrDefault(userId, 0) >= properties.dailyLimit()) {
			throw new ApiException(ErrorCode.TOO_MANY_REQUESTS);
		}
		counts.merge(userId, 1, Integer::sum);
	}

	/** 답을 주지 못한 질문은 세지 않는다 */
	synchronized void cancel(Long userId) {
		counts.computeIfPresent(userId, (id, count) -> count > 1 ? count - 1 : null);
	}
}
