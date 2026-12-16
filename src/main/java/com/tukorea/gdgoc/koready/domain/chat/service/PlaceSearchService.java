package com.tukorea.gdgoc.koready.domain.chat.service;

import com.tukorea.gdgoc.koready.domain.chat.entity.ChatMessage;
import com.tukorea.gdgoc.koready.domain.chat.repository.PlaceSearchRepository;
import com.tukorea.gdgoc.koready.domain.chat.repository.PlaceSearchRepository.PlaceDocument;
import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Service;

/**
 * 챗봇 질문에 맞을 만한 장소를 찾는다. 결과는 LLM이 고를 후보이고, 질문의 조건을 모두 만족한다는 뜻은 아니다.
 */
@Service
@RequiredArgsConstructor
public class PlaceSearchService {

	/** 이보다 긴 낱말은 앞부분만 쓴다 (장소 글에 나올 만한 길이) */
	private static final int MAX_WORD_LENGTH = 20;
	private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}-]{2,}");

	private final EmbeddingModel embeddingModel;
	private final PlaceSearchRepository placeSearchRepository;

	/**
	 * 질문에 맞을 만한 장소. 임베딩을 받지 못하면 {@code 503 LLM_UNAVAILABLE}
	 *
	 * @param startDate 이 기간에 열지 않는 행사는 뺀다
	 */
	public List<PlaceDocument> search(String question, LocalDate startDate, LocalDate endDate) {
		return placeSearchRepository.search(embed(question), words(question), startDate, endDate);
	}

	/** 앞 대화의 장소: 카드로 보여 준 곳과, 마지막 질문과 답에 이름만 나온 곳 */
	List<PlaceDocument> searchHistory(List<ChatMessage> history, LocalDate startDate, LocalDate endDate) {
		if (history.isEmpty()) {
			return List.of();
		}
		Set<Long> shown = history.stream().flatMap(message -> message.getPlaceIds().stream()).collect(Collectors.toSet());
		ChatMessage last = history.getLast();
		return Stream.concat(
				placeSearchRepository.findRecommendable(shown, startDate, endDate).stream(),
				placeSearchRepository.findMentioned(last.getQuestion() + "\n" + last.getReply(), startDate, endDate).stream())
				.toList();
	}

	/** 이 장소들의 글 */
	public List<PlaceDocument> find(Collection<Long> placeIds) {
		return placeSearchRepository.findByPlaceIds(placeIds);
	}

	private float[] embed(String question) {
		try {
			return embeddingModel.embed(question);
		} catch (RuntimeException e) {
			// 원인 예외는 넘기지 않는다: OpenAI 인증 오류 메시지에 키 일부가 들어 있다
			throw new ApiException(ErrorCode.LLM_UNAVAILABLE, "질문 임베딩에 실패했습니다: " + e.getClass().getSimpleName());
		}
	}

	static List<String> words(String question) {
		return WORD.matcher(question.toLowerCase(Locale.ROOT)).results()
				.map(MatchResult::group)
				.map(word -> word.substring(0, Math.min(word.length(), MAX_WORD_LENGTH)))
				.distinct()
				.toList();
	}
}
