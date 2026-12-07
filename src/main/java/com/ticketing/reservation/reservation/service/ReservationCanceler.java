package com.ticketing.reservation.reservation.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.error.RejectedRequestException;
import com.ticketing.reservation.performance.domain.PerformanceStock;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.service.PerformanceStockLocker;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ReservationCanceler {

  private static final Logger log = LoggerFactory.getLogger(ReservationCanceler.class);

  private final ReservationRepository reservationRepository;
  private final PerformanceRepository performanceRepository;
  private final PerformanceStockLocker stockLocker;
  private final PaymentCanceler paymentCanceler;
  private final Clock clock;

  public ReservationCanceler(
      ReservationRepository reservationRepository,
      PerformanceRepository performanceRepository,
      PerformanceStockLocker stockLocker,
      PaymentCanceler paymentCanceler,
      Clock clock) {
    this.reservationRepository = reservationRepository;
    this.performanceRepository = performanceRepository;
    this.stockLocker = stockLocker;
    this.paymentCanceler = paymentCanceler;
    this.clock = clock;
  }

  @Transactional(noRollbackFor = RejectedRequestException.class)
  public CancellationResult cancel(Long memberId, Long reservationId) {
    Long performanceId =
        reservationRepository
            .findPerformanceIdByIdAndMemberId(reservationId, memberId)
            .orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));
    PerformanceStock stock = stockLocker.lockAndExpireOverdue(performanceId);
    Reservation reservation = lockReservation(reservationId);
    ReservationStatus previous = reservation.getStatus();
    LocalDateTime performanceAt =
        performanceRepository.findById(performanceId).orElseThrow().getPerformanceAt();
    LocalDateTime now = now();
    reservation.cancel(now, performanceAt);
    stock.release(reservation.getQuantity());
    Optional<Long> paymentIdToCancel =
        previous == ReservationStatus.CONFIRMED
            ? Optional.of(paymentCanceler.markCancelRequested(reservationId, now))
            : Optional.empty();
    return new CancellationResult(reservation, paymentIdToCancel);
  }

  private Reservation lockReservation(Long reservationId) {
    try {
      return reservationRepository.findByIdForUpdate(reservationId).orElseThrow();
    } catch (PessimisticLockingFailureException e) {
      log.warn("Failed to acquire reservation lock: reservationId={}", reservationId, e);
      throw new BusinessException(ErrorCode.STOCK_BUSY);
    }
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }

  public record CancellationResult(Reservation reservation, Optional<Long> paymentIdToCancel) {}
}
