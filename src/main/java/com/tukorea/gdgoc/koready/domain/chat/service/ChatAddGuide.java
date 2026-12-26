package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.RecommendedPlace;
import com.tukorea.gdgoc.koready.global.web.Language;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 장소를 일정에 넣어 달라는 말에 하는 답. 챗봇은 일정을 바꾸지 않고, 장소는 앱의 장소 선택 화면에서 담는다.
 * 넣었다고 답하거나 없는 방법을 알려 주지 않게 LLM 대신 서버가 쓴다.
 */
final class ChatAddGuide {

	private ChatAddGuide() {
	}

	/** @param trip 여행 없이 물었으면 null */
	static String reply(ChatTrip trip, List<RecommendedPlace> places, Language language) {
		if (trip == null) {
			return language.pick("장소를 담으려면 여행을 먼저 만들어 주세요.", "Please create a trip first to add places.");
		}
		List<String> replies = places.stream()
				.filter(place -> place.inTrip() != null)
				.map(place -> language.pick("%s: 이미 %d일차 일정에 있어요.", "%s: already in your Day %d itinerary.")
						.formatted(place.place().name(), place.inTrip().dayNumber()))
				.collect(Collectors.toCollection(ArrayList::new));
		if (replies.size() < places.size()) {
			// 만든 일정이 있으면 장소 선택 화면으로 보내지 않는다. 동선을 다시 만들면 고친 순서까지 덮어쓴다
			replies.add(trip.days().isEmpty()
					? language.pick("장소 선택 화면에서 '담기'를 누르고 동선을 만들면 일정에 들어가요.",
							"Tap 'Add' on the place selection screen, then create your route to put it in your itinerary.")
					: language.pick("이미 만든 일정에는 챗봇이 장소를 넣을 수 없어요.",
							"The chatbot can't add places to an itinerary that's already made."));
		}
		return String.join(" ", replies);
	}
}
