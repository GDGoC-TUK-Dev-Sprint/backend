package com.tukorea.gdgoc.koready.domain.chat.repository;

import com.tukorea.gdgoc.koready.domain.chat.config.ChatSearchProperties;
import com.tukorea.gdgoc.koready.domain.place.repository.PlaceSql;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 챗봇 장소 검색 SQL. 임베딩이 가까운 장소에, 질문의 드문 낱말이 글에 그대로 들어 있는 장소를 더한다.
 * 임베딩만으로는 "휠체어"처럼 글에 한 번 나오는 조건을 놓친다. 장소가 수천 곳이라 벡터 인덱스 없이 모두 잰다.
 */
@Repository
@RequiredArgsConstructor
public class PlaceSearchRepository {

	/**
	 * 낱말은 글에 나오는 가장 긴 앞부분으로 찾는다 ("반려견과" → "반려견"). 띄어쓰기와 대소문자는 무시한다.
	 */
	private static final String SEARCH = """
			WITH scoped AS MATERIALIZED (
			  SELECT e.place_id, e.content, lower(regexp_replace(e.content, '\\s', '', 'g')) AS squeezed,
			         e.embedding <=> CAST(:embedding AS vector) AS distance
			  FROM place_embeddings e JOIN places p ON p.id = e.place_id
			  WHERE %s
			),
			prefixes AS (
			  SELECT DISTINCT word, left(word, n) AS prefix
			  FROM unnest(CAST(:words AS text[])) AS word, generate_series(2, length(word)) AS n
			),
			counted AS (
			  SELECT x.word, x.prefix, count(*) AS places
			  FROM prefixes x JOIN scoped s ON strpos(s.squeezed, x.prefix) > 0
			  GROUP BY x.word, x.prefix
			),
			longest AS (SELECT DISTINCT ON (word) prefix, places FROM counted ORDER BY word, length(prefix) DESC),
			semantic AS (SELECT place_id, content, distance FROM scoped ORDER BY distance, place_id LIMIT :semanticLimit),
			by_word AS (
			  SELECT s.place_id, s.content, s.distance FROM scoped s
			  WHERE EXISTS (SELECT 1 FROM longest l
			                WHERE l.places <= :rareWordMaxPlaces AND strpos(s.squeezed, l.prefix) > 0)
			    AND NOT EXISTS (SELECT 1 FROM semantic m WHERE m.place_id = s.place_id)
			  ORDER BY s.distance, s.place_id LIMIT :wordLimit
			)
			SELECT place_id, content FROM (SELECT * FROM semantic UNION ALL SELECT * FROM by_word) found
			ORDER BY distance, place_id
			""".formatted(PlaceSql.CANDIDATE_SCOPE);

	/** 이름 뒤의 괄호 설명("종묘 [유네스코 세계유산]", "조계사(서울)")과 띄어쓰기는 빼고 찾는다. 긴 이름이 먼저다 */
	private static final String MENTIONED = """
			SELECT place_id, content FROM (
			  SELECT e.place_id, e.content, regexp_replace(p.name_ko, '[\\[(].*$|\\s', '', 'g') AS name
			  FROM place_embeddings e JOIN places p ON p.id = e.place_id
			  WHERE %s
			) named
			WHERE length(name) >= 2 AND strpos(regexp_replace(:text, '\\s', '', 'g'), name) > 0
			ORDER BY length(name) DESC, place_id LIMIT :limit
			""".formatted(PlaceSql.CANDIDATE_SCOPE);
	private static final int MAX_MENTIONED = 5;

	/** 임베딩이 없는 장소는 이름만 준다 */
	private static final String BY_IDS = """
			SELECT p.id AS place_id, coalesce(e.content, p.name_ko) AS content
			FROM places p LEFT JOIN place_embeddings e ON e.place_id = p.id
			WHERE p.id IN (:placeIds)
			""";
	private static final String RECOMMENDABLE_BY_IDS = BY_IDS + "  AND " + PlaceSql.CANDIDATE_SCOPE;

	private static final RowMapper<PlaceDocument> DOCUMENT =
			(rs, rowNum) -> new PlaceDocument(rs.getLong("place_id"), rs.getString("content"));

	private final NamedParameterJdbcTemplate jdbc;
	private final ChatSearchProperties properties;

	/**
	 * 질문에 맞을 만한 장소를 뜻이 가까운 순서로. 추천할 수 없는 장소(숙박·제외 분류·기간이 안 맞는 행사)는 빠진다.
	 *
	 * @param embedding 질문의 임베딩
	 * @param words 질문의 낱말 (소문자)
	 */
	public List<PlaceDocument> search(float[] embedding, List<String> words, LocalDate startDate, LocalDate endDate) {
		MapSqlParameterSource params = new MapSqlParameterSource()
				.addValue("embedding", Arrays.toString(embedding))
				.addValue("words", words.toArray(String[]::new))
				.addValue("startDate", startDate)
				.addValue("endDate", endDate)
				.addValue("semanticLimit", properties.semanticLimit())
				.addValue("wordLimit", properties.wordLimit())
				.addValue("rareWordMaxPlaces", properties.rareWordMaxPlaces());
		return jdbc.query(SEARCH, params, DOCUMENT);
	}

	/** 글에 이름이 나온 장소 */
	public List<PlaceDocument> findMentioned(String text, LocalDate startDate, LocalDate endDate) {
		return jdbc.query(MENTIONED, new MapSqlParameterSource()
				.addValue("text", text)
				.addValue("startDate", startDate)
				.addValue("endDate", endDate)
				.addValue("limit", MAX_MENTIONED), DOCUMENT);
	}

	public List<PlaceDocument> findByPlaceIds(Collection<Long> placeIds) {
		return placeIds.isEmpty() ? List.of()
				: jdbc.query(BY_IDS, new MapSqlParameterSource("placeIds", placeIds), DOCUMENT);
	}

	/** 이 장소들 가운데 지금도 추천할 수 있는 곳. 그사이 사라진 장소와 기간이 안 맞는 행사는 빠진다 */
	public List<PlaceDocument> findRecommendable(Collection<Long> placeIds, LocalDate startDate, LocalDate endDate) {
		return placeIds.isEmpty() ? List.of()
				: jdbc.query(RECOMMENDABLE_BY_IDS, new MapSqlParameterSource()
						.addValue("placeIds", placeIds)
						.addValue("startDate", startDate)
						.addValue("endDate", endDate), DOCUMENT);
	}

	/** 장소와, 임베딩한 장소 글(이름·분류·구·소개·메뉴) */
	public record PlaceDocument(long placeId, String content) {
	}
}
