package com.tukorea.gdgoc.koready.domain.expense;

import static org.assertj.core.api.Assertions.assertThat;

import com.tukorea.gdgoc.koready.support.IntegrationTest;
import jakarta.persistence.EntityManager;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/**
 * 여행 확정(26)이 저장하는 예상 경비. "오늘"은 2026-11-01이다
 * ({@link com.tukorea.gdgoc.koready.support.TestClockConfig}). 여행마다 운임 1,500원 구간이 하나 있는 하루짜리 동선이 있다.
 */
@IntegrationTest
class TripConfirmTest {

	private static final int OLD_KRW = 999_999;

	@Autowired
	MockMvcTester mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	EntityManager entityManager;

	long userId;

	@BeforeEach
	void createUser() {
		userId = jdbc.queryForObject(
				"INSERT INTO users (name, created_at, updated_at) VALUES ('시험 사용자', now(), now()) RETURNING id", Long.class);
	}

	@Test
	void firstConfirmSavesEstimate() {
		long tripId = insertTrip("DRAFT", "2026-11-10");

		assertThat(confirm(tripId)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("CONFIRMED");

		assertThat(savedMaxByItem(tripId)).hasSize(5).containsEntry("TRANSPORT", 1_500);
	}

	@Test
	void reconfirmOverwritesEstimateWithCurrentRoute() {
		long tripId = insertTrip("DRAFT", "2026-11-10");
		confirm(tripId);
		entityManager.flush();
		// 확정한 뒤 동선을 고쳐 운임이 바뀌었다
		jdbc.update("UPDATE legs SET fare_krw = 2800 WHERE trip_day_id IN (SELECT id FROM trip_days WHERE trip_id = ?)",
				tripId);
		entityManager.clear();

		assertThat(confirm(tripId)).hasStatusOk().bodyJson().extractingPath("$.status").isEqualTo("CONFIRMED");

		assertThat(savedMaxByItem(tripId)).hasSize(5).containsEntry("TRANSPORT", 2_800);
	}

	@Test
	void reconfirmingCompletedTripKeepsEstimate() {
		long tripId = insertTrip("CONFIRMED", "2026-10-20");
		jdbc.update("INSERT INTO trip_cost_estimates (trip_id, item, min_krw, max_krw, created_at) "
				+ "VALUES (?, 'TRANSPORT', ?, ?, now())", tripId, OLD_KRW, OLD_KRW);

		assertThat(confirm(tripId)).hasStatusOk();

		assertThat(savedMaxByItem(tripId)).containsExactly(Map.entry("TRANSPORT", OLD_KRW));
	}

	private MvcTestResult confirm(long tripId) {
		return mvc.post().uri("/api/trips/{tripId}/confirm", tripId).header("X-Dev-User-Id", userId).exchange();
	}

	private Map<String, Integer> savedMaxByItem(long tripId) {
		entityManager.flush();
		return jdbc.queryForList("SELECT item, max_krw FROM trip_cost_estimates WHERE trip_id = ?", tripId).stream()
				.collect(Collectors.toMap(row -> (String) row.get("item"), row -> (Integer) row.get("max_krw")));
	}

	private long insertTrip(String status, String date) {
		long tripId = jdbc.queryForObject("""
				INSERT INTO trips (user_id, status, nationality_code, start_date, end_date, party_size,
				                   stay_type, stay_area_code, stay_name, stay_location,
				                   confirmed_at, created_at, updated_at)
				VALUES (?, ?, 'JP', ?::date, ?::date, 2, 'AREA', 'MYEONGDONG', '명동',
				        ST_GeogFromText('POINT(126.9850 37.5636)'),
				        CASE WHEN ?::text = 'CONFIRMED' THEN now() END, now(), now())
				RETURNING id
				""", Long.class, userId, status, date, date, status);
		long dayId = jdbc.queryForObject(
				"INSERT INTO trip_days (trip_id, day_number, trip_date) VALUES (?, 1, ?::date) RETURNING id",
				Long.class, tripId, date);
		jdbc.update("INSERT INTO legs (trip_day_id, seq, mode, distance_m, duration_minutes, fare_krw) "
				+ "VALUES (?, 1, 'TRANSIT', 3000, 20, 1500)", dayId);
		return tripId;
	}
}
