package com.tukorea.gdgoc.koready.domain.trip.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 일정에 장소 추가 요청. 그 일자의 어디에 넣을지는 서버가 정한다.
 */
public record AddItemRequest(@NotNull Long placeId) {
}
