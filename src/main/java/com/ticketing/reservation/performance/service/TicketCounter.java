package com.ticketing.reservation.performance.service;

import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.repository.TicketCounterRepository;
import com.ticketing.reservation.performance.repository.TicketCounterRepository.LockResult;
import com.ticketing.reservation.performance.repository.TicketRepository;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
public class TicketCounter {

  private static final Logger log = LoggerFactory.getLogger(TicketCounter.class);

  private static final Duration TTL = Duration.ofMinutes(10);
  private static final Duration TTL_JITTER = Duration.ofMinutes(1);
  // 다시 조회하는 동안 만료되지 않도록 공연 락 대기(커넥션 기본 innodb_lock_wait_timeout 3초)보다 길게 설정
  private static final Duration RECOUNT_LOCK_TTL = Duration.ofSeconds(5);
  private static final Duration WAIT = Duration.ofMillis(200);
  private static final Duration POLL_INTERVAL = Duration.ofMillis(20);

  private final TicketCounterRepository counter;
  private final TicketRecounter recounter;
  private final TicketRepository ticketRepository;
  private final PerformanceRepository performanceRepository;
  private final Set<Long> pendingDeletes = ConcurrentHashMap.newKeySet();
  private final AtomicBoolean refreshAllPending = new AtomicBoolean();

  TicketCounter(
      TicketCounterRepository counter,
      TicketRecounter recounter,
      TicketRepository ticketRepository,
      PerformanceRepository performanceRepository) {
    this.counter = counter;
    this.recounter = recounter;
    this.ticketRepository = ticketRepository;
    this.performanceRepository = performanceRepository;
  }

  public Optional<Integer> findRemaining(Long performanceId) {
    Integer cached = counter.remaining(List.of(performanceId)).get(performanceId);
    if (cached != null) {
      return Optional.of(cached);
    }
    if (!performanceRepository.existsById(performanceId)) {
      return Optional.empty();
    }
    return Optional.of(loadRemaining(performanceId));
  }

  public Map<Long, Integer> remainingOf(List<Long> performanceIds) {
    Map<Long, Integer> remaining = counter.remaining(performanceIds);
    List<Long> counterMisses =
        performanceIds.stream().filter(id -> !remaining.containsKey(id)).toList();
    if (counterMisses.isEmpty()) {
      return remaining;
    }
    counterMisses.forEach(id -> remaining.put(id, 0));
    ticketRepository
        .countFreeByPerformanceIds(counterMisses)
        .forEach(
            count ->
                remaining.put(count.getPerformanceId(), Math.toIntExact(count.getFreeCount())));
    return remaining;
  }

  void totalChanged(Long performanceId, int from, int to) {
    if (from != to) {
      addBeforeCommit(performanceId, to - from);
    }
  }

  void taken(Long performanceId, int quantity) {
    addBeforeCommit(performanceId, -quantity);
  }

  void released(Long performanceId, int quantity) {
    addBeforeCommit(performanceId, quantity);
  }

  private static Duration ttl() {
    return TTL.minusMillis(ThreadLocalRandom.current().nextLong(TTL_JITTER.toMillis()));
  }

  private int loadRemaining(Long performanceId) {
    String token = UUID.randomUUID().toString();
    LockResult lock = counter.tryLock(performanceId, token, RECOUNT_LOCK_TTL);
    if (lock == LockResult.ACQUIRED) {
      try {
        return recounter.recount(performanceId, ttl());
      } catch (PessimisticLockingFailureException e) {
        log.warn("Failed to lock performance for recount: performanceId={}", performanceId, e);
        return ticketRepository.countFree(performanceId);
      } finally {
        counter.unlock(performanceId, token);
      }
    }
    if (lock == LockResult.BUSY) {
      Integer counted = waitForRecount(performanceId);
      if (counted != null) {
        return counted;
      }
    }
    return ticketRepository.countFree(performanceId);
  }

  private Integer waitForRecount(Long performanceId) {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (System.nanoTime() < deadline) {
      try {
        Thread.sleep(POLL_INTERVAL);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return null;
      }
      Integer counted = counter.remaining(List.of(performanceId)).get(performanceId);
      if (counted != null) {
        return counted;
      }
    }
    return null;
  }

  @EventListener(ApplicationReadyEvent.class)
  public void refreshAllOrRetryLater() {
    try {
      if (!refreshAll()) {
        refreshAllPending.set(true);
      }
    } catch (RuntimeException e) {
      log.warn("Failed to refresh ticket counters", e);
      refreshAllPending.set(true);
    }
  }

  private boolean refreshAll() {
    Optional<Set<Long>> performanceIds = counter.cachedPerformanceIds();
    if (performanceIds.isEmpty()) {
      return false;
    }
    for (Long performanceId : performanceIds.get()) {
      if (!refresh(performanceId)) {
        return false;
      }
    }
    return true;
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  public void retryRefreshAll() {
    if (refreshAllPending.getAndSet(false)) {
      refreshAllOrRetryLater();
    }
  }

  private boolean refresh(Long performanceId) {
    String token = UUID.randomUUID().toString();
    LockResult lock = counter.tryLock(performanceId, token, RECOUNT_LOCK_TTL);
    if (lock == LockResult.BUSY) {
      return true;
    }
    if (lock == LockResult.UNAVAILABLE) {
      return false;
    }
    try {
      return recounter.refresh(performanceId);
    } catch (DataAccessException e) {
      log.warn("Failed to refresh ticket counter: performanceId={}", performanceId, e);
      return false;
    } finally {
      counter.unlock(performanceId, token);
    }
  }

  @Scheduled(fixedDelay = 1, timeUnit = TimeUnit.SECONDS)
  public void retryPendingDeletes() {
    for (Long performanceId : List.copyOf(pendingDeletes)) {
      pendingDeletes.remove(performanceId);
      deleteOrRetryLater(performanceId);
    }
  }

  private void addBeforeCommit(Long performanceId, int quantity) {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          private boolean added;

          @Override
          public void beforeCommit(boolean readOnly) {
            if (!counter.add(performanceId, quantity)) {
              deleteOrRetryLater(performanceId);
            }
            added = true;
          }

          @Override
          public void afterCompletion(int status) {
            if (added && status != STATUS_COMMITTED) {
              deleteOrRetryLater(performanceId);
            }
          }
        });
  }

  private void deleteOrRetryLater(Long performanceId) {
    if (!counter.delete(performanceId)) {
      pendingDeletes.add(performanceId);
    }
  }
}
