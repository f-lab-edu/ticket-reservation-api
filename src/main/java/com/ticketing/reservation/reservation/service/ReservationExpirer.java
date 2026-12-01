package com.ticketing.reservation.reservation.service;

import com.ticketing.reservation.performance.domain.PerformanceStock;
import com.ticketing.reservation.performance.service.OverdueReservationExpirer;
import com.ticketing.reservation.reservation.config.ReservationExpiryProperties;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.LocalDateTime;
import java.util.List;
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
  private final int batchSize;

  public ReservationExpirer(
      ReservationRepository reservationRepository, ReservationExpiryProperties properties) {
    this.reservationRepository = reservationRepository;
    this.batchSize = properties.batchSize();
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public void expireOverdue(PerformanceStock stock, LocalDateTime now) {
    long afterId = 0L;
    List<Long> overdueIds;
    do {
      overdueIds = findOverdueIds(stock, now, afterId);
      expire(stock, overdueIds, now);
      if (!overdueIds.isEmpty()) {
        afterId = overdueIds.getLast();
      }
    } while (overdueIds.size() == batchSize);
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean expireOverdueBatch(PerformanceStock stock, LocalDateTime now) {
    List<Long> overdueIds = findOverdueIds(stock, now, 0L);
    expire(stock, overdueIds, now);
    return overdueIds.size() == batchSize;
  }

  private List<Long> findOverdueIds(PerformanceStock stock, LocalDateTime now, long afterId) {
    return reservationRepository.findOverdueIds(
        stock.getPerformanceId(), now, afterId, Limit.of(batchSize));
  }

  private void expire(PerformanceStock stock, List<Long> overdueIds, LocalDateTime now) {
    if (overdueIds.isEmpty()) {
      return;
    }
    List<Reservation> overdue = reservationRepository.findOverdueByIdsForUpdate(overdueIds, now);
    if (overdue.isEmpty()) {
      return;
    }
    overdue.forEach(reservation -> reservation.expire(now));
    int quantity = overdue.stream().mapToInt(Reservation::getQuantity).sum();
    stock.release(quantity);
    log.info(
        "Expired overdue reservations: performanceId={}, count={}, quantity={}",
        stock.getPerformanceId(),
        overdue.size(),
        quantity);
  }
}
