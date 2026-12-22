package com.tukorea.gdgoc.koready.domain.exchange.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tukorea.gdgoc.koready.domain.exchange.entity.Currency;
import com.tukorea.gdgoc.koready.domain.exchange.entity.ExchangeRate;
import com.tukorea.gdgoc.koready.domain.exchange.repository.ExchangeRateRepository;
import com.tukorea.gdgoc.koready.global.dto.DisplayCurrency;
import com.tukorea.gdgoc.koready.global.dto.Money;
import com.tukorea.gdgoc.koready.global.exception.ApiException;
import com.tukorea.gdgoc.koready.global.exception.ErrorCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 원화 ↔ 표시 통화 환산. 외화인데 환율이 없으면 503은 명세대로의 동작이라 그대로 둔다.
 */
class ExchangeServiceTest {

	private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
	private static final LocalDate TODAY = LocalDate.of(2026, 12, 21);
	private static final LocalDate FRIDAY = TODAY.minusDays(3);

	private final ExchangeRateRepository rates = mock(ExchangeRateRepository.class);
	private final Clock clock = Clock.fixed(TODAY.atTime(9, 0).atZone(SEOUL).toInstant(), SEOUL);
	private final ExchangeService service = new ExchangeService(rates, clock);

	@BeforeEach
	void setUp() {
		when(rates.findLatest(any(), any(), any())).thenReturn(List.of());
	}

	@Test
	void krwNeedsNoRate() {
		assertThat(service.krwPerUnit(DisplayCurrency.KRW)).isEqualByComparingTo("1");
		assertThat(service.findKrwPerUnit(DisplayCurrency.KRW)).contains(BigDecimal.ONE);
		assertThat(service.fromKrw(12345, DisplayCurrency.KRW)).isEqualTo(Money.krw(12345));
		assertThat(service.toKrw(Money.krw(5000))).isEqualTo(5000);
		verifyNoInteractions(rates);
	}

	/** 고시 전·주말에는 오늘 이전 가장 최근 고시일 환율을 쓴다 */
	@Test
	void usesLatestRateOnOrBeforeToday() {
		stub(Currency.USD, "1400");

		ExchangeService.Rate rate = service.rate(DisplayCurrency.USD);

		assertThat(rate.krwPerUnit()).isEqualByComparingTo("1400");
		assertThat(rate.rateDate()).isEqualTo(FRIDAY);
	}

	@Test
	void foreignCurrencyWithoutRateIs503() {
		assertThatThrownBy(() -> service.fromKrw(10000, DisplayCurrency.USD))
				.isInstanceOfSatisfying(ApiException.class,
						e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EXCHANGE_RATE_UNAVAILABLE));
		assertThatThrownBy(() -> service.rate(DisplayCurrency.JPY))
				.isInstanceOfSatisfying(ApiException.class,
						e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EXCHANGE_RATE_UNAVAILABLE));
		assertThatThrownBy(() -> service.toKrw(new Money(BigDecimal.TEN, DisplayCurrency.EUR)))
				.isInstanceOfSatisfying(ApiException.class,
						e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EXCHANGE_RATE_UNAVAILABLE));
	}

	/** 여행 목록처럼 환율이 없어도 응답해야 하는 곳은 비어 있는 값을 받는다 */
	@Test
	void findKrwPerUnitIsEmptyWithoutRate() {
		assertThat(service.findKrwPerUnit(DisplayCurrency.USD)).isEmpty();
	}

	@Test
	void fromKrwRoundsToCurrencyScale() {
		stub(Currency.USD, "1398.5");
		stub(Currency.JPY, "9.0512");

		assertThat(service.fromKrw(10000, DisplayCurrency.USD))
				.isEqualTo(new Money(new BigDecimal("7.15"), DisplayCurrency.USD));
		assertThat(service.fromKrw(10000, DisplayCurrency.JPY))
				.isEqualTo(new Money(new BigDecimal("1105"), DisplayCurrency.JPY));
	}

	@Test
	void toKrwRoundsHalfUp() {
		stub(Currency.USD, "1398.5");

		assertThat(service.toKrw(new Money(new BigDecimal("10.01"), DisplayCurrency.USD))).isEqualTo(13999);
	}

	private void stub(Currency currency, String krwPerUnit) {
		when(rates.findLatest(eq(currency), eq(TODAY), any()))
				.thenReturn(List.of(ExchangeRate.of(FRIDAY, currency, new BigDecimal(krwPerUnit), Instant.EPOCH)));
	}
}
