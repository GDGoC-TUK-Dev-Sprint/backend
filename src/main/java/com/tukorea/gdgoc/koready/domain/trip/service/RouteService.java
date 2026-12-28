package com.tukorea.gdgoc.koready.domain.trip.service;

import com.tukorea.gdgoc.koready.domain.candidate.config.CandidateProperties;
import com.tukorea.gdgoc.koready.domain.place.dto.PlaceSummary;
import com.tukorea.gdgoc.koready.domain.place.entity.Place;
import com.tukorea.gdgoc.koready.domain.place.repository.PlaceOpeningHourRepository;
import com.tukorea.gdgoc.koready.domain.place.repository.PlaceRepository;
import com.tukorea.gdgoc.koready.domain.place.service.OpeningHours;
import com.tukorea.gdgoc.koready.domain.trip.config.RouteProperties;
import com.tukorea.gdgoc.koready.domain.trip.dto.RouteResponse;
import com.tukorea.gdgoc.koready.domain.trip.dto.UnscheduledReason;
import com.tukorea.gdgoc.koready.domain.trip.entity.Trip;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripCategory;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripDay;
import com.tukorea.gdgoc.koready.domain.trip.entity.TripItemOrigin;
import com.tukorea.gdgoc.koready.domain.trip.repository.TripDayRepository;
import com.tukorea.gdgoc.koready.domain.trip.repository.TripRepository;
import com.tukorea.gdgoc.koready.global.dto.DisplayCurrency;
import com.tukorea.gdgoc.koready.global.dto.LatLng;
import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import com.tukorea.gdgoc.koready.global.exception.FieldErrors;
import com.tukorea.gdgoc.koready.global.web.Language;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 동선 만들기. 담은 장소를 검사하고 일자 배정·방문 순서를 계산해({@link RoutePlanner}) 일자·일정 항목·이동 구간을 저장한다.
 * 날마다 점심·저녁 음식점을 넣고({@code MEAL}, 담은 음식점 먼저), 식사 전에 남는 시간은 추천 장소로 채운다 ({@code AUTO_FILL}).
 * 희망 예산이 있으면 남는 시간은 하루 예산(1인 예산 ÷ 일수) 안에서 아직 없는 고른 카테고리, 돈을 쓰는 장소 순으로 먼저 넣는다
 * ({@link PlaceSpending}). 저녁 식사 뒤에도 한 곳을 더 넣는다.
 * 동선이 이미 있으면 지우고 새로 만든다 (일자별 일정에서 바꾼 순서도 초기화된다. 같은 장소 쌍의 ODsay 구간은 다시 부르지 않는다).
 */
@Service
@RequiredArgsConstructor
public class RouteService {

	/** 남는 시간에 채울 후보로 읽는 추천 장소 수 = 하루 권장 최대의 몇 배 (쉬거나 멀어서 못 넣는 곳, 음식점을 뺄 여유) */
	private static final int RECOMMENDED_POOL_FACTOR = 4;
	private static final Set<String> RESTAURANT_CLASS2_CODES = Set.of("FD01", "FD02", "FD03");
	private static final String FOOD_CLASS1_CODE = "FD";

	private final TripService tripService;
	private final TripRepository trips;
	private final TripDayRepository days;
	private final PlaceRepository places;
	private final PlaceOpeningHourRepository openingHours;
	private final RecommendedPlaces recommendedPlaces;
	private final PlaceSpending placeSpending;
	private final RoutePlanner planner;
	private final DayRecalculator recalculator;
	private final CandidateProperties candidateProperties;
	private final RouteProperties properties;

	/**
	 * 동선을 만든다. 조건 다시 저장·확정과 겹치지 않게 사용자 행을 먼저 잠근다 (겹치면 바뀐 기간으로 지운 동선을 옛 기간으로
	 * 다시 만들거나 확정한 여행을 고칠 수 있다). 오류는 여행 없음(404) → 중복(400) → 장소 수(400) → 후보 범위(400) 순서로 본다.
	 * 일자는 여행 일수만큼 만들고(장소가 없는 날 포함), 넣지 못한 담은 장소는 저장하지 않고 이유와 함께 돌려준다
	 * (자동으로 넣는 장소·음식점은 못 넣어도 알리지 않는다).
	 */
	@Transactional
	public RouteResponse create(Long userId, Long tripId, List<Long> placeIds, Language language,
			DisplayCurrency currency) {
		tripService.lockUser(userId);
		Trip trip = tripService.findMyTrip(userId, tripId);
		validate(trip, placeIds);

		Map<Long, Place> placesById = new HashMap<>();
		Map<Long, OpeningHours> hoursByPlace = new HashMap<>();
		LatLng stay = LatLng.from(trip.getStayLocation());
		List<LocalDate> dates = trip.getStartDate().datesUntil(trip.getEndDate().plusDays(1)).toList();
		Set<Long> chosen = new HashSet<>(placeIds);
		int poolSize = trip.getDays() * candidateProperties.recommendedMaxPerDay() * RECOMMENDED_POOL_FACTOR;
		List<Long> recommendedIds = recommendedPlaces.topPlaceIds(trip, placeIds.size() + poolSize).stream()
				.filter(id -> !chosen.contains(id))
				.toList();
		List<Place> selectedPlaces = inOrder(placeIds);
		List<Place> fillPlaces = inOrder(recommendedIds);
		RoutePlanner.Budget budget = null;
		Map<Long, PlaceSpending.Spend> spends = Map.of();
		if (trip.getBudgetPerPersonKrw() != null) {
			PlaceSpending.Estimate spending = placeSpending.estimate(trip,
					Stream.concat(selectedPlaces.stream(), fillPlaces.stream()).toList());
			budget = new RoutePlanner.Budget(trip.getBudgetPerPersonKrw() / trip.getDays(), spending.dailyBaseKrw(),
					trip.getCategories().stream().map(TripCategory::getClass1Code).collect(Collectors.toSet()));
			spends = spending.byPlace();
		}
		List<RoutePlanner.Stop> selected = stops(selectedPlaces, placesById, hoursByPlace, spends);
		List<RoutePlanner.Stop> recommended = stops(fillPlaces, placesById, hoursByPlace, spends).stream()
				.filter(stop -> stop.kind() != RoutePlanner.Kind.RESTAURANT)
				.toList();
		RoutePlanner.Plan plan = planner.plan(stay, dates, selected, recommended, budget,
				points -> stops(places.findRestaurantsNear(multiPoint(points), properties.mealMaxDistanceM()), placesById,
						hoursByPlace, Map.of()));

		// 다시 만들면 지울 동선의 ODsay 구간 중 같은 장소 쌍은 다시 부르지 않는다 (숙소를 바꾸면 동선이 지워져 숙소는 같다)
		Map<DayRecalculator.Segment, LegRoute> routed = DayRecalculator.routedLegs(trips.findRoutedLegs(trip.getId()));
		trips.deleteDays(trip.getId());
		List<TripDay> newDays = new ArrayList<>();
		for (int i = 0; i < dates.size(); i++) {
			TripDay day = TripDay.create(trip, i + 1, dates.get(i));
			for (RoutePlanner.Visit visit : plan.days().get(i)) {
				TripItemOrigin origin = chosen.contains(visit.stop().placeId()) ? TripItemOrigin.SELECTED
						: visit.meal() != null ? TripItemOrigin.MEAL : TripItemOrigin.AUTO_FILL;
				day.addItem(placesById.get(visit.stop().placeId()), origin, visit.meal());
			}
			newDays.add(day);
		}
		// 모든 일자의 구간을 한 번에 받는다 (ODsay를 동시에 부르고 전체 시간 제한이 요청에 한 번 걸린다)
		recalculator.routeMissing(newDays, stay, routed);
		List<RouteResponse.Day> dayResponses = new ArrayList<>();
		for (TripDay day : newDays) {
			// 일정 항목 시각이 NOT NULL이라 시각을 채운 뒤 저장한다 (일자와 함께 항목·구간이 들어간다)
			recalculator.build(day, stay, hoursByPlace, routed);
			days.save(day);
			dayResponses.add(new RouteResponse.Day(day.getDayNumber(), day.getTripDate(), day.getItems().size()));
		}
		trip.changeTitle(titleKo(trip.getDays()), titleEn(trip.getDays()));

		List<RouteResponse.Unscheduled> unscheduled = new ArrayList<>();
		for (Map.Entry<Long, UnscheduledReason> entry : plan.unscheduled().entrySet()) {
			Place place = placesById.get(entry.getKey());
			unscheduled.add(new RouteResponse.Unscheduled(PlaceSummary.of(place, language), entry.getValue()));
		}
		return new RouteResponse(tripService.toResponse(trip, language, currency), dayResponses, unscheduled);
	}

	/**
	 * 같은 장소가 두 번이면 {@code 400 INVALID_REQUEST}, 일수 × 하루 최대 수를 넘으면 {@code 400 TOO_MANY_PLACES},
	 * 후보 범위(장소 후보와 같다) 밖이거나 없는 장소면 {@code 400 PLACE_NOT_SELECTABLE}과 그 장소 ID들({@code placeIds}, 요청 순서)이다.
	 * 조건을 다시 저장해 기간이 바뀌면 담아 둔 축제·행사가 기간 밖이 될 수 있어, 앱이 어느 장소를 뺄지 알게 한다.
	 */
	private void validate(Trip trip, List<Long> placeIds) {
		if (new HashSet<>(placeIds).size() != placeIds.size()) {
			new FieldErrors().add("placeIds", "같은 장소가 두 번 있습니다").throwIfAny();
		}
		if (placeIds.size() > trip.getDays() * candidateProperties.maxPerDay()) {
			throw new ApiException(ErrorCode.TOO_MANY_PLACES);
		}
		Set<Long> candidates = new HashSet<>(places.findCandidateIds(placeIds, trip.getStartDate(), trip.getEndDate()));
		List<Long> notSelectable = placeIds.stream().filter(id -> !candidates.contains(id)).toList();
		if (!notSelectable.isEmpty()) {
			throw new ApiException(ErrorCode.PLACE_NOT_SELECTABLE, Map.of("placeIds", notSelectable));
		}
	}

	/** 장소를 받은 ID 순서대로 읽는다 */
	private List<Place> inOrder(List<Long> ids) {
		Map<Long, Place> found = places.findAllById(ids).stream()
				.collect(Collectors.toMap(Place::getId, Function.identity()));
		return ids.stream().map(found::get).toList();
	}

	/** 장소를 동선 계산에 넣을 모양으로 바꾼다. 장소와 운영시간은 일정을 저장할 때 쓰게 모아 둔다 */
	private List<RoutePlanner.Stop> stops(Collection<Place> found, Map<Long, Place> placesById,
			Map<Long, OpeningHours> hoursByPlace, Map<Long, PlaceSpending.Spend> spends) {
		found.forEach(place -> placesById.put(place.getId(), place));
		hoursByPlace.putAll(OpeningHours.byPlace(found, openingHours));
		return found.stream()
				.map(place -> new RoutePlanner.Stop(place.getId(), LatLng.from(place.getLocation()), place.getStayMinutes(),
						hoursByPlace.get(place.getId()), kind(place), place.getSignalCount(),
						spends.getOrDefault(place.getId(), PlaceSpending.Spend.NONE), place.getClass1Code()))
				.toList();
	}

	private static RoutePlanner.Kind kind(Place place) {
		if (RESTAURANT_CLASS2_CODES.contains(place.getClass2Code())) {
			return RoutePlanner.Kind.RESTAURANT;
		}
		return FOOD_CLASS1_CODE.equals(place.getClass1Code()) ? RoutePlanner.Kind.CAFE : RoutePlanner.Kind.SIGHT;
	}

	private static String multiPoint(List<LatLng> points) {
		return points.stream()
				.map(point -> "(" + point.lng() + " " + point.lat() + ")")
				.collect(Collectors.joining(",", "MULTIPOINT(", ")"));
	}

	/** 여행 제목 템플릿 (LLM이 정해지기 전): "서울 2박 3일 여행", 당일이면 "서울 당일 여행" */
	static String titleKo(int days) {
		return days == 1 ? "서울 당일 여행" : "서울 %d박 %d일 여행".formatted(days - 1, days);
	}

	/** 영문 여행 제목 템플릿: "Seoul 3-Day Trip", 당일이면 "Seoul Day Trip" */
	static String titleEn(int days) {
		return days == 1 ? "Seoul Day Trip" : "Seoul %d-Day Trip".formatted(days);
	}
}
