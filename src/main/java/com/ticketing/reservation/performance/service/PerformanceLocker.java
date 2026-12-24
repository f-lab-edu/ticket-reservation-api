package com.ticketing.reservation.performance.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PerformanceLocker {

  private static final Logger log = LoggerFactory.getLogger(PerformanceLocker.class);

  private final PerformanceRepository performanceRepository;
  private final OverdueReservationExpirer overdueReservationExpirer;
  private final Clock clock;

  public PerformanceLocker(
      PerformanceRepository performanceRepository,
      OverdueReservationExpirer overdueReservationExpirer,
      Clock clock) {
    this.performanceRepository = performanceRepository;
    this.overdueReservationExpirer = overdueReservationExpirer;
    this.clock = clock;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public Performance lockAndExpireOverdue(Long performanceId) {
    return expireOverdue(
        lock(performanceId, () -> performanceRepository.findByIdForUpdate(performanceId)));
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public Performance lockShared(Long performanceId) {
    return lock(performanceId, () -> performanceRepository.findByIdForShare(performanceId));
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void expireOverdueSkipLocked(Long performanceId) {
    overdueReservationExpirer.expireOverdueSkipLocked(performanceId, now());
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public <T> T lockSharedAndExpireOverdue(
      Long performanceId, Function<Performance, T> lockBeforeExpiry) {
    return lockSharedThenExpireOverdue(performanceId, lockBeforeExpiry);
  }

  private <T> T lockSharedThenExpireOverdue(
      Long performanceId, Function<Performance, T> lockBeforeExpiry) {
    Performance performance =
        lock(performanceId, () -> performanceRepository.findByIdForShare(performanceId));
    T locked = lockBeforeExpiry.apply(performance);
    overdueReservationExpirer.expireOverdueSkipLocked(performanceId, now());
    return locked;
  }

  private Performance expireOverdue(Performance performance) {
    Long performanceId = performance.getId();
    try {
      overdueReservationExpirer.expireOverdue(performanceId, now());
    } catch (PessimisticLockingFailureException e) {
      log.warn("Failed to acquire overdue reservation locks: performanceId={}", performanceId, e);
      throw new BusinessException(ErrorCode.STOCK_BUSY);
    }
    return performance;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public boolean tryLockAndExpireOverdueBatch(Long performanceId) {
    return performanceRepository
        .findIdForShareSkipLocked(performanceId)
        .map(id -> overdueReservationExpirer.expireOverdueBatch(id, now()))
        .orElse(false);
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }

  private Performance lock(Long performanceId, Supplier<Optional<Performance>> finder) {
    try {
      return finder.get().orElseThrow(() -> new BusinessException(ErrorCode.PERFORMANCE_NOT_FOUND));
    } catch (PessimisticLockingFailureException e) {
      log.warn("Failed to acquire performance lock: performanceId={}", performanceId, e);
      throw new BusinessException(ErrorCode.STOCK_BUSY);
    }
  }
}
