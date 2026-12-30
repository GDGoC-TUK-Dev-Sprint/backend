package com.tukorea.gdgoc.koready.domain.expense.service;

import com.tukorea.gdgoc.koready.domain.place.entity.Place;
import com.tukorea.gdgoc.koready.domain.trip.entity.Trip;
import com.tukorea.gdgoc.koready.domain.trip.service.PlaceSpending;
import java.util.Collection;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** 동선 만들기에 장소별 예상 지출을 준다. 규칙은 예상 경비와 같다 ({@link CostCalculator}) */
@Service
@RequiredArgsConstructor
class PlaceSpendingService implements PlaceSpending {

	private final CostCalculator calculator;

	@Override
	public Estimate estimate(Trip trip, Collection<Place> places) {
		return calculator.placeSpending(trip.getNationalityCode(), places);
	}
}
