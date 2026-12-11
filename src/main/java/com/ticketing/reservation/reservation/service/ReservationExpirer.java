package com.ticketing.reservation.reservation.service;

import com.ticketing.reservation.performance.service.OverdueReservationExpirer;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.reservation.config.ReservationExpiryProperties;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.BiFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ReservationExpirer implements OverdueReservationExpirer {

  private static final Logger log = LoggerFactory.getLogger(ReservationExpirer.class);

  private final ReservationRepository reservationRepository;
  private final PerformanceTickets tickets;
  private final int batchSize;

  public ReservationExpirer(
      ReservationRepository reservationRepository,
      PerformanceTickets tickets,
      ReservationExpiryProperties properties) {
    this.reservationRepository = reservationRepository;
    this.tickets = tickets;
    this.batchSize = properties.batchSize();
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void expireOverdue(Long performanceId, LocalDateTime now) {
    expireAll(performanceId, now, reservationRepository::findOverdueByIdsForUpdate);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void expireOverdueSkipLocked(Long performanceId, LocalDateTime now) {
    expireAll(performanceId, now, reservationRepository::findOverdueByIdsForUpdateSkipLocked);
  }

  private void expireAll(
      Long performanceId,
      LocalDateTime now,
      BiFunction<List<Long>, LocalDateTime, List<Reservation>> lockOverdue) {
    long afterId = 0L;
    List<Long> reservationIds;
    do {
      reservationIds = findOverdueReservationIds(performanceId, now, afterId);
      if (!reservationIds.isEmpty()) {
        expire(performanceId, lockOverdue.apply(reservationIds, now), now);
        afterId = reservationIds.getLast();
      }
    } while (reservationIds.size() == batchSize);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean expireOverdueBatch(Long performanceId, LocalDateTime now) {
    List<Long> reservationIds = findOverdueReservationIds(performanceId, now, 0L);
    if (reservationIds.isEmpty()) {
      return false;
    }
    List<Reservation> overdue =
        reservationRepository.findOverdueByIdsForUpdateSkipLocked(reservationIds, now);
    expire(performanceId, overdue, now);
    return reservationIds.size() == batchSize && !overdue.isEmpty();
  }

  private List<Long> findOverdueReservationIds(
      Long performanceId, LocalDateTime now, long afterId) {
    return reservationRepository.findOverdueIds(performanceId, now, afterId, Limit.of(batchSize));
  }

  private void expire(Long performanceId, List<Reservation> overdue, LocalDateTime now) {
    if (overdue.isEmpty()) {
      return;
    }
    overdue.forEach(reservation -> reservation.expire(now));
    int quantity = overdue.stream().mapToInt(Reservation::getQuantity).sum();
    tickets.release(performanceId, overdue.stream().map(Reservation::getId).toList(), quantity);
    log.info(
        "Expired overdue reservations: performanceId={}, count={}, quantity={}",
        performanceId,
        overdue.size(),
        quantity);
  }
}
