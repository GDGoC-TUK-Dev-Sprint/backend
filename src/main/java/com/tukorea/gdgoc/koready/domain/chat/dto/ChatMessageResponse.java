package com.tukorea.gdgoc.koready.domain.chat.dto;

import com.tukorea.gdgoc.koready.domain.place.dto.PlaceSummary;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 챗봇 답변.
 *
 * @param conversationId 이 대화의 ID. 다음 질문에 실어 보내면 대화가 이어진다
 * @param places 추천 장소 카드. 추천할 곳이 없으면 비어 있다
 * @param suggestedQuestions 이어서 물어볼 만한 질문
 */
public record ChatMessageResponse(UUID conversationId, String reply, List<RecommendedPlace> places,
		List<String> suggestedQuestions, OffsetDateTime answeredAt) {

	/**
	 * @param summary 한 줄 설명
	 * @param tags 분위기 표현
	 * @param reference 거리를 잰 기준 위치. 여행이 없으면 null
	 * @param inTrip 이미 내 일정에 있으면 그 일자, 없으면 null
	 * @param addTo 일정에 바로 추가할 일자. 이미 일정에 있거나, 동선을 만들기 전이거나, 그 장소가 열고 자리가 남은
	 *        일자가 없으면 null
	 */
	public record RecommendedPlace(PlaceSummary place, String summary, List<String> tags, Reference reference,
			InTrip inTrip, AddTo addTo) {
	}

	/** @param walkMinutes 걷기에 멀면 null (거리만 보인다) */
	public record Reference(ReferenceType type, String label, int distanceM, Integer walkMinutes) {
	}

	public enum ReferenceType {
		/** 다음 일정 항목 */
		NEXT_ITEM,
		/** 숙소 (남은 일정 항목이 없을 때) */
		STAY
	}

	public record InTrip(int dayNumber) {
	}

	public record AddTo(int dayNumber) {
	}
}
