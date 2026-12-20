package com.tukorea.gdgoc.koready.domain.trip;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.InstanceOfAssertFactories.LIST;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jayway.jsonpath.JsonPath;
import com.tukorea.gdgoc.koready.domain.place.repository.PlaceSql;
import com.tukorea.gdgoc.koready.infra.odsay.OdsayClient;
import com.tukorea.gdgoc.koready.infra.odsay.OdsayRoute;
import com.tukorea.gdgoc.koready.support.IntegrationTest;
import com.tukorea.gdgoc.koready.support.OdsayStubs;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 일자별 일정 조회·순서 변경·장소 추가·장소 삭제. 장소는 테스트가 직접 넣고(숙소 근처 가까운 곳 둘, 먼 곳 하나), 모두 롤백된다.
 * 1일차(2026-11-10)에 A(가까움, 60분) → B(멂, 30분) → C(가까움, 30분, 09:00~10:00에만 엶) 순서로 담겨 있다.
 * ODsay는 가짜이고 기본은 키가 없는 것과 같아, 구간은 좌표 추정값이다.
 */
@IntegrationTest
class TripDayTest {

	private static final String TRIP = """
			{"nationality": "JP", "startDate": "2026-11-10", "endDate": "2026-11-12", "partySize": 2,
			 "stay": {"type": "AREA", "areaCode": "MYEONGDONG"}}
			""";

	@Autowired
	MockMvcTester mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	EntityManager entityManager;

	@Autowired
	OdsayClient odsay;

	long userId;
	long tripId;
	long dayId;
	long placeA;
	long placeB;
	long placeC;
	long itemA;
	long itemB;
	long itemC;

	@BeforeEach
	void seed() {
		OdsayStubs.searchPathsCallSearchPath(odsay);
		userId = insertUser();
		assertThat(mvc.post().uri("/api/trips").header("X-Dev-User-Id", userId)
				.contentType(MediaType.APPLICATION_JSON).content(TRIP).exchange()).hasStatus(HttpStatus.CREATED);
		tripId = jdbc.queryForObject("SELECT id FROM trips WHERE user_id = ?", Long.class, userId);

		Map<String, Object> stay = jdbc.queryForMap(
				"SELECT ST_Y(stay_location::geometry) AS lat, ST_X(stay_location::geometry) AS lng FROM trips WHERE id = ?",
				tripId);
		double lat = ((Number) stay.get("lat")).doubleValue();
		double lng = ((Number) stay.get("lng")).doubleValue();
		// 위도 0.002 ≈ 220m(도보), 0.03 ≈ 3.3km(대중교통)
		placeA = insertPlace("TDA", "시험 장소 A", lat + 0.002, lng, "UNKNOWN", 60);
		placeB = insertPlace("TDB", "시험 장소 B", lat + 0.03, lng, "UNKNOWN", 30);
		placeC = insertPlace("TDC", "시험 장소 C", lat + 0.003, lng, "STRUCTURED", 30);
		for (int dayOfWeek = 1; dayOfWeek <= 7; dayOfWeek++) {
			jdbc.update("INSERT INTO place_opening_hours (place_id, day_of_week, open_time, close_time) "
					+ "VALUES (?, ?, '09:00', '10:00')", placeC, dayOfWeek);
		}

		dayId = insertDay(tripId, 1, "2026-11-10");
		itemA = insertItem(dayId, 1, placeA, 60);
		itemB = insertItem(dayId, 2, placeB, 30);
		itemC = insertItem(dayId, 3, placeC, 30);
		// 시각과 구간은 순서 변경이 계산한다: 처음 순서를 그대로 보내 채운다
		assertThat(reorder(tripId, 1, itemA, itemB, itemC)).hasStatusOk();
		flush();
	}

	@Nested
	class GetDay {

		@Test
		void showsItemsLegsAndSummary() {
			MvcTestResult result = get(tripId, 1);

			assertThat(result).hasStatusOk();
			assertThat(read(result, "$.dayNumber")).isEqualTo(1);
			assertThat(read(result, "$.date")).isEqualTo("2026-11-10");
			assertThat(read(result, "$.departTime")).isEqualTo("09:00");
			assertThat(ids(result, "$.items[*].itemId")).containsExactly(itemA, itemB, itemC);
			assertThat(read(result, "$.items[0].place.name")).isEqualTo("시험 장소 A");
			assertThat(read(result, "$.items[0].stayMinutes")).isEqualTo(60);
			assertThat(read(result, "$.summary.itemCount")).isEqualTo(3);
			assertThat(read(result, "$.summary.totalStayMinutes")).isEqualTo(120);
			assertThat(read(result, "$.legs.length()")).isEqualTo(4);
			assertThat(read(result, "$.legs[0].fromItemId")).isNull();
			assertThat(read(result, "$.legs[3].toItemId")).isNull();
			assertThat(read(result, "$.stay.name")).isEqualTo("명동");
		}

		@Test
		void timesAreChainedFromDepartTime() {
			MvcTestResult result = get(tripId, 1);

			// 숙소 출발 09:00 → (이동) → A 도착, 체류 60분 → 출발
			int travelToA = (Integer) read(result, "$.legs[0].durationMinutes");
			assertThat(read(result, "$.items[0].arriveTime")).isEqualTo(time(9 * 60 + travelToA));
			assertThat(read(result, "$.items[0].departTime")).isEqualTo(time(9 * 60 + travelToA + 60));
		}

		@Test
		void walkingIsFreeAndUnknownTransitFareMakesTotalNull() {
			MvcTestResult result = get(tripId, 1);

			assertThat(read(result, "$.legs[0].mode")).isEqualTo("WALK");
			assertThat(read(result, "$.legs[0].fare.amount")).isEqualTo(0);
			assertThat(read(result, "$.legs[1].mode")).isEqualTo("TRANSIT");
			assertThat(read(result, "$.legs[1].fare")).isNull();
			assertThat(read(result, "$.legs[1].estimated")).isEqualTo(true);
			assertThat(read(result, "$.summary.farePerPerson")).isNull();
		}

		@Test
		void totalFareIsSumWhenEveryFareIsKnown() {
			jdbc.update("UPDATE legs SET fare_krw = 1500 WHERE trip_day_id = ? AND fare_krw IS NULL", dayId);

			MvcTestResult result = get(tripId, 1);

			Integer expected = jdbc.queryForObject("SELECT sum(fare_krw) FROM legs WHERE trip_day_id = ?", Integer.class,
					dayId);
			assertThat(read(result, "$.summary.farePerPerson.amount")).isEqualTo(expected);
			assertThat(read(result, "$.summary.farePerPerson.currency")).isEqualTo("KRW");
		}

		@Test
		void faresAreConvertedToDisplayCurrency() {
			jdbc.update("UPDATE legs SET fare_krw = 1500 WHERE trip_day_id = ? AND fare_krw IS NULL", dayId);
			useUsdRate();

			MvcTestResult result = mvc.get().uri("/api/trips/{tripId}/days/{dayNumber}", tripId, 1)
					.header("X-Dev-User-Id", userId).header("X-Currency", "USD").exchange();

			// 대중교통 두 구간 1,500원씩: 구간 1.07달러, 합계 3,000원 = 2.14달러
			assertThat(result).hasStatusOk();
			assertThat(read(result, "$.legs[1].fare.amount")).isEqualTo(1.07);
			assertThat(read(result, "$.legs[1].fare.currency")).isEqualTo("USD");
			assertThat(read(result, "$.summary.farePerPerson.amount")).isEqualTo(2.14);
			assertThat(read(result, "$.summary.farePerPerson.currency")).isEqualTo("USD");
		}

		@Test
		void foreignCurrencyWithoutRateIsUnavailable() {
			jdbc.update("DELETE FROM exchange_rates");

			assertError(mvc.get().uri("/api/trips/{tripId}/days/{dayNumber}", tripId, 1)
					.header("X-Dev-User-Id", userId).header("X-Currency", "USD").exchange(),
					HttpStatus.SERVICE_UNAVAILABLE, "EXCHANGE_RATE_UNAVAILABLE");
		}

		@Test
		void warnsOnlyForItemsOutsideOpeningHours() {
			MvcTestResult result = get(tripId, 1);

			// C는 09:00~10:00에만 열지만 세 번째로 가서 늦게 도착한다. A·B는 운영시간 정보가 없어 제약이 없다
			assertThat(read(result, "$.items[2].warnings[0]")).isEqualTo("OUTSIDE_OPENING_HOURS");
			assertThat(read(result, "$.items[0].warnings.length()")).isEqualTo(0);
			assertThat(read(result, "$.items[1].warnings.length()")).isEqualTo(0);
		}

		@Test
		void confirmedTripCanBeViewed() {
			confirm();

			assertThat(get(tripId, 1)).hasStatusOk();
		}

		@Test
		void tripWithoutRouteIsConflict() {
			long otherUser = insertUser();
			createTrip(otherUser);
			long routelessTripId = tripOf(otherUser);

			assertError(mvc.get().uri("/api/trips/{tripId}/days/{day}", routelessTripId, 1)
					.header("X-Dev-User-Id", otherUser).exchange(), HttpStatus.CONFLICT, "ROUTE_NOT_CREATED");
		}

		@Test
		void missingDayIsNotFound() {
			assertError(get(tripId, 9), HttpStatus.NOT_FOUND, "DAY_NOT_FOUND");
			assertError(get(tripId, 0), HttpStatus.NOT_FOUND, "DAY_NOT_FOUND");
			assertError(get(tripId, 100000), HttpStatus.NOT_FOUND, "DAY_NOT_FOUND");
		}

		@Test
		void othersTripIsNotFoundAndLoginIsRequired() {
			long other = insertUser();

			assertError(mvc.get().uri("/api/trips/{tripId}/days/1", tripId).header("X-Dev-User-Id", other).exchange(),
					HttpStatus.NOT_FOUND, "TRIP_NOT_FOUND");
			assertThat(mvc.get().uri("/api/trips/{tripId}/days/1", tripId)).hasStatus(HttpStatus.UNAUTHORIZED);
		}
	}

	@Nested
	class Reorder {

		@Test
		void changesOrderKeepsItemIdsAndRecalculates() {
			MvcTestResult before = get(tripId, 1);

			MvcTestResult result = reorder(tripId, 1, itemC, itemA, itemB);

			assertThat(result).hasStatusOk();
			assertThat(ids(result, "$.items[*].itemId")).containsExactly(itemC, itemA, itemB);
			assertThat(read(result, "$.items[0].seq")).isEqualTo(1);
			assertThat(read(result, "$.items[2].seq")).isEqualTo(3);
			assertThat(read(result, "$.legs.length()")).isEqualTo(4);
			assertThat(read(result, "$.legs[0].toItemId")).isEqualTo((int) itemC);
			assertThat(read(result, "$.items[0].arriveTime")).isNotEqualTo(read(before, "$.items[0].arriveTime"));
			// 같은 항목들이니 체류시간 합은 그대로, 구간은 새 순서로 다시 만든다
			assertThat(read(result, "$.summary.totalStayMinutes")).isEqualTo(120);
			assertThat(jdbc.queryForObject("SELECT count(*) FROM trip_items WHERE trip_day_id = ?", Integer.class, dayId))
					.isEqualTo(3);
		}

		@Test
		void warningFollowsNewOrder() {
			MvcTestResult result = reorder(tripId, 1, itemC, itemA, itemB);

			// C를 맨 앞으로 옮기면 09시대에 도착해 운영시간 안이다
			assertThat(read(result, "$.items[0].warnings.length()")).isEqualTo(0);
		}

		@Test
		void restoringOriginalOrderGivesOriginalValues() {
			String original = body(get(tripId, 1));
			assertThat(reorder(tripId, 1, itemC, itemB, itemA)).hasStatusOk();
			flush();

			MvcTestResult restored = reorder(tripId, 1, itemA, itemB, itemC);

			assertThat(body(restored)).isEqualTo(original);
		}

		/** 양 끝 장소가 그대로인 구간은 ODsay를 다시 부르지 않고 저장해 둔 값을 쓴다 */
		@Test
		void unchangedLegKeepsOdsayValueWithoutCalling() {
			useOdsay();
			when(odsay.searchPath(any(), any())).thenReturn(new OdsayRoute(40, 5000, 1650));
			clearInvocations(odsay);

			// C → A → B: 숙소→C·C→A는 도보, A→B는 그대로, B→숙소만 새 대중교통 구간이다
			MvcTestResult result = reorder(tripId, 1, itemC, itemA, itemB);

			verify(odsay, times(1)).searchPath(any(), any());
			assertThat(read(result, "$.legs[*].estimated")).isEqualTo(List.of(true, true, false, false));
			assertThat(read(result, "$.legs[*].durationMinutes")).asInstanceOf(LIST).endsWith(25, 40);
			assertThat(read(result, "$.summary.farePerPerson.amount")).isEqualTo(1550 + 1650);
		}

		@Test
		void mismatchedItemsAreRejected() {
			long otherDay = insertDay(tripId, 2, "2026-11-11");
			long otherDayItem = insertItem(otherDay, 1, placeA, 60);

			assertError(reorder(tripId, 1, itemA, itemB), HttpStatus.BAD_REQUEST, "ORDER_MISMATCH");
			assertError(reorder(tripId, 1, itemA, itemA, itemB, itemC), HttpStatus.BAD_REQUEST, "ORDER_MISMATCH");
			assertError(reorder(tripId, 1, itemA, itemB, otherDayItem), HttpStatus.BAD_REQUEST, "ORDER_MISMATCH");
		}

		@Test
		void missingItemIdsIsBadRequest() {
			assertError(mvc.put().uri("/api/trips/{tripId}/days/1/order", tripId).header("X-Dev-User-Id", userId)
					.contentType(MediaType.APPLICATION_JSON).content("{}").exchange(),
					HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
		}

		@Test
		void withoutContentTypeIsUnsupported() {
			assertThat(mvc.put().uri("/api/trips/{tripId}/days/1/order", tripId).header("X-Dev-User-Id", userId)
					.content("{\"itemIds\": []}").exchange()).hasStatus(HttpStatus.UNSUPPORTED_MEDIA_TYPE);
		}

		@Test
		void confirmedTripCanBeEdited() {
			confirm();

			assertThat(reorder(tripId, 1, itemC, itemA, itemB)).hasStatusOk();
		}

		@Test
		void missingDayIsNotFound() {
			assertError(reorder(tripId, 9, itemA), HttpStatus.NOT_FOUND, "DAY_NOT_FOUND");
		}
	}

	/** 오늘은 여행 전인 2026-11-01 10:00이다. A는 북쪽 220m, C는 330m, B는 3.3km에 있다 */
	@Nested
	class AddItem {

		@Test
		void insertsWhereDetourIsLeastAndRecalculatesDay() {
			// 숙소 → A → B → C → 숙소에서 A와 B 사이이자 B와 C 사이에 있는 장소. 같으면 앞에 넣는다
			long between = placeNorth(0.02);

			MvcTestResult result = add(tripId, 1, between);

			assertThat(result).hasStatusOk();
			assertThat(ids(result, "$.items[*].place.placeId")).containsExactly(placeA, between, placeB, placeC);
			assertThat(read(result, "$.items[*].seq")).isEqualTo(List.of(1, 2, 3, 4));
			assertThat(read(result, "$.items[1].origin")).isEqualTo("SELECTED");
			assertThat(read(result, "$.items[1].mealType")).isNull();
			assertThat(read(result, "$.legs.length()")).isEqualTo(5);
			int travel = (Integer) read(result, "$.legs[1].durationMinutes");
			int leftA = minutes(read(result, "$.items[0].departTime"));
			assertThat(read(result, "$.items[1].arriveTime")).isEqualTo(time(leftA + travel));
			flush();
			assertThat(body(get(tripId, 1))).isEqualTo(body(result));
		}

		@Test
		void addsToDayWithoutItems() {
			insertDay(tripId, 2, "2026-11-11");
			long place = placeNorth(0.02);

			MvcTestResult result = add(tripId, 2, place);

			assertThat(result).hasStatusOk();
			assertThat(ids(result, "$.items[*].place.placeId")).containsExactly(place);
			assertThat(read(result, "$.departTime")).isEqualTo("09:00");
			assertThat(read(result, "$.legs.length()")).isEqualTo(2);
		}

		/** 여행 중이면 이미 들른 곳보다 앞에 넣지 않는다. 지금은 10:00이고 A에는 도착했다 */
		@Test
		void doesNotInsertBeforeVisitedItems() {
			moveDayToToday();
			long nearStay = placeNorth(0.001);

			MvcTestResult result = add(tripId, 1, nearStay);

			assertThat(result).hasStatusOk();
			assertThat(ids(result, "$.items[*].place.placeId")).containsExactly(placeA, placeB, placeC, nearStay);
		}

		/** 오늘 들를 곳을 09:30에 모두 도착했다. 지금은 10:00이라 다음 장소는 10:00 전에 도착할 수 없다 */
		@Test
		void addedPlaceIsNotScheduledInThePast() {
			moveDayToToday();
			jdbc.update("DELETE FROM legs WHERE trip_day_id = ?", dayId);
			jdbc.update("DELETE FROM trip_items WHERE id IN (?, ?)", itemB, itemC);
			jdbc.update("UPDATE trip_items SET stay_minutes = 10 WHERE id = ?", itemA);
			flush();

			MvcTestResult added = add(tripId, 1, placeNorth(0.001));

			assertThat(added).hasStatusOk();
			assertThat(minutes(read(added, "$.items[0].departTime"))).isLessThan(9 * 60 + 30);
			int travel = (Integer) read(added, "$.legs[1].durationMinutes");
			assertThat(read(added, "$.items[1].arriveTime")).isEqualTo(time(10 * 60 + travel));
			flush();

			// 이어서 다른 장소를 지워도 아직 들르지 않은 곳이 지난 시각으로 돌아가지 않는다
			MvcTestResult deleted = delete(tripId, itemA);

			assertThat(minutes(read(deleted, "$.items[0].arriveTime"))).isGreaterThan(10 * 60);
			assertThat(read(deleted, "$.departTime")).isEqualTo("10:00");
		}

		@Test
		void passedDayIsRejected() {
			jdbc.update("UPDATE trips SET start_date = '2026-10-31', end_date = '2026-11-02' WHERE id = ?", tripId);
			jdbc.update("UPDATE trip_days SET trip_date = '2026-10-31' WHERE id = ?", dayId);
			insertDay(tripId, 2, "2026-11-01");
			flush();
			long place = placeNorth(0.02);

			assertError(add(tripId, 1, place), HttpStatus.CONFLICT, "DAY_PASSED");
			assertThat(add(tripId, 2, place)).hasStatusOk();
		}

		/** 하루 최대는 6곳이고 식사 자리는 세지 않는다 */
		@Test
		void fullDayIsRejected() {
			jdbc.update("UPDATE trip_items SET origin = 'MEAL', meal_type = 'LUNCH' WHERE id = ?", itemB);
			flush();
			for (int i = 1; i <= 4; i++) {
				assertThat(add(tripId, 1, placeNorth(0.01 + i * 0.001))).hasStatusOk();
				flush();
			}

			assertError(add(tripId, 1, placeNorth(0.02)), HttpStatus.CONFLICT, "DAY_FULL");
		}

		@Test
		void unchangedLegsKeepOdsayValues() {
			useOdsay();
			clearInvocations(odsay);

			// 숙소와 A 사이(도보)에 넣으면 대중교통 구간 A→B·B→C는 그대로다
			MvcTestResult result = add(tripId, 1, placeNorth(0.001));

			assertThat(result).hasStatusOk();
			verify(odsay, times(0)).searchPath(any(), any());
			assertThat(read(result, "$.legs[*].estimated")).isEqualTo(List.of(true, true, false, false, true));
		}

		@Test
		void addingTwiceKeepsOneItem() {
			long place = placeNorth(0.02);
			add(tripId, 1, place);
			flush();

			MvcTestResult result = add(tripId, 1, place);

			assertThat(result).hasStatusOk();
			assertThat(read(result, "$.items.length()")).isEqualTo(4);
		}

		@Test
		void placeOfAnotherDayIsRejected() {
			insertDay(tripId, 2, "2026-11-11");

			assertError(add(tripId, 2, placeA), HttpStatus.CONFLICT, "PLACE_ALREADY_IN_TRIP");
		}

		/** 여행 기간에는 열어도 넣을 날에 열지 않는 행사는 넣지 않는다 */
		@Test
		void eventNotHeldOnTheDayIsRejected() {
			long event = placeNorth(0.02);
			jdbc.update("UPDATE places SET event_start_date = '2026-11-11', event_end_date = '2026-11-12' WHERE id = ?",
					event);
			insertDay(tripId, 2, "2026-11-11");

			assertError(add(tripId, 1, event), HttpStatus.BAD_REQUEST, "PLACE_NOT_SELECTABLE");
			assertThat(add(tripId, 2, event)).hasStatusOk();
		}

		@Test
		void missingOrInactivePlaceIsRejected() {
			long gone = placeNorth(0.02);
			jdbc.update("UPDATE places SET active = false WHERE id = ?", gone);

			assertError(add(tripId, 1, gone), HttpStatus.BAD_REQUEST, "PLACE_NOT_SELECTABLE");
			assertError(add(tripId, 1, -1), HttpStatus.BAD_REQUEST, "PLACE_NOT_SELECTABLE");
		}

		@Test
		void missingPlaceIdIsBadRequest() {
			assertError(mvc.post().uri("/api/trips/{tripId}/days/1/items", tripId).header("X-Dev-User-Id", userId)
					.contentType(MediaType.APPLICATION_JSON).content("{}").exchange(),
					HttpStatus.BAD_REQUEST, "INVALID_REQUEST");
		}

		@Test
		void confirmedTripCanBeEditedUntilItEnds() {
			confirm();
			assertThat(add(tripId, 1, placeNorth(0.02))).hasStatusOk();
			flush();

			jdbc.update("UPDATE trips SET start_date = '2026-10-30', end_date = '2026-10-31' WHERE id = ?", tripId);
			flush();

			assertError(add(tripId, 1, placeNorth(0.01)), HttpStatus.CONFLICT, "TRIP_COMPLETED");
		}

		@Test
		void missingDayRouteOrTripIsRejected() {
			long place = placeNorth(0.02);
			long otherUser = insertUser();
			createTrip(otherUser);

			assertError(add(tripId, 9, place), HttpStatus.NOT_FOUND, "DAY_NOT_FOUND");
			assertError(add(tripOf(otherUser), 1, place), HttpStatus.NOT_FOUND, "TRIP_NOT_FOUND");
			jdbc.update("DELETE FROM trip_days WHERE trip_id = ?", tripId);
			flush();
			assertError(add(tripId, 1, place), HttpStatus.CONFLICT, "ROUTE_NOT_CREATED");
		}

		/** 숙소에서 북쪽으로 위도 {@code north}만큼 떨어진 장소 (30분) */
		private long placeNorth(double north) {
			Map<String, Object> stay = jdbc.queryForMap("SELECT ST_Y(stay_location::geometry) AS lat, "
					+ "ST_X(stay_location::geometry) AS lng FROM trips WHERE id = ?", tripId);
			return insertPlace("TDN", "넣을 장소", ((Number) stay.get("lat")).doubleValue() + north,
					((Number) stay.get("lng")).doubleValue(), "UNKNOWN", 30);
		}

		private void moveDayToToday() {
			jdbc.update("UPDATE trips SET start_date = '2026-11-01', end_date = '2026-11-01' WHERE id = ?", tripId);
			jdbc.update("UPDATE trip_days SET trip_date = '2026-11-01' WHERE id = ?", dayId);
			flush();
		}
	}

	@Nested
	class DeleteItem {

		@Test
		void removesItemAndRecalculatesDay() {
			MvcTestResult result = delete(tripId, itemB);

			assertThat(result).hasStatusOk();
			assertThat(ids(result, "$.items[*].itemId")).containsExactly(itemA, itemC);
			assertThat(read(result, "$.items[1].seq")).isEqualTo(2);
			assertThat(read(result, "$.legs.length()")).isEqualTo(3);
			assertThat(read(result, "$.summary.itemCount")).isEqualTo(2);
			assertThat(read(result, "$.summary.totalStayMinutes")).isEqualTo(90);
			assertThat(jdbc.queryForObject("SELECT count(*) FROM trip_items WHERE id = ?", Integer.class, itemB))
					.isZero();
		}

		@Test
		void remainingLegsKeepOdsayValuesWithoutCalling() {
			useOdsay();
			when(odsay.searchPath(any(), any())).thenReturn(new OdsayRoute(40, 5000, 1650));
			clearInvocations(odsay);

			// C를 빼면 숙소→A(도보)·A→B는 그대로, B→숙소만 새 대중교통 구간이다
			MvcTestResult result = delete(tripId, itemC);

			verify(odsay, times(1)).searchPath(any(), any());
			assertThat(read(result, "$.legs[*].estimated")).isEqualTo(List.of(true, false, false));
			assertThat(read(result, "$.legs[*].durationMinutes")).asInstanceOf(LIST).endsWith(25, 40);
		}

		@Test
		void mealItemCanBeRemovedToo() {
			jdbc.update("UPDATE trip_items SET origin = 'MEAL', meal_type = 'LUNCH' WHERE id = ?", itemB);
			flush();

			MvcTestResult result = delete(tripId, itemB);

			assertThat(result).hasStatusOk();
			assertThat(ids(result, "$.items[*].itemId")).containsExactly(itemA, itemC);
		}

		@Test
		void dayStaysWhenLastItemIsRemoved() {
			delete(tripId, itemA);
			flush();
			delete(tripId, itemB);
			flush();

			MvcTestResult result = delete(tripId, itemC);

			assertThat(result).hasStatusOk();
			assertThat(read(result, "$.items.length()")).isEqualTo(0);
			assertThat(read(result, "$.legs.length()")).isEqualTo(0);
			assertThat(read(result, "$.departTime")).isNull();
			assertThat(read(result, "$.returnTime")).isNull();
			assertThat(read(result, "$.summary.farePerPerson.amount")).isEqualTo(0);
			assertThat(jdbc.queryForObject("SELECT count(*) FROM trip_days WHERE id = ?", Integer.class, dayId))
					.isEqualTo(1);
		}

		@Test
		void itemOfAnotherTripOrMissingIsNotFound() {
			long otherUser = insertUser();
			createTrip(otherUser);
			long otherTripId = tripOf(otherUser);

			assertError(mvc.delete().uri("/api/trips/{tripId}/items/{itemId}", otherTripId, itemA)
					.header("X-Dev-User-Id", otherUser).exchange(), HttpStatus.NOT_FOUND, "ITEM_NOT_FOUND");
			assertError(delete(tripId, itemC + 100000), HttpStatus.NOT_FOUND, "ITEM_NOT_FOUND");
		}

		@Test
		void confirmedTripCanBeEdited() {
			confirm();

			assertThat(delete(tripId, itemA)).hasStatusOk();
		}

		@Test
		void editedDayIsReturnedInDisplayCurrency() {
			useUsdRate();

			MvcTestResult result = mvc.delete().uri("/api/trips/{tripId}/items/{itemId}", tripId, itemB)
					.header("X-Dev-User-Id", userId).header("X-Currency", "USD").exchange();

			// 먼 장소 B를 빼면 모두 도보라 운임은 0달러
			assertThat(result).hasStatusOk();
			assertThat(read(result, "$.summary.farePerPerson.amount")).isEqualTo(0.0);
			assertThat(read(result, "$.summary.farePerPerson.currency")).isEqualTo("USD");
		}

		@Test
		void foreignCurrencyWithoutRateDoesNotEdit() {
			jdbc.update("DELETE FROM exchange_rates");

			assertError(mvc.delete().uri("/api/trips/{tripId}/items/{itemId}", tripId, itemB)
					.header("X-Dev-User-Id", userId).header("X-Currency", "USD").exchange(),
					HttpStatus.SERVICE_UNAVAILABLE, "EXCHANGE_RATE_UNAVAILABLE");
			assertThat(jdbc.queryForObject("SELECT count(*) FROM trip_items WHERE trip_day_id = ?", Integer.class, dayId))
					.isEqualTo(3);
		}
	}

	// --- 요청

	private MvcTestResult get(long tripId, int dayNumber) {
		return mvc.get().uri("/api/trips/{tripId}/days/{dayNumber}", tripId, dayNumber)
				.header("X-Dev-User-Id", userId).exchange();
	}

	private MvcTestResult reorder(long tripId, int dayNumber, long... itemIds) {
		String ids = String.join(",", java.util.Arrays.stream(itemIds).mapToObj(String::valueOf).toList());
		return mvc.put().uri("/api/trips/{tripId}/days/{dayNumber}/order", tripId, dayNumber)
				.header("X-Dev-User-Id", userId)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"itemIds\": [" + ids + "]}")
				.exchange();
	}

	private MvcTestResult add(long tripId, int dayNumber, long placeId) {
		return mvc.post().uri("/api/trips/{tripId}/days/{dayNumber}/items", tripId, dayNumber)
				.header("X-Dev-User-Id", userId)
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"placeId\": " + placeId + "}")
				.exchange();
	}

	private MvcTestResult delete(long tripId, long itemId) {
		return mvc.delete().uri("/api/trips/{tripId}/items/{itemId}", tripId, itemId)
				.header("X-Dev-User-Id", userId).exchange();
	}

	/**
	 * ODsay를 켜고 처음 순서를 다시 보내, 대중교통 구간(A→B·B→C)을 ODsay 값(25분·1,550원)으로 바꾼다.
	 * 처음 구간은 ODsay를 끈 채 만든 좌표 추정값이라 모두 다시 부른다.
	 */
	private void useOdsay() {
		when(odsay.enabled()).thenReturn(true);
		when(odsay.searchPath(any(), any())).thenReturn(new OdsayRoute(25, 4200, 1550));

		MvcTestResult result = reorder(tripId, 1, itemA, itemB, itemC);

		assertThat(read(result, "$.legs[*].estimated")).isEqualTo(List.of(true, false, false, true));
		verify(odsay, times(2)).searchPath(any(), any());
		flush();
	}

	// --- 데이터

	private long insertUser() {
		return jdbc.queryForObject(
				"INSERT INTO users (name, created_at, updated_at) VALUES ('시험 사용자', now(), now()) RETURNING id", Long.class);
	}

	private void createTrip(long asUserId) {
		assertThat(mvc.post().uri("/api/trips").header("X-Dev-User-Id", asUserId)
				.contentType(MediaType.APPLICATION_JSON).content(TRIP).exchange()).hasStatus(HttpStatus.CREATED);
		flush();
	}

	private long tripOf(long ownerId) {
		return jdbc.queryForObject("SELECT id FROM trips WHERE user_id = ?", Long.class, ownerId);
	}

	/** 덤프의 관광지 하나가 쓰는 분류를 빌려 시험 장소를 넣는다 */
	private long insertPlace(String contentId, String name, double lat, double lng, String hoursType, int stayMinutes) {
		Map<String, Object> classes = jdbc.queryForMap(
				"SELECT class1_code, class2_code, class3_code FROM places p WHERE class1_code = 'HS' AND "
						+ PlaceSql.NOT_EXCLUDED + " ORDER BY id LIMIT 1");
		return jdbc.queryForObject("""
				INSERT INTO places (content_id, content_type_id, class1_code, class2_code, class3_code, name_ko,
				                    ldong_regn_cd, ldong_signgu_cd, location, hours_type, fee_type, stay_minutes,
				                    stay_basis, signal_count, source_modified_at, synced_at, active)
				VALUES (?, 12, ?, ?, ?, ?, '11', '140', ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography, ?, 'UNKNOWN',
				        ?, 'CLASS', 0, now(), now(), true)
				RETURNING id
				""", Long.class, contentId + (System.nanoTime() % 1_000_000_000_000L), classes.get("class1_code"),
				classes.get("class2_code"), classes.get("class3_code"), name, lng, lat, hoursType, stayMinutes);
	}

	private long insertDay(long tripId, int dayNumber, String date) {
		return jdbc.queryForObject("INSERT INTO trip_days (trip_id, day_number, trip_date) VALUES (?, ?, ?::date) RETURNING id",
				Long.class, tripId, dayNumber, date);
	}

	private long insertItem(long dayId, int seq, long placeId, int stayMinutes) {
		return jdbc.queryForObject("""
				INSERT INTO trip_items (trip_day_id, seq, place_id, origin, arrive_time, depart_time, stay_minutes)
				VALUES (?, ?, ?, 'SELECTED', '00:00', '00:00', ?) RETURNING id
				""", Long.class, dayId, seq, placeId, stayMinutes);
	}

	/** 1달러 = 1,400원 */
	private void useUsdRate() {
		jdbc.update("DELETE FROM exchange_rates WHERE currency = 'USD'");
		jdbc.update("""
				INSERT INTO exchange_rates (rate_date, currency, krw_per_unit, fetched_at)
				VALUES ('2026-10-30', 'USD', 1400.0000, now())
				""");
	}

	private void confirm() {
		jdbc.update("UPDATE trips SET status = 'CONFIRMED', confirmed_at = now() WHERE id = ?", tripId);
		flush();
	}

	/** 테스트의 요청들은 한 트랜잭션에서 돌므로, 요청이 끝난 것처럼 DB에 쓰고 영속성 컨텍스트를 비운다 */
	private void flush() {
		entityManager.flush();
		entityManager.clear();
	}

	// --- 응답 읽기

	private static String body(MvcTestResult result) {
		try {
			return result.getResponse().getContentAsString(StandardCharsets.UTF_8);
		}
		catch (java.io.UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Object read(MvcTestResult result, String path) {
		return JsonPath.read(body(result), path);
	}

	private static List<Long> ids(MvcTestResult result, String path) {
		List<Number> values = JsonPath.read(body(result), path);
		return values.stream().map(Number::longValue).toList();
	}

	private static String time(int minutes) {
		return "%02d:%02d".formatted(minutes / 60, minutes % 60);
	}

	private static int minutes(Object time) {
		return java.time.LocalTime.parse((String) time).toSecondOfDay() / 60;
	}

	private static void assertError(MvcTestResult result, HttpStatus status, String code) {
		assertThat(result).hasStatus(status).bodyJson().extractingPath("$.code").isEqualTo(code);
	}
}
