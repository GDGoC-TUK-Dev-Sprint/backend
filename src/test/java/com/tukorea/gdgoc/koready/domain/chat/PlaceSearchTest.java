package com.tukorea.gdgoc.koready.domain.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.tukorea.gdgoc.koready.domain.chat.repository.PlaceSearchRepository.PlaceDocument;
import com.tukorea.gdgoc.koready.domain.chat.service.PlaceSearchService;
import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import com.tukorea.gdgoc.koready.support.IntegrationTest;
import com.tukorea.gdgoc.koready.support.TestClockConfig;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * 챗봇 장소 검색. 임베딩은 가짜이고, 장소 임베딩을 비운 뒤 실제 장소에 글과 벡터를 넣어 본다.
 * 벡터는 앞 두 칸만 쓴다: 질문이 (1, 0)이고 장소가 (cos, sin)이라 각도가 클수록 멀다.
 */
@IntegrationTest
@TestPropertySource(properties = {
		"koready.chat.search.semantic-limit=2",
		"koready.chat.search.word-limit=2",
		"koready.chat.search.rare-word-max-places=3"})
class PlaceSearchTest {

	@Autowired
	PlaceSearchService placeSearchService;

	@Autowired
	JdbcTemplate jdbc;

	@MockitoBean
	EmbeddingModel embeddingModel;

	/** 추천할 수 있는 장소 */
	List<Long> places;

	@BeforeEach
	void clearEmbeddings() {
		jdbc.update("DELETE FROM place_embeddings");
		places = jdbc.queryForList("""
				SELECT id FROM places WHERE active AND class1_code = 'HS' AND event_start_date IS NULL
				  AND NOT EXISTS (SELECT 1 FROM place_classes x
				                  WHERE x.excluded AND x.code IN (class1_code, class2_code, class3_code))
				ORDER BY id LIMIT 8
				""", Long.class);
		when(embeddingModel.embed(anyString())).thenReturn(vector(0));
	}

	@Test
	void returnsClosestPlacesInOrder() {
		insert(places.get(0), 30, "가");
		insert(places.get(1), 10, "나");
		insert(places.get(2), 20, "다");

		assertThat(search("아무 질문")).containsExactly(
				new PlaceDocument(places.get(1), "나"), new PlaceDocument(places.get(2), "다"));
	}

	/** 조사가 붙은 낱말은 글에 나오는 앞부분으로 찾고, 띄어쓰기와 대소문자는 달라도 된다 */
	@Test
	void addsPlacesContainingRareWord() {
		insertClosestTwo();
		insert(places.get(2), 50, "반려 견 동반");
		insert(places.get(3), 40, "K-POP 전시");
		insert(places.get(4), 30, "고궁");

		assertThat(ids("반려견과 k-pop")).containsExactly(places.get(0), places.get(1), places.get(3), places.get(2));
	}

	@Test
	void ignoresWordFoundInTooManyPlaces() {
		insertClosestTwo();
		for (int i = 2; i < 6; i++) {
			insert(places.get(i), 10 * i, "한옥 카페");
		}

		assertThat(ids("한옥")).containsExactly(places.get(0), places.get(1));
	}

	@Test
	void leavesOutPlacesThatCannotBeRecommended() {
		long lodging = jdbc.queryForObject("SELECT min(id) FROM places WHERE class1_code = 'AC'", Long.class);
		insert(lodging, 0, "한옥 숙소");
		insert(places.get(0), 10, "한옥");

		assertThat(ids("한옥")).containsExactly(places.get(0));
	}

	@Test
	void failsWithLlmUnavailableWithoutLeakingCause() {
		when(embeddingModel.embed(anyString())).thenThrow(new IllegalStateException("Incorrect API key provided: sk-abc"));

		assertThatThrownBy(() -> search("한옥"))
				.isInstanceOfSatisfying(ApiException.class, e -> {
					assertThat(e.getErrorCode()).isEqualTo(ErrorCode.LLM_UNAVAILABLE);
					assertThat(e).hasNoCause().hasMessageNotContaining("sk-abc");
				});
	}

	private void insertClosestTwo() {
		insert(places.get(0), 1, "첫째");
		insert(places.get(1), 2, "둘째");
	}

	private void insert(long placeId, int degrees, String content) {
		jdbc.update("INSERT INTO place_embeddings (place_id, content, embedding) VALUES (?, ?, ?::vector)",
				placeId, content, Arrays.toString(vector(degrees)));
	}

	private static float[] vector(int degrees) {
		float[] vector = new float[3072];
		vector[0] = (float) Math.cos(Math.toRadians(degrees));
		vector[1] = (float) Math.sin(Math.toRadians(degrees));
		return vector;
	}

	private List<PlaceDocument> search(String question) {
		return placeSearchService.search(question, List.of(), TestClockConfig.TODAY, TestClockConfig.TODAY);
	}

	private List<Long> ids(String question) {
		return search(question).stream().map(PlaceDocument::placeId).toList();
	}
}
