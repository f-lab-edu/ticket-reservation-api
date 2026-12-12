package com.ticketing.reservation.payment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.reservation.domain.Reservation;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class PaymentTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);

  @Test
  @DisplayName("결제 시각은 마이크로초 단위로 자른다")
  void truncatesTimesToMicros() {
    // given
    LocalDateTime now = NOW.plusNanos(123_456_789);

    // when
    Payment payment = Payment.start(reservation(), now);
    payment.succeed(now.plusSeconds(1), now.plusSeconds(2));

    // then
    assertThat(payment.getRequestedAt()).isEqualTo(NOW.plusNanos(123_456_000));
    assertThat(payment.getApprovedAt()).isEqualTo(NOW.plusSeconds(1).plusNanos(123_456_000));
    assertThat(payment.getCompletedAt()).isEqualTo(NOW.plusSeconds(2).plusNanos(123_456_000));
  }

  private static Reservation reservation() {
    LocalDateTime performanceAt = NOW.plusDays(10);
    LocalDateTime saleStartAt = NOW.minusDays(1);
    Performance performance =
        Performance.create(
            new PerformanceInfo(
                "공연", "공연장", performanceAt, 50_000, saleStartAt, performanceAt.minusMinutes(1)),
            100,
            saleStartAt.minusDays(1));
    return Reservation.create(7L, performance, 1, NOW);
  }
}
