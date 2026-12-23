package com.tukorea.gdgoc.koready.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.jayway.jsonpath.JsonPath;
import com.tukorea.gdgoc.koready.domain.chat.repository.ChatMessageRepository;
import com.tukorea.gdgoc.koready.support.IntegrationTest;
import jakarta.persistence.EntityManager;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import tools.jackson.databind.json.JsonMapper;

/**
 * 챗봇 질문 보내기. 임베딩과 LLM은 가짜이고, LLM에 보낸 글과 LLM 답을 다룬 결과를 본다.
 * 실제 장소 5곳만 찾을 수 있게 넣는다. 오늘은 2026-11-01이고 여행은 11-10부터다.
 */
@IntegrationTest
@TestPropertySource(properties = "koready.chat.daily-limit=2")
class ChatMessageTest {

	@Autowired
	MockMvcTester mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	EntityManager entityManager;

	@Autowired
	JsonMapper jsonMapper;

	@MockitoBean
	EmbeddingModel embeddingModel;

	@MockitoBean
	ChatModel chatModel;

	@MockitoSpyBean
	ChatMessageRepository chatMessages;

	long userId;
	List<Long> places;

	@BeforeEach
	void seed() {
		userId = insertUser();
		jdbc.update("DELETE FROM place_embeddings");
		places = jdbc.queryForList("""
				SELECT id FROM places WHERE active AND class1_code = 'HS' AND event_start_date IS NULL
				  AND NOT EXISTS (SELECT 1 FROM place_classes x
				                  WHERE x.excluded AND x.code IN (class1_code, class2_code, class3_code))
				ORDER BY id LIMIT 5
				""", Long.class);
		float[] vector = new float[3072];
		vector[0] = 1;
		for (Long place : places) {
			jdbc.update("INSERT INTO place_embeddings (place_id, content, embedding) VALUES (?, ?, ?::vector)",
					place, "소개 " + place, Arrays.toString(vector));
			jdbc.update("UPDATE places SET hours_type = 'UNKNOWN' WHERE id = ?", place);
		}
		when(embeddingModel.embed(anyString())).thenReturn(vector);
		when(chatModel.getOptions()).thenReturn(OpenAiChatOptions.builder().build());
		answer();
	}

	@Test
	void answersWithoutTrip() {
		answer(places.get(1), places.get(0));

		MvcTestResult result = ask(null, "한옥 추천해줘");

		assertThat(result).hasStatusOk();
		assertThat(read(result, "$.reply")).isEqualTo("답변이에요.");
		assertThat(ids(result)).containsExactly(places.get(1), places.get(0));
		assertThat(read(result, "$.places[0].summary")).isEqualTo("한 줄");
		assertThat(read(result, "$.places[0].tags")).isEqualTo(List.of("고즈넉한 분위기", "한적한 분위기"));
		assertThat(read(result, "$.places[0].reference")).isNull();
		assertThat(read(result, "$.places[0].inTrip")).isNull();
		assertThat(read(result, "$.suggestedQuestions.length()")).isEqualTo(3);
		assertThat(read(result, "$.answeredAt")).isEqualTo("2026-11-01T10:00:00+09:00");
	}

	/** LLM이 지어낸 번호와 되풀이한 번호는 버리고 세 곳까지만 준다 */
	@Test
	void keepsOnlySearchedPlaces() {
		answer(-1L, places.get(0), places.get(0), places.get(1), places.get(2), places.get(3));

		assertThat(ids(ask(null, "한옥"))).containsExactly(places.get(0), places.get(1), places.get(2));
	}

	@Test
	void tellsPlaceFactsToLlm() {
		jdbc.update("UPDATE places SET hours_text_ko = '09:00~18:00', fee_type = 'PAID', fee_text_ko = '성인 3,000원', "
				+ "intro_raw = '{\"reservationfood\": \"전화 예약\"}'::jsonb WHERE id = ?", places.get(0));
		jdbc.update("UPDATE places SET fee_type = 'FREE', intro_raw = NULL WHERE id = ?", places.get(1));

		ask(null, "한옥");

		String sent = sentToLlm();
		assertThat(sent).contains("소개 " + places.get(0), "운영시간: 09:00~18:00", "요금: 성인 3,000원", "예약 안내: 전화 예약",
				"요금: 무료", "[지금] 2026-11-01(일) 10:00");
	}

	@Test
	void fillsCardFromMyTrip() {
		long tripId = createTrip(userId);
		long dayId = insertDay(tripId, "2026-11-10");
		insertItem(dayId, 1, places.get(0), "09:30");
		answer(places.get(0), places.get(1));

		MvcTestResult result = ask(tripId, "한옥");

		assertThat(result).hasStatusOk();
		String name = jdbc.queryForObject("SELECT name_ko FROM places WHERE id = ?", String.class, places.get(0));
		assertThat(read(result, "$.places[0].inTrip.dayNumber")).isEqualTo(1);
		assertThat(read(result, "$.places[0].reference.distanceM")).isEqualTo(0);
		assertThat(read(result, "$.places[1].inTrip")).isNull();
		assertThat(read(result, "$.places[1].reference.type")).isEqualTo("NEXT_ITEM");
		assertThat(read(result, "$.places[1].reference.label")).isEqualTo(name);
		assertThat(sentToLlm()).contains("다음 일정: " + name, "1일차 2026-11-10(화)", "내 일정: 1일차에 있음",
				"일정에 넣는 방법: 없음");
	}

	/** "내일 첫 번째 장소 입장료"처럼 이름 없이 물어도 답할 수 있게, 검색에 안 걸린 내 일정의 장소도 보낸다 */
	@Test
	void tellsFactsOfTripPlacesNotFoundBySearch() {
		long tripId = createTrip(userId);
		insertItem(insertDay(tripId, "2026-11-10"), 1, places.get(0), "09:30");
		jdbc.update("DELETE FROM place_embeddings WHERE place_id = ?", places.get(0));
		jdbc.update("UPDATE places SET fee_type = 'PAID', fee_text_ko = '성인 3,000원' WHERE id = ?", places.get(0));

		ask(tripId, "첫 번째 장소 입장료 얼마야?");

		assertThat(sentToLlm()).contains("- 번호 " + places.get(0) + ": ", "요금: 성인 3,000원");
	}

	@Test
	void leavesOutEventsEndedDuringTrip() {
		long tripId = createTrip(userId);
		moveTrip(tripId, "2026-10-30", "2026-11-03");
		jdbc.update("UPDATE places SET event_start_date = '2026-10-29', event_end_date = '2026-10-31' WHERE id = ?", places.get(0));
		jdbc.update("UPDATE places SET event_start_date = '2026-10-29', event_end_date = '2026-11-01' WHERE id = ?", places.get(1));

		ask(tripId, "축제");

		assertThat(sentToLlm()).contains("소개 " + places.get(1)).doesNotContain("소개 " + places.get(0));
	}

	/** 어제 일정이 자정을 넘겨 오늘 10:30까지 이어진다. 지금은 10:00이다 */
	@Test
	void nextItemCanBeAfterMidnight() {
		long tripId = createTrip(userId);
		moveTrip(tripId, "2026-10-31", "2026-10-31");
		long dayId = insertDay(tripId, "2026-10-31");
		insertItem(dayId, 1, places.get(0), "20:00");
		insertItem(dayId, 2, places.get(1), "10:30");
		answer(places.get(1));

		MvcTestResult result = ask(tripId, "한옥");

		assertThat(read(result, "$.places[0].reference.type")).isEqualTo("NEXT_ITEM");
		assertThat(read(result, "$.places[0].reference.distanceM")).isEqualTo(0);
	}

	@Test
	void measuresFromStayBeforeRouteIsCreated() {
		long tripId = createTrip(userId);
		answer(places.get(0));

		MvcTestResult result = ask(tripId, "한옥");

		assertThat(read(result, "$.places[0].reference.type")).isEqualTo("STAY");
		assertThat(read(result, "$.places[0].reference.label")).isEqualTo("명동");
		assertThat(sentToLlm()).contains("아직 동선을 만들지 않았다", "일정에 넣는 방법: 장소 선택 화면에서 '담기'를");
	}

	/** 챗봇은 일정을 바꾸지 않는다. 넣어 달라고 하면 서버가 안내한다 */
	@Test
	void doesNotAddToCreatedItinerary() {
		long tripId = createTrip(userId);
		insertItem(insertDay(tripId, "2026-11-10"), 1, places.get(0), "09:30");
		jdbc.update("UPDATE places SET name_ko = '장소' || id WHERE id IN (?, ?)", places.get(0), places.get(1));
		answer(true, places.get(0), places.get(1));

		assertThat(read(ask(tripId, "두 곳 일정에 넣어줘"), "$.reply"))
				.isEqualTo("장소%d: 이미 1일차 일정에 있어요. 이미 만든 일정에는 챗봇이 장소를 넣을 수 없어요.".formatted(places.get(0)));
	}

	@Test
	void saysOnlyAlreadyInItinerary() {
		long tripId = createTrip(userId);
		insertItem(insertDay(tripId, "2026-11-10"), 1, places.get(0), "09:30");
		jdbc.update("UPDATE places SET name_ko = '장소' || id WHERE id = ?", places.get(0));
		answer(true, places.get(0));

		assertThat(read(ask(tripId, "일정에 넣어줘"), "$.reply"))
				.isEqualTo("장소%d: 이미 1일차 일정에 있어요.".formatted(places.get(0)));
	}

	@Test
	void guidesHowToPickBeforeRouteIsCreated() {
		answer(true, places.get(0));

		assertThat(read(ask(null, "일정에 넣어줘"), "$.reply")).isEqualTo("장소를 담으려면 여행을 먼저 만들어 주세요.");
		assertThat(read(ask(createTrip(userId), "일정에 넣어줘"), "$.reply"))
				.isEqualTo("장소 선택 화면에서 '담기'를 누르고 동선을 만들면 일정에 들어가요.");
	}

	/** 어느 장소인지 몰라 고른 장소가 없으면 LLM의 답을 그대로 준다 */
	@Test
	void keepsReplyWhenPlaceToAddIsUnknown() {
		answer(true);

		assertThat(read(ask(null, "그거 넣어줘"), "$.reply")).isEqualTo("답변이에요.");
	}

	/** "거기"처럼 앞 대화의 장소를 가리켜도, 검색에 안 걸린 그 장소의 정보를 보낸다 */
	@Test
	void continuesConversation() {
		long shown = places.get(0);
		answer(shown);
		String conversationId = (String) read(ask(null, "궁 추천해줘"), "$.conversationId");
		jdbc.update("DELETE FROM place_embeddings WHERE place_id = ?", shown);
		jdbc.update("UPDATE places SET hours_text_ko = '09:00~18:00' WHERE id = ?", shown);
		clearInvocations(chatModel);

		MvcTestResult result = send(userId, Map.of("conversationId", conversationId, "message", "거기 몇 시까지 해?"));

		assertThat(result).hasStatusOk();
		assertThat(read(result, "$.conversationId")).isEqualTo(conversationId);
		assertThat(sentToLlm()).contains("사용자: 궁 추천해줘", "챗봇: 답변이에요.", "보여 준 장소 번호(순서대로): [" + shown + "]",
				"운영시간: 09:00~18:00");
	}

	/** 카드 없이 답에 이름만 나온 장소도 찾는다. 이름의 괄호 설명과 띄어쓰기는 달라도 된다 */
	@Test
	void findsPlaceOnlyNamedInLastReply() {
		long named = places.get(4);
		jdbc.update("UPDATE places SET name_ko = '시험용궁 (서울)' WHERE id = ?", named);
		long messageId = insertMessage("궁 추천해줘", "시험 용궁이 있어요.", "{}");
		// 검색에는 먼저 나오는 다른 20곳만 걸린다
		float[] far = new float[3072];
		far[1] = 1;
		jdbc.update("UPDATE place_embeddings SET embedding = ?::vector", Arrays.toString(far));
		float[] close = new float[3072];
		close[0] = 1;
		jdbc.update("""
				INSERT INTO place_embeddings (place_id, content, embedding)
				SELECT id, '다른 곳', ?::vector FROM places
				WHERE active AND class1_code = 'FD' AND event_start_date IS NULL
				  AND NOT EXISTS (SELECT 1 FROM place_classes x
				                  WHERE x.excluded AND x.code IN (class1_code, class2_code, class3_code))
				ORDER BY id LIMIT 20
				""", Arrays.toString(close));

		send(userId, Map.of("conversationId", conversationOf(messageId), "message", "거기 몇 시까지 해?"));

		assertThat(sentToLlm()).contains("소개 " + named);
	}

	/** 앞 대화에서 보여 준 행사가 그사이 끝났으면 다시 추천하지 않는다 */
	@Test
	void leavesOutShownEventThatEnded() {
		long ended = places.get(0);
		jdbc.update("UPDATE places SET event_start_date = '2026-10-01', event_end_date = '2026-10-31' WHERE id = ?", ended);
		long messageId = insertMessage("축제 추천해줘", "축제예요.", "{" + ended + "}");
		answer(ended, places.get(1));

		MvcTestResult result = send(userId,
				Map.of("conversationId", conversationOf(messageId), "message", "다른 축제도 추천해줘"));

		assertThat(sentToLlm()).doesNotContain("소개 " + ended);
		assertThat(ids(result)).containsExactly(places.get(1));
	}

	@Test
	void answersEvenIfSavingFails() {
		doThrow(new DataIntegrityViolationException("저장 실패")).when(chatMessages).save(any());

		MvcTestResult result = ask(null, "한옥");

		assertThat(result).hasStatusOk();
		assertThat(read(result, "$.reply")).isEqualTo("답변이에요.");
		ask(null, "둘");
		assertThat(ask(null, "셋")).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
	}

	@Test
	void startsNewConversationWithoutId() {
		ask(null, "궁 추천해줘");
		clearInvocations(chatModel);

		ask(null, "다른 질문");

		assertThat(sentToLlm()).doesNotContain("궁 추천해줘");
	}

	@Test
	void hidesOthersConversation() {
		String conversationId = (String) read(ask(null, "비밀 질문"), "$.conversationId");
		clearInvocations(chatModel);

		send(insertUser(), Map.of("conversationId", conversationId, "message", "앞에서 뭐라고 했어?"));

		assertThat(sentToLlm()).doesNotContain("비밀 질문");
	}

	@Test
	void conversationIsDeletedWithUser() {
		ask(null, "한옥");
		entityManager.flush();
		assertThat(savedMessages()).isEqualTo(1);

		jdbc.update("DELETE FROM users WHERE id = ?", userId);

		assertThat(savedMessages()).isZero();
	}

	@Test
	void rejectsOthersTrip() {
		long tripId = createTrip(insertUser());

		MvcTestResult result = ask(tripId, "한옥");

		assertThat(result).hasStatus(HttpStatus.NOT_FOUND);
		assertThat(read(result, "$.code")).isEqualTo("TRIP_NOT_FOUND");
		verify(chatModel, never()).call(any(Prompt.class));
	}

	@Test
	void rejectsInvalidRequest() {
		assertThat(ask(null, " ")).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(ask(null, "한옥\0")).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(ask(null, "한옥\n카페")).hasStatusOk();
		assertThat(ask(null, "가".repeat(501))).hasStatus(HttpStatus.BAD_REQUEST);
		assertThat(send(userId, Map.of("message", "한옥", "conversationId", "abc"))).hasStatus(HttpStatus.BAD_REQUEST);
	}

	@Test
	void limitsQuestionsPerDay() {
		assertThat(ask(null, "하나")).hasStatusOk();
		assertThat(ask(null, "둘")).hasStatusOk();

		MvcTestResult result = ask(null, "셋");

		assertThat(result).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
		assertThat(read(result, "$.code")).isEqualTo("TOO_MANY_REQUESTS");
		userId = insertUser();
		assertThat(ask(null, "다른 사용자")).hasStatusOk();
	}

	@Test
	void failedQuestionIsNotCounted() {
		when(chatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException());
		for (int i = 0; i < 3; i++) {
			assertThat(ask(null, "한옥")).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
		}
		assertThat(savedMessages()).isZero();
	}

	@Test
	void failsWithLlmUnavailableWithoutLeakingCause() {
		when(chatModel.call(any(Prompt.class))).thenThrow(new IllegalStateException("Incorrect API key provided: sk-abc"));

		MvcTestResult result = ask(null, "한옥");

		assertThat(result).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
		assertThat(read(result, "$.code")).isEqualTo("LLM_UNAVAILABLE");
		assertThat(body(result)).doesNotContain("sk-abc");
	}

	/** LLM이 이 장소들을 고른 답을 하게 한다 */
	private void answer(Long... placeIds) {
		answer(false, placeIds);
	}

	private void answer(boolean addToTrip, Long... placeIds) {
		List<Map<String, Object>> picks = Arrays.stream(placeIds)
				.map(id -> Map.<String, Object>of("placeId", id, "summary", "한 줄",
						"tags", List.of("고즈넉한 분위기", "한적한 분위기", "셋째")))
				.toList();
		String json = jsonMapper.writeValueAsString(Map.of("reply", "답변이에요.", "addToTrip", addToTrip, "places", picks,
				"suggestedQuestions", List.of("하나", "둘", "셋", "넷")));
		when(chatModel.call(any(Prompt.class)))
				.thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(json)))));
	}

	private long insertMessage(String question, String reply, String placeIds) {
		return jdbc.queryForObject("""
				INSERT INTO chat_messages (user_id, conversation_id, question, reply, place_ids, created_at)
				VALUES (?, gen_random_uuid(), ?, ?, ?::bigint[], now()) RETURNING id
				""", Long.class, userId, question, reply, placeIds);
	}

	private String conversationOf(long messageId) {
		return jdbc.queryForObject("SELECT conversation_id::text FROM chat_messages WHERE id = ?", String.class, messageId);
	}

	private int savedMessages() {
		return jdbc.queryForObject("SELECT count(*) FROM chat_messages WHERE user_id = ?", Integer.class, userId);
	}

	private String sentToLlm() {
		ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
		verify(chatModel).call(prompt.capture());
		return prompt.getValue().getUserMessage().getText();
	}

	private MvcTestResult ask(Long tripId, String message) {
		Map<String, Object> body = new HashMap<>();
		body.put("tripId", tripId);
		body.put("message", message);
		return send(userId, body);
	}

	private MvcTestResult send(long asUserId, Map<String, Object> body) {
		entityManager.flush();
		entityManager.clear();
		return mvc.post().uri("/api/chat/messages").header("X-Dev-User-Id", asUserId)
				.contentType(MediaType.APPLICATION_JSON).content(jsonMapper.writeValueAsString(body)).exchange();
	}

	private static String body(MvcTestResult result) {
		return new String(result.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
	}

	private static Object read(MvcTestResult result, String path) {
		return JsonPath.read(body(result), path);
	}

	private static List<Long> ids(MvcTestResult result) {
		List<Number> ids = JsonPath.read(body(result), "$.places[*].place.placeId");
		return ids.stream().map(Number::longValue).toList();
	}

	private long insertUser() {
		return jdbc.queryForObject(
				"INSERT INTO users (name, created_at, updated_at) VALUES ('시험 사용자', now(), now()) RETURNING id", Long.class);
	}

	private long createTrip(long ownerId) {
		assertThat(mvc.post().uri("/api/trips").header("X-Dev-User-Id", ownerId)
				.contentType(MediaType.APPLICATION_JSON).content("""
						{"nationality": "JP", "startDate": "2026-11-10", "endDate": "2026-11-10", "partySize": 2,
						 "stay": {"type": "AREA", "areaCode": "MYEONGDONG"}}
						""").exchange()).hasStatus(HttpStatus.CREATED);
		return jdbc.queryForObject("SELECT id FROM trips WHERE user_id = ?", Long.class, ownerId);
	}

	private void moveTrip(long tripId, String startDate, String endDate) {
		jdbc.update("UPDATE trips SET start_date = ?::date, end_date = ?::date WHERE id = ?", startDate, endDate, tripId);
	}

	private long insertDay(long tripId, String date) {
		return insertDay(tripId, 1, date);
	}

	private long insertDay(long tripId, int dayNumber, String date) {
		return jdbc.queryForObject(
				"INSERT INTO trip_days (trip_id, day_number, trip_date) VALUES (?, ?, ?::date) RETURNING id",
				Long.class, tripId, dayNumber, date);
	}

	private void insertItem(long dayId, int seq, long placeId, String arriveTime) {
		jdbc.update("""
				INSERT INTO trip_items (trip_day_id, seq, place_id, origin, arrive_time, depart_time, stay_minutes)
				VALUES (?, ?, ?, 'SELECTED', ?::time, ?::time, 60)
				""", dayId, seq, placeId, arriveTime, arriveTime);
	}
}
