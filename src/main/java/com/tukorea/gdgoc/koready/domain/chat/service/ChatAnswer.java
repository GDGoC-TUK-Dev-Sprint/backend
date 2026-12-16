package com.tukorea.gdgoc.koready.domain.chat.service;

import java.util.List;

/** LLM이 채우는 답변. 장소는 후보의 ID로만 고른다 */
record ChatAnswer(String reply, List<Pick> places, List<String> suggestedQuestions) {

	record Pick(long placeId, String summary, List<String> tags) {
	}
}
