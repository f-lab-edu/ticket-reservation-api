package com.ticketing.reservation.reservation.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.error.RejectedRequestException;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.service.PerformanceLocker;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationDetail;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {

  private static final Logger log = LoggerFactory.getLogger(ReservationService.class);

  private final ReservationRepository reservationRepository;
  private final PerformanceRepository performanceRepository;
  private final PerformanceLocker performanceLocker;
  private final PerformanceTickets tickets;
  private final ReservationCanceler reservationCanceler;
  private final PaymentCanceler paymentCanceler;
  private final Clock clock;

  public ReservationService(
      ReservationRepository reservationRepository,
      PerformanceRepository performanceRepository,
      PerformanceLocker performanceLocker,
      PerformanceTickets tickets,
      ReservationCanceler reservationCanceler,
      PaymentCanceler paymentCanceler,
      Clock clock) {
    this.reservationRepository = reservationRepository;
    this.performanceRepository = performanceRepository;
    this.performanceLocker = performanceLocker;
    this.tickets = tickets;
    this.reservationCanceler = reservationCanceler;
    this.paymentCanceler = paymentCanceler;
    this.clock = clock;
  }

  @Transactional(noRollbackFor = RejectedRequestException.class)
  public Reservation reserve(Long memberId, Long performanceId, int quantity) {
    Performance performance = performanceLocker.lockSharedAndExpireOverdue(performanceId);
    Reservation reservation =
        Reservation.create(memberId, performance, quantity, LocalDateTime.now(clock));
    List<Long> ticketIds = tickets.take(performanceId, quantity);
    Reservation saved = reservationRepository.save(reservation);
    tickets.assign(saved.getId(), ticketIds);
    return saved;
  }

  public Reservation cancel(Long memberId, Long reservationId) {
    ReservationCanceler.CancellationResult result =
        reservationCanceler.cancel(memberId, reservationId);

    result.paymentIdToCancel().ifPresent(this::cancelPayment);
    return result.reservation();
  }

  @Transactional
  public boolean expireOverdueBatch(Long performanceId) {
    return performanceLocker.tryLockAndExpireOverdueBatch(performanceId);
  }

  @Transactional(readOnly = true)
  public List<ReservationDetail> getMyReservations(Long memberId, Set<ReservationStatus> statuses) {
    List<Reservation> all = reservationRepository.findAllByMemberIdOrderByIdDesc(memberId);
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    List<Reservation> reservations =
        statuses.isEmpty()
            ? all
            : all.stream().filter(r -> statuses.contains(r.statusAt(now))).toList();
    Set<Long> performanceIds =
        reservations.stream().map(Reservation::getPerformanceId).collect(Collectors.toSet());
    Map<Long, Performance> performances =
        performanceRepository.findAllById(performanceIds).stream()
            .collect(Collectors.toMap(Performance::getId, Function.identity()));
    return reservations.stream()
        .map(r -> toDetail(r, performances.get(r.getPerformanceId()), now))
        .toList();
  }

  @Transactional(readOnly = true)
  public ReservationDetail getMyReservation(Long memberId, Long reservationId) {
    Reservation reservation =
        reservationRepository
            .findByIdAndMemberId(reservationId, memberId)
            .orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    Performance performance =
        performanceRepository.findById(reservation.getPerformanceId()).orElseThrow();
    return toDetail(reservation, performance, now);
  }

  private void cancelPayment(Long paymentId) {
    try {
      paymentCanceler.cancel(paymentId);
    } catch (RuntimeException e) {
      log.error("Failed to cancel payment: paymentId={}", paymentId, e);
    }
  }

  private static ReservationDetail toDetail(
      Reservation reservation, Performance performance, LocalDateTime now) {
    return new ReservationDetail(reservation, performance, reservation.statusAt(now));
  }
}
