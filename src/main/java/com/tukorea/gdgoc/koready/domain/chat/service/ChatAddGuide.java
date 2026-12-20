package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.chat.dto.ChatMessageResponse.RecommendedPlace;
import com.tukorea.gdgoc.koready.global.web.Language;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 장소를 일정에 넣어 달라는 말에 하는 답. 카드에 추가 버튼이 있는지와 말이 어긋나지 않게 LLM 대신 서버가 쓴다
 * (LLM은 넣을 수 있는 장소를 없다고 하거나 그 반대로 답할 때가 있다).
 */
final class ChatAddGuide {

	private ChatAddGuide() {
	}

	/** @param trip 여행 없이 물었으면 null */
	static String reply(ChatTrip trip, List<RecommendedPlace> places, Language language) {
		if (trip == null) {
			return language.pick("장소를 일정에 넣으려면 여행을 먼저 만들어 주세요.",
					"Please create a trip first to add places to your itinerary.");
		}
		if (trip.days().isEmpty()) {
			return language.pick("장소를 일정에 넣으려면 동선을 먼저 만들어 주세요.",
					"Please create your route first to add places to your itinerary.");
		}
		return places.stream().map(place -> reply(place, language)).collect(Collectors.joining(" "));
	}

	private static String reply(RecommendedPlace place, Language language) {
		String name = place.place().name();
		if (place.inTrip() != null) {
			int day = place.inTrip().dayNumber();
			return language.pick("%s: 이미 %d일차 일정에 있어요.", "%s: already in your Day %d itinerary.").formatted(name, day);
		}
		if (place.addTo() != null) {
			int day = place.addTo().dayNumber();
			return language.pick("%s: 카드의 '%d일차 일정에 바로 추가' 버튼을 눌러 주세요.",
					"%s: tap the button on the card to add it to Day %d.").formatted(name, day);
		}
		return language.pick("%s: 남은 일정에 넣을 수 있는 날이 없어요.",
				"%s: there is no remaining day it can be added to.").formatted(name);
	}
}
