package com.ticketing.reservation.performance.service;

import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.repository.TicketCounterRepository;
import com.ticketing.reservation.performance.repository.TicketRepository;
import java.time.Duration;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
class TicketRecounter {

  private final PerformanceRepository performanceRepository;
  private final TicketRepository ticketRepository;
  private final TicketCounterRepository counter;

  TicketRecounter(
      PerformanceRepository performanceRepository,
      TicketRepository ticketRepository,
      TicketCounterRepository counter) {
    this.performanceRepository = performanceRepository;
    this.ticketRepository = ticketRepository;
    this.counter = counter;
  }

  @Transactional
  public int recount(Long performanceId, Duration ttl) {
    performanceRepository.findByIdForUpdate(performanceId);
    int free = ticketRepository.countFree(performanceId);
    counter.save(performanceId, free, ttl);
    return free;
  }

  @Transactional
  public boolean refresh(Long performanceId) {
    performanceRepository.findByIdForUpdate(performanceId);
    return counter.replace(performanceId, ticketRepository.countFree(performanceId));
  }
}
