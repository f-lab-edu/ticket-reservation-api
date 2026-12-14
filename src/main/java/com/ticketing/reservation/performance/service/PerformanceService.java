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
  private final Clock clock;

  public PerformanceService(
      PerformanceRepository performanceRepository,
      PerformanceLocker performanceLocker,
      PerformanceTickets tickets,
      Clock clock) {
    this.performanceRepository = performanceRepository;
    this.performanceLocker = performanceLocker;
    this.tickets = tickets;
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

  @Transactional(readOnly = true)
  public int getRemainingQuantity(Long performanceId) {
    if (!performanceRepository.existsById(performanceId)) {
      throw new BusinessException(ErrorCode.PERFORMANCE_NOT_FOUND);
    }
    return tickets.countFreeTickets(performanceId);
  }

  @Transactional(readOnly = true)
  public List<PerformanceSummary> getPerformances(boolean available) {
    List<Performance> performances = findPerformances(available);
    Map<Long, Integer> remaining =
        tickets.countFreeTickets(performances.stream().map(Performance::getId).toList());
    return performances.stream()
        .map(
            performance ->
                new PerformanceSummary(performance, remaining.getOrDefault(performance.getId(), 0)))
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
