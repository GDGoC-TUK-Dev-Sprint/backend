package com.tukorea.gdgoc.koready.domain.chat.service;

import java.util.List;

/**
 * LLM이 채우는 답변. 장소는 후보의 ID로만 고른다.
 *
 * @param addToTrip 장소를 일정에 넣어 달라는 말인지. true면 답을 서버가 쓴다 ({@link ChatAddGuide})
 */
record ChatAnswer(String reply, boolean addToTrip, List<Pick> places, List<String> suggestedQuestions) {

	record Pick(long placeId, String summary, List<String> tags) {
	}
}
