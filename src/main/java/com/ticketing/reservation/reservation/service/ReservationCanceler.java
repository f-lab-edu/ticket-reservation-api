package com.ticketing.reservation.reservation.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.error.RejectedRequestException;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.service.PerformanceLocker;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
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
  private final PerformanceLocker performanceLocker;
  private final PerformanceTickets tickets;
  private final PaymentCanceler paymentCanceler;
  private final Clock clock;

  public ReservationCanceler(
      ReservationRepository reservationRepository,
      PerformanceLocker performanceLocker,
      PerformanceTickets tickets,
      PaymentCanceler paymentCanceler,
      Clock clock) {
    this.reservationRepository = reservationRepository;
    this.performanceLocker = performanceLocker;
    this.tickets = tickets;
    this.paymentCanceler = paymentCanceler;
    this.clock = clock;
  }

  @Transactional(noRollbackFor = RejectedRequestException.class)
  public CancellationResult cancel(Long memberId, Long reservationId) {
    Long performanceId =
        reservationRepository
            .findPerformanceIdByIdAndMemberId(reservationId, memberId)
            .orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));
    Locked locked =
        performanceLocker.lockSharedAndExpireOverdue(
            performanceId, performance -> new Locked(performance, lockReservation(reservationId)));
    Reservation reservation = locked.reservation();
    ReservationStatus previous = reservation.getStatus();
    LocalDateTime now = now();
    reservation.cancel(now, locked.performance().getPerformanceAt());
    tickets.release(performanceId, List.of(reservationId), reservation.getQuantity());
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

  private record Locked(Performance performance, Reservation reservation) {}

  public record CancellationResult(Reservation reservation, Optional<Long> paymentIdToCancel) {}
}
