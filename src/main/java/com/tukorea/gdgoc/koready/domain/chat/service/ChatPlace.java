package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.place.dto.PlaceSummary;
import com.tukorea.gdgoc.koready.domain.place.service.OpeningHours;

/**
 * LLM이 고를 후보 장소.
 *
 * @param facts LLM에 보일 장소 정보 (소개·운영시간·요금·예약 안내)
 */
record ChatPlace(PlaceSummary summary, OpeningHours hours, int stayMinutes, String facts) {
}
