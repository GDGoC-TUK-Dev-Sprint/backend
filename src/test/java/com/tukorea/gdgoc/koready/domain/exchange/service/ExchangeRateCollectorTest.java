package com.tukorea.gdgoc.koready.domain.exchange.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.tukorea.gdgoc.koready.domain.exchange.config.ExchangeProperties;
import com.tukorea.gdgoc.koready.domain.exchange.entity.Currency;
import com.tukorea.gdgoc.koready.domain.exchange.entity.ExchangeRate;
import com.tukorea.gdgoc.koready.domain.exchange.repository.ExchangeRateRepository;
import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import com.tukorea.gdgoc.koready.infra.koreaexim.KoreaEximClient;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * 환율 수집. 오늘은 2026-12-21(월)이고, 채우는 일수 3이면 12-19(토)·12-20(일)·12-21(월)을 본다.
 */
class ExchangeRateCollectorTest {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
	private static final LocalDate FRIDAY = TODAY.minusDays(3);
	private static final LocalDate SATURDAY = TODAY.minusDays(2);
	private static final LocalDate SUNDAY = TODAY.minusDays(1);
	private static final Map<String, BigDecimal> RATES = Map.of(
			"USD", new BigDecimal("1398.5"), "JPY", new BigDecimal("9.0512"), "EUR", new BigDecimal("1512.34"));

	private final KoreaEximClient client = mock(KoreaEximClient.class);
	private final ExchangeRateRepository rates = mock(ExchangeRateRepository.class);
	private final Clock clock = Clock.fixed(TODAY.atTime(11, 30).atZone(SEOUL).toInstant(), SEOUL);
	private ExchangeRateCollector collector = collector(3);

	@BeforeEach
	void setUp() {
		when(client.isConfigured()).thenReturn(true);
		when(client.fetchRates(any())).thenReturn(Map.of());
		when(rates.findByRateDateAndCurrency(any(), any())).thenReturn(Optional.empty());
		when(rates.findLatest(any(), any(), any())).thenReturn(List.of());
	}

	/** 오늘만 받던 때는 스케줄이 실패한 날이 서버를 다시 켤 때까지 비어 있었다. 이제 다음 실행이 지난 빈 날도 받는다 */
	@Test
	void scheduledRunFillsPastMissingDayAfterEarlierFailure() {
		collector = collector(4);
		when(client.fetchRates(FRIDAY))
				.thenThrow(new ApiException(ErrorCode.EXTERNAL_API_FAILED, "HTTP 500"))
				.thenReturn(RATES);

		assertThat(collector.fillMissingDays(4)).isZero();
		assertThat(collector.fillMissingDays(4)).isEqualTo(3);

		verify(client, times(2)).fetchRates(FRIDAY);
		verify(rates, times(3)).save(any());
	}

	/** 환산은 최근 환율을 쓰므로 오늘부터 받는다 */
	@Test
	void fetchesTodayFirst() {
		collector.fillMissingDays(3);

		InOrder order = inOrder(client);
		order.verify(client).fetchRates(TODAY);
		order.verify(client).fetchRates(SUNDAY);
		order.verify(client).fetchRates(SATURDAY);
	}

	/** 지난 날 하나가 계속 실패해도 오늘과 나머지 날은 받는다 */
	@Test
	void failureOfOneDayDoesNotStopOtherDays() {
		when(client.fetchRates(SUNDAY)).thenThrow(new ApiException(ErrorCode.EXTERNAL_API_FAILED, "HTTP 500"));
		when(client.fetchRates(TODAY)).thenReturn(RATES);
		when(client.fetchRates(SATURDAY)).thenReturn(RATES);

		assertThat(collector.fillMissingDays(3)).isEqualTo(6);
	}

	@Test
	void skipsDaysWithAllCurrencies() {
		when(rates.countByRateDate(any())).thenReturn((long) Currency.values().length);

		assertThat(collector.fillMissingDays(3)).isZero();

		verify(client, never()).fetchRates(any());
	}

	/** 한 통화만 빠진 날도 다시 받는다 */
	@Test
	void refetchesDayMissingOneCurrency() {
		when(rates.countByRateDate(TODAY)).thenReturn(2L);
		when(client.fetchRates(TODAY)).thenReturn(RATES);

		collector.fillMissingDays(1);

		verify(client).fetchRates(TODAY);
	}

	/** 고시가 없던 지난 날(주말)은 다음 실행에 다시 부르지 않고, 오늘은 고시 전일 수 있어 다시 부른다 */
	@Test
	void remembersPastDaysWithoutRatesButNotToday() {
		collector.fillMissingDays(3);
		collector.fillMissingDays(3);

		verify(client, times(1)).fetchRates(SATURDAY);
		verify(client, times(1)).fetchRates(SUNDAY);
		verify(client, times(2)).fetchRates(TODAY);
	}

	@Test
	void savesNewRatesWithJpyPerYen() {
		when(client.fetchRates(TODAY)).thenReturn(RATES);

		assertThat(collector.fillMissingDays(1)).isEqualTo(3);

		ArgumentCaptor<ExchangeRate> saved = ArgumentCaptor.forClass(ExchangeRate.class);
		verify(rates, times(3)).save(saved.capture());
		assertThat(saved.getAllValues())
				.extracting(ExchangeRate::getCurrency, ExchangeRate::getRateDate)
				.containsExactlyInAnyOrder(
						org.assertj.core.groups.Tuple.tuple(Currency.USD, TODAY),
						org.assertj.core.groups.Tuple.tuple(Currency.JPY, TODAY),
						org.assertj.core.groups.Tuple.tuple(Currency.EUR, TODAY));
		assertThat(saved.getAllValues())
				.filteredOn(rate -> rate.getCurrency() == Currency.JPY)
				.singleElement()
				.satisfies(rate -> assertThat(rate.getKrwPerUnit()).isEqualByComparingTo("9.0512"));
	}

	@Test
	void updatesExistingRate() {
		ExchangeRate existing = ExchangeRate.of(TODAY, Currency.USD, new BigDecimal("1300"), Instant.EPOCH);
		when(rates.findByRateDateAndCurrency(TODAY, Currency.USD)).thenReturn(Optional.of(existing));
		when(client.fetchRates(TODAY)).thenReturn(RATES);

		collector.fillMissingDays(1);

		assertThat(existing.getKrwPerUnit()).isEqualByComparingTo("1398.5");
		assertThat(existing.getFetchedAt()).isEqualTo(clock.instant());
		verify(rates).save(existing);
	}

	/** 한 통화 저장이 실패해도 나머지는 저장한다 */
	@Test
	void saveFailureOfOneCurrencyKeepsOthers() {
		when(client.fetchRates(TODAY)).thenReturn(RATES);
		doThrow(new RuntimeException("db")).when(rates).save(org.mockito.ArgumentMatchers.argThat(
				rate -> rate != null && rate.getCurrency() == Currency.EUR));

		assertThat(collector.fillMissingDays(1)).isEqualTo(2);
	}

	@Test
	void collectSwallowsFetchFailure() {
		when(client.fetchRates(TODAY)).thenThrow(new ApiException(ErrorCode.EXTERNAL_API_FAILED, "timeout"));

		assertThat(collector.collect(TODAY)).isZero();
	}

	@Test
	void doesNothingWithoutKey() {
		when(client.isConfigured()).thenReturn(false);

		collector.collectScheduled();

		assertThat(collector.collect(TODAY)).isZero();
		verify(client, never()).fetchRates(any());
	}

	/** 채우는 일수가 0이어도 스케줄은 오늘을 받는다 */
	@Test
	void scheduledRunFetchesTodayEvenWithZeroBackfillDays() {
		collector = collector(0);

		collector.collectScheduled();

		verify(client).fetchRates(TODAY);
		verify(client, never()).fetchRates(SUNDAY);
	}

	@Test
	void checkRatesReportsMissingAndStaleCurrencies() {
		when(rates.findLatest(eq(Currency.USD), eq(TODAY), any())).thenReturn(List.of(rate(FRIDAY, Currency.USD)));
		when(rates.findLatest(eq(Currency.EUR), eq(TODAY), any()))
				.thenReturn(List.of(rate(TODAY.minusDays(8), Currency.EUR)));

		assertThat(collector.checkRates()).containsExactlyInAnyOrder(Currency.JPY, Currency.EUR);
	}

	@Test
	void checkRatesIsEmptyWhenAllFresh() {
		for (Currency currency : Currency.values()) {
			when(rates.findLatest(eq(currency), eq(TODAY), any())).thenReturn(List.of(rate(FRIDAY, currency)));
		}

		assertThat(collector.checkRates()).isEmpty();
	}

	private ExchangeRateCollector collector(int backfillDays) {
		return new ExchangeRateCollector(client, rates, new ExchangeProperties("0 30 11-17 * * *", backfillDays, 7), clock);
	}

	private static ExchangeRate rate(LocalDate date, Currency currency) {
		return ExchangeRate.of(date, currency, BigDecimal.TEN, Instant.EPOCH);
	}
}
