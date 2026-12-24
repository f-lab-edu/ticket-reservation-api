package com.ticketing.reservation.reservation.service;

import com.ticketing.reservation.global.error.RejectedRequestException;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.service.PerformanceLocker;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ReservationCreator {

  private final ReservationRepository reservationRepository;
  private final PerformanceLocker performanceLocker;
  private final PerformanceTickets tickets;
  private final Clock clock;

  public ReservationCreator(
      ReservationRepository reservationRepository,
      PerformanceLocker performanceLocker,
      PerformanceTickets tickets,
      Clock clock) {
    this.reservationRepository = reservationRepository;
    this.performanceLocker = performanceLocker;
    this.tickets = tickets;
    this.clock = clock;
  }

  @Transactional(noRollbackFor = RejectedRequestException.class)
  public Optional<Reservation> createOrExpireOverdue(
      Long memberId, Long performanceId, int quantity) {
    Performance performance = performanceLocker.lockShared(performanceId);
    if (hasOverdue(performanceId)) {
      performanceLocker.expireOverdueSkipLocked(performanceId);
      return Optional.empty();
    }
    return Optional.of(save(memberId, performance, quantity));
  }

  @Transactional(noRollbackFor = RejectedRequestException.class)
  public Reservation create(Long memberId, Long performanceId, int quantity) {
    return save(memberId, performanceLocker.lockShared(performanceId), quantity);
  }

  private boolean hasOverdue(Long performanceId) {
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    return !reservationRepository.findOverdueIds(performanceId, now, 0L, Limit.of(1)).isEmpty();
  }

  private Reservation save(Long memberId, Performance performance, int quantity) {
    Reservation reservation =
        Reservation.create(memberId, performance, quantity, LocalDateTime.now(clock));
    List<Long> ticketIds = tickets.take(performance.getId(), quantity);
    Reservation saved = reservationRepository.save(reservation);
    tickets.assign(saved.getId(), ticketIds);
    return saved;
  }
}
