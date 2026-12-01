package com.ticketing.reservation.reservation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.performance.domain.PerformanceStock;
import com.ticketing.reservation.reservation.config.ReservationExpiryProperties;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Limit;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class ReservationExpirerTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);

  private static final int BATCH_SIZE = 2;

  @Mock private ReservationRepository reservationRepository;

  private ReservationExpirer reservationExpirer;

  @BeforeEach
  void setUp() {
    reservationExpirer =
        new ReservationExpirer(reservationRepository, new ReservationExpiryProperties(BATCH_SIZE));
  }

  @Test
  @DisplayName("만료 대상 예약을 모두 만료하고 해당 수량만큼 재고를 복구한다")
  void expiresOverdueAndReleasesExpiredQuantity() {
    // given
    Performance performance = performance();
    Reservation first = overdue(performance, 2);
    Reservation second = overdue(performance, 3);
    PerformanceStock stock = stockWithReserved(10);
    given(reservationRepository.findOverdueIds(1L, NOW, 0L, Limit.of(BATCH_SIZE)))
        .willReturn(List.of(10L, 11L));
    given(reservationRepository.findOverdueIds(1L, NOW, 11L, Limit.of(BATCH_SIZE)))
        .willReturn(List.of());
    given(reservationRepository.findOverdueByIdsForUpdate(List.of(10L, 11L), NOW))
        .willReturn(List.of(first, second));

    // when
    reservationExpirer.expireOverdue(stock, NOW);

    // then
    assertThat(first.getStatus()).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(second.getStatus()).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(stock.getReservedQuantity()).isEqualTo(5);
  }

  @Test
  @DisplayName("조회 결과가 배치 크기와 같으면 다음 배치가 있다")
  void reportsMoreWhenQueriedCountEqualsBatchSize() {
    // given
    Reservation first = overdue(performance(), 2);
    PerformanceStock stock = stockWithReserved(5);
    given(reservationRepository.findOverdueIds(1L, NOW, 0L, Limit.of(BATCH_SIZE)))
        .willReturn(List.of(10L, 11L));
    given(reservationRepository.findOverdueByIdsForUpdate(List.of(10L, 11L), NOW))
        .willReturn(List.of(first));

    // when
    boolean hasMore = reservationExpirer.expireOverdueBatch(stock, NOW);

    // then
    assertThat(hasMore).isTrue();
  }

  @Test
  @DisplayName("조회 결과가 배치 크기보다 작으면 다음 배치가 없다")
  void reportsNoMoreWhenQueriedCountBelowBatchSize() {
    // given
    Reservation first = overdue(performance(), 2);
    PerformanceStock stock = stockWithReserved(5);
    given(reservationRepository.findOverdueIds(1L, NOW, 0L, Limit.of(BATCH_SIZE)))
        .willReturn(List.of(10L));
    given(reservationRepository.findOverdueByIdsForUpdate(List.of(10L), NOW))
        .willReturn(List.of(first));

    // when
    boolean hasMore = reservationExpirer.expireOverdueBatch(stock, NOW);

    // then
    assertThat(hasMore).isFalse();
  }

  private static Performance performance() {
    LocalDateTime performanceAt = NOW.plusDays(10);
    LocalDateTime saleStartAt = NOW.minusDays(1);
    Performance performance =
        Performance.create(
            new PerformanceInfo(
                "공연", "공연장", performanceAt, 50_000, saleStartAt, performanceAt.minusMinutes(1)),
            saleStartAt.minusDays(1));
    ReflectionTestUtils.setField(performance, "id", 1L);
    return performance;
  }

  private static Reservation overdue(Performance performance, int quantity) {
    return Reservation.create(7L, performance, quantity, NOW.minusMinutes(11));
  }

  private static PerformanceStock stockWithReserved(int reservedQuantity) {
    PerformanceStock stock = PerformanceStock.create(1L, 100);
    stock.reserve(reservedQuantity);
    return stock;
  }
}
