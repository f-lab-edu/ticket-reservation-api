package com.ticketing.reservation.performance.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;

import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.error.RejectedRequestException;
import com.ticketing.reservation.performance.repository.TicketRepository;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class PerformanceTicketsTest {

  private static final Long PERFORMANCE_ID = 1L;

  @Mock private TicketRepository ticketRepository;

  private PerformanceTickets tickets;

  @BeforeEach
  void setUp() {
    tickets = new PerformanceTickets(ticketRepository, mock(TicketCounter.class));
  }

  @Test
  @DisplayName("필요한 수량을 확보하지 못하면 다음 후보에서 부족한 수량만큼 추가 확보한다")
  void locksOnlyShortfallFromNextCandidates() {
    // given
    List<Long> first = List.of(1L, 2L, 3L, 4L, 5L, 6L);
    List<Long> next = List.of(7L, 8L);
    given(ticketRepository.findFreeIdsAfter(eq(PERFORMANCE_ID), eq(0L), anyInt()))
        .willReturn(first);
    given(ticketRepository.lockFreeByIds(first, 5)).willReturn(List.of(1L, 2L, 3L, 4L));
    given(ticketRepository.findFreeIdsAfter(eq(PERFORMANCE_ID), eq(6L), anyInt())).willReturn(next);
    given(ticketRepository.lockFreeByIds(next, 1)).willReturn(List.of(7L));

    // when
    List<Long> taken = tickets.take(PERFORMANCE_ID, 5);

    // then
    assertThat(taken).containsExactly(1L, 2L, 3L, 4L, 7L);
  }

  @Test
  @DisplayName("요청 수량만큼 확보하지 못하면 확보한 수량을 잔여 수량으로 거절한다")
  void rejectsWithRemainingWhenCandidatesRunOut() {
    List<Long> candidates = List.of(1L, 2L, 3L);
    given(ticketRepository.findFreeIdsAfter(eq(PERFORMANCE_ID), eq(0L), anyInt()))
        .willReturn(candidates);
    given(ticketRepository.lockFreeByIds(candidates, 4)).willReturn(List.of(1L, 2L));
    given(ticketRepository.findFreeIdsAfter(eq(PERFORMANCE_ID), eq(3L), anyInt()))
        .willReturn(List.of());

    // when
    Throwable thrown = catchThrowable(() -> tickets.take(PERFORMANCE_ID, 4));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            RejectedRequestException.class,
            e -> {
              assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_STOCK);
              assertThat(e.getProperties()).containsEntry("remainingQuantity", 2);
            });
  }

  @Test
  @DisplayName("바뀐 티켓 행 수가 예상과 다르면 예외를 던진다")
  void throwsWhenChangedRowsDifferFromExpected() {
    // given
    List<Long> ticketIds = List.of(1L, 2L);
    given(ticketRepository.assign(10L, ticketIds)).willReturn(1);

    // when
    Throwable thrown = catchThrowable(() -> tickets.assign(10L, ticketIds));

    // then
    assertThat(thrown).isInstanceOf(IllegalStateException.class);
  }
}
