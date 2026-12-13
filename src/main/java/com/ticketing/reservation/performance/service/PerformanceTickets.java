package com.ticketing.reservation.performance.service;

import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.error.RejectedRequestException;
import com.ticketing.reservation.performance.repository.TicketRepository;
import com.ticketing.reservation.performance.repository.TicketRepository.FreeCount;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PerformanceTickets {

  private static final int CANDIDATE_BATCH_SIZE = 100;
  private static final int WRITE_BATCH_SIZE = 1000;

  private final TicketRepository ticketRepository;

  public PerformanceTickets(TicketRepository ticketRepository) {
    this.ticketRepository = ticketRepository;
  }

  @Transactional
  public void create(Long performanceId, int count) {
    insert(performanceId, count);
  }

  @Transactional
  public void changeTotal(Long performanceId, int from, int to) {
    if (to > from) {
      insert(performanceId, to - from);
    } else if (to < from) {
      List<Long> ids = lockFree(performanceId, from - to);
      expect(inBatches(ids, ticketRepository::delete), from - to, "delete", performanceId);
    }
  }

  @Transactional(noRollbackFor = RejectedRequestException.class)
  public List<Long> take(Long performanceId, int quantity) {
    List<Long> ids = lockFree(performanceId, quantity);
    if (ids.size() < quantity) {
      throw new RejectedRequestException(
          ErrorCode.INSUFFICIENT_STOCK, Map.of("remainingQuantity", ids.size()));
    }
    return ids;
  }

  @Transactional
  public void assign(Long reservationId, List<Long> ticketIds) {
    expect(
        inBatches(ticketIds, ids -> ticketRepository.assign(reservationId, ids)),
        ticketIds.size(),
        "assign",
        reservationId);
  }

  @Transactional(readOnly = true)
  public int countFreeTickets(Long performanceId) {
    return ticketRepository.countFree(performanceId);
  }

  @Transactional(readOnly = true)
  public Map<Long, Integer> countFreeTickets(Collection<Long> performanceIds) {
    return ticketRepository.countFreeByPerformanceIds(performanceIds).stream()
        .collect(
            Collectors.toMap(
                FreeCount::getPerformanceId, count -> Math.toIntExact(count.getFreeCount())));
  }

  @Transactional
  public void release(Long performanceId, Collection<Long> reservationIds, int quantity) {
    List<Long> ticketIds = ticketRepository.findIdsByReservationIds(performanceId, reservationIds);
    expect(
        inBatches(ticketIds, ids -> ticketRepository.release(ids, reservationIds)),
        quantity,
        "release",
        performanceId);
  }

  private static int inBatches(List<Long> ids, ToIntFunction<List<Long>> write) {
    int count = 0;
    for (int from = 0; from < ids.size(); from += WRITE_BATCH_SIZE) {
      count += write.applyAsInt(ids.subList(from, Math.min(from + WRITE_BATCH_SIZE, ids.size())));
    }
    return count;
  }

  // 범위 FOR UPDATE는 넥스트 키 락으로 이웃 공연과 맞닿은 갭까지 잠그므로, 잠그지 않고 후보를 읽은 뒤 기본 키로(레코드 락만) 잠근다.
  private List<Long> lockFree(Long performanceId, int count) {
    List<Long> locked = new ArrayList<>();
    long afterId = 0;
    while (locked.size() < count) {
      List<Long> candidates =
          ticketRepository.findFreeIdsAfter(performanceId, afterId, CANDIDATE_BATCH_SIZE);
      if (candidates.isEmpty()) {
        break;
      }
      locked.addAll(ticketRepository.lockFreeByIds(candidates, count - locked.size()));
      afterId = candidates.getLast();
    }
    return locked;
  }

  private void insert(Long performanceId, int count) {
    expect(ticketRepository.create(performanceId, count), count, "create", performanceId);
  }

  private static void expect(int actual, int expected, String action, Long id) {
    if (actual != expected) {
      throw new IllegalStateException(
          "티켓 행 수가 예상과 다릅니다: action="
              + action
              + ", id="
              + id
              + ", expected="
              + expected
              + ", actual="
              + actual);
    }
  }
}
