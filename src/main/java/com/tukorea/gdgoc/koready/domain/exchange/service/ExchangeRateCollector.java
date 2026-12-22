package com.tukorea.gdgoc.koready.domain.exchange.service;

import com.tukorea.gdgoc.koready.domain.exchange.config.ExchangeProperties;
import com.tukorea.gdgoc.koready.domain.exchange.entity.Currency;
import com.tukorea.gdgoc.koready.domain.exchange.entity.ExchangeRate;
import com.tukorea.gdgoc.koready.domain.exchange.repository.ExchangeRateRepository;
import com.tukorea.gdgoc.koready.infra.koreaexim.KoreaEximClient;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 한국수출입은행 환율을 받아 {@code exchange_rates}에 저장한다.
 * <ul>
 *   <li>정해진 시각({@code koready.exchange.collect-cron})마다 최근 {@code backfill-days}일(오늘 포함) 중 통화가 다 차지 않은 날을 채운다.
 *       한 번 실패해도 다음 실행이 빠진 날을 다시 받는다 (오늘만 받으면 그날 실패가 서버를 다시 켤 때까지 남는다)</li>
 *   <li>서버를 켤 때도 같은 채우기를 한다. 서버 시작을 붙잡지 않게 따로 돈다</li>
 *   <li>지난 날인데 고시가 없던 날(주말·공휴일)은 기억해 두고 다시 부르지 않는다. 오늘은 고시 전일 수 있어 기억하지 않는다</li>
 *   <li>채우기가 끝나면 통화별 최근 고시일을 보고, 환율이 없으면(외화 요청이 503) ERROR, 오래됐으면 WARN 로그를 남긴다</li>
 * </ul>
 * 인증키가 없으면 수집하지 않는다 (테스트·로컬). 수집·저장에 실패해도 예외를 밖으로 내지 않고 로그만 남긴다
 * (서버 시작·스케줄이 멈추지 않게). 적재 모드(loader)에서는 돌지 않는다.
 */
@Slf4j
@Component
@Profile("!loader")
@RequiredArgsConstructor
public class ExchangeRateCollector {

	private static final String KEY_MISSING = "한국수출입은행 인증키(KOREAEXIM_API_KEY)가 없어 환율을 수집하지 않습니다";

	private final KoreaEximClient client;
	private final ExchangeRateRepository rates;
	private final ExchangeProperties properties;
	private final Clock clock;

	/** 고시가 없다고 확인한 지난 날 (주말·공휴일). 다시 불러도 비어 있으니 건너뛴다 */
	private final Set<LocalDate> noRateDays = ConcurrentHashMap.newKeySet();

	@Scheduled(cron = "${koready.exchange.collect-cron}", zone = "Asia/Seoul")
	public void collectScheduled() {
		if (!client.isConfigured()) {
			log.warn(KEY_MISSING);
			checkRates();
			return;
		}
		// 채우는 일수가 0이어도 스케줄은 오늘은 받는다
		fillMissingDays(Math.max(1, properties.backfillDays()));
		checkRates();
	}

	@EventListener(ApplicationReadyEvent.class)
	public void backfill() {
		if (!client.isConfigured()) {
			log.warn(KEY_MISSING);
			checkRates();
			return;
		}
		Thread.ofVirtual().name("exchange-rate-backfill").start(() -> {
			fillMissingDays(properties.backfillDays());
			checkRates();
		});
	}

	/**
	 * 오늘부터 {@code days}일 거슬러 올라가 통화가 다 차지 않은 날을 오래된 날부터 채우고, 저장한 환율 수를 돌려준다
	 * (한 통화만 빠진 날도 다시 받는다). API 호출이 실패하면 남은 날도 실패할 것이라(인증키 오류·한도 초과·장애) 거기서 멈추고 다음 실행에 맡긴다.
	 */
	int fillMissingDays(int days) {
		LocalDate today = LocalDate.now(clock);
		noRateDays.removeIf(date -> date.isBefore(today.minusDays(days)));
		int saved = 0;
		for (int daysAgo = days - 1; daysAgo >= 0; daysAgo--) {
			LocalDate date = today.minusDays(daysAgo);
			if (noRateDays.contains(date)) {
				continue;
			}
			try {
				if (rates.countByRateDate(date) >= Currency.values().length) {
					continue;
				}
				saved += fetchAndSave(date);
			} catch (FetchFailedException e) {
				log.warn("{} 환율 수집 실패, 남은 날은 다음 수집 때 다시 받습니다: {}", date, e.getMessage());
				break;
			} catch (RuntimeException e) {
				log.warn("{} 환율 채우기 실패: {}", date, e.getMessage(), e);
			}
		}
		return saved;
	}

	/**
	 * 그 고시일의 환율을 받아 저장(이미 있으면 갱신)하고, 저장한 통화 수를 돌려준다. 호출에 실패하면 로그만 남기고 0이다.
	 */
	public int collect(LocalDate date) {
		if (!client.isConfigured()) {
			return 0;
		}
		try {
			return fetchAndSave(date);
		} catch (FetchFailedException e) {
			log.warn("{} 환율 수집 실패: {}", date, e.getMessage());
			return 0;
		}
	}

	/**
	 * 통화별 가장 최근 고시 환율을 보고 문제를 로그로 남긴다. 환율이 없는 통화는 ERROR(외화 요청이 {@code 503 EXCHANGE_RATE_UNAVAILABLE}),
	 * 최근 고시일이 {@code stale-days}일보다 오래된 통화는 WARN. 문제가 있는 통화를 돌려준다 (없으면 빈 목록).
	 */
	List<Currency> checkRates() {
		LocalDate today = LocalDate.now(clock);
		List<Currency> missing = new ArrayList<>();
		Map<Currency, LocalDate> stale = new EnumMap<>(Currency.class);
		for (Currency currency : Currency.values()) {
			try {
				LocalDate latest = rates.findLatest(currency, today, PageRequest.of(0, 1)).stream()
						.findFirst()
						.map(ExchangeRate::getRateDate)
						.orElse(null);
				if (latest == null) {
					missing.add(currency);
				} else if (latest.isBefore(today.minusDays(properties.staleDays()))) {
					stale.put(currency, latest);
				}
			} catch (RuntimeException e) {
				log.warn("{} 환율 상태 확인 실패: {}", currency, e.getMessage(), e);
			}
		}
		if (!missing.isEmpty()) {
			log.error("저장된 환율이 없습니다: {}. 이 통화로 환산하는 요청은 503 EXCHANGE_RATE_UNAVAILABLE입니다 "
					+ "(KOREAEXIM_API_KEY와 수집 로그를 확인하세요)", missing);
		}
		if (!stale.isEmpty()) {
			log.warn("환율이 {}일 넘게 갱신되지 않았습니다 (통화=마지막 고시일): {}", properties.staleDays(), stale);
		}
		List<Currency> problems = new ArrayList<>(missing);
		problems.addAll(stale.keySet());
		return problems;
	}

	/**
	 * 받아서 저장한다. 저장에 실패한 통화는 건너뛰고 나머지를 저장한다.
	 * 시작 시 채우기 스레드와 스케줄이 같은 날을 동시에 넣지 않게 한 번에 하나만 돈다.
	 *
	 * @throws FetchFailedException API 호출이 실패했을 때
	 */
	private synchronized int fetchAndSave(LocalDate date) {
		Map<String, BigDecimal> fetched;
		try {
			fetched = client.fetchRates(date);
		} catch (RuntimeException e) {
			throw new FetchFailedException(e.getMessage());
		}
		if (fetched.isEmpty()) {
			if (date.isBefore(LocalDate.now(clock))) {
				noRateDays.add(date);
			}
			log.debug("{} 고시 환율 없음 (주말·공휴일·고시 전)", date);
			return 0;
		}
		Instant now = clock.instant();
		int saved = 0;
		for (Currency currency : Currency.values()) {
			BigDecimal krwPerUnit = fetched.get(currency.name());
			if (krwPerUnit == null) {
				log.warn("{} {} 환율이 응답에 없습니다", date, currency);
				continue;
			}
			try {
				ExchangeRate rate = rates.findByRateDateAndCurrency(date, currency)
						.map(existing -> {
							existing.update(krwPerUnit, now);
							return existing;
						})
						.orElseGet(() -> ExchangeRate.of(date, currency, krwPerUnit, now));
				rates.save(rate);
				saved++;
			} catch (RuntimeException e) {
				log.warn("{} {} 환율 저장 실패: {}", date, currency, e.getMessage(), e);
			}
		}
		if (saved > 0) {
			log.info("{} 환율 {}개 저장", date, saved);
		}
		return saved;
	}

	/** API 호출 실패 (인증키 오류·한도 초과·연결 실패 등). 메시지에 인증키는 들어 있지 않다 */
	private static final class FetchFailedException extends RuntimeException {

		FetchFailedException(String message) {
			super(message, null, false, false);
		}
	}
}
