package com.ticketing.reservation.performance.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.error.RejectedRequestException;
import com.ticketing.reservation.global.web.IfMatch;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.performance.domain.PerformanceSummary;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PerformanceService {

  private final PerformanceRepository performanceRepository;
  private final PerformanceLocker performanceLocker;
  private final PerformanceTickets tickets;
  private final TicketCounter ticketCounter;
  private final Clock clock;

  public PerformanceService(
      PerformanceRepository performanceRepository,
      PerformanceLocker performanceLocker,
      PerformanceTickets tickets,
      TicketCounter ticketCounter,
      Clock clock) {
    this.performanceRepository = performanceRepository;
    this.performanceLocker = performanceLocker;
    this.tickets = tickets;
    this.ticketCounter = ticketCounter;
    this.clock = clock;
  }

  @Transactional
  public Performance register(PerformanceInfo info, int totalQuantity) {
    Performance performance =
        performanceRepository.save(
            Performance.create(info, totalQuantity, LocalDateTime.now(clock)));
    tickets.create(performance.getId(), totalQuantity);
    return performance;
  }

  @Transactional(noRollbackFor = RejectedRequestException.class)
  public Performance update(
      Long performanceId, PerformanceInfo info, int totalQuantity, IfMatch ifMatch) {
    Performance performance = performanceLocker.lockAndExpireOverdue(performanceId);
    if (!ifMatch.matches(performance.getVersion())) {
      throw new RejectedRequestException(ErrorCode.PERFORMANCE_MODIFIED);
    }
    int previousTotal = performance.getTotalQuantity();
    int reservedQuantity = previousTotal - tickets.countFreeTickets(performanceId);
    performance.update(
        performance.validateUpdate(
            info, totalQuantity, reservedQuantity, LocalDateTime.now(clock)));
    tickets.changeTotal(performanceId, previousTotal, totalQuantity);
    return performance;
  }

  @Transactional(readOnly = true)
  public Performance getPerformance(Long performanceId) {
    return findPerformance(performanceId);
  }

  public int getRemainingQuantity(Long performanceId) {
    return ticketCounter
        .findRemaining(performanceId)
        .orElseThrow(() -> new BusinessException(ErrorCode.PERFORMANCE_NOT_FOUND));
  }

  public List<PerformanceSummary> getPerformances(boolean available) {
    List<Performance> performances = findPerformances(available);
    Map<Long, Integer> remaining =
        ticketCounter.remainingOf(performances.stream().map(Performance::getId).toList());
    return performances.stream()
        .map(performance -> new PerformanceSummary(performance, remaining.get(performance.getId())))
        .filter(summary -> !available || summary.remainingQuantity() > 0)
        .toList();
  }

  private Performance findPerformance(Long performanceId) {
    return performanceRepository
        .findById(performanceId)
        .orElseThrow(() -> new BusinessException(ErrorCode.PERFORMANCE_NOT_FOUND));
  }

  private List<Performance> findPerformances(boolean available) {
    return available
        ? performanceRepository.findAvailable(LocalDateTime.now(clock))
        : performanceRepository.findAllByOrderByPerformanceAtAscIdAsc();
  }
}
