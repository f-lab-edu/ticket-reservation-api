package com.ticketing.reservation.integration.performance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.willAnswer;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.web.IfMatch;
import com.ticketing.reservation.integration.TestcontainersConfiguration;
import com.ticketing.reservation.member.domain.Member;
import com.ticketing.reservation.member.repository.MemberRepository;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.repository.TicketRepository;
import com.ticketing.reservation.performance.service.PerformanceService;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import com.ticketing.reservation.reservation.service.ReservationService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class TicketTest {

  @Autowired private PerformanceService performanceService;
  @Autowired private ReservationService reservationService;
  @Autowired private PerformanceRepository performanceRepository;
  @Autowired private TicketRepository ticketRepository;
  @MockitoSpyBean private PerformanceTickets tickets;
  @Autowired private ReservationRepository reservationRepository;
  @Autowired private MemberRepository memberRepository;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private Clock clock;
  @Autowired private TransactionTemplate transactionTemplate;

  private Long memberId;
  private LocalDateTime now;

  @BeforeEach
  void setUp() {
    memberId = memberRepository.save(Member.create("member@example.com", "{bcrypt}hash")).getId();
    now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
  }

  @AfterEach
  void tearDown() {
    ticketRepository.deleteAllInBatch();
    reservationRepository.deleteAllInBatch();
    performanceRepository.deleteAllInBatch();
    memberRepository.deleteAllInBatch();
  }

  @Test
  @DisplayName("공연을 등록하면 총 판매 수량만큼 빈 티켓을 만든다")
  void createsTicketsOnRegister() {
    // when
    Performance performance = performanceService.register(upcomingInfo(), 100);

    // then
    assertThat(freeTickets(performance)).isEqualTo(100);
  }

  @ParameterizedTest
  @ValueSource(ints = {150, 50})
  @DisplayName("총 판매 수량을 변경하면 빈 티켓 수도 동일하게 변경한다")
  void changesTicketsWithTotalQuantity(int totalQuantity) {
    // given
    Performance performance = performanceService.register(upcomingInfo(), 100);

    // when
    performanceService.update(
        performance.getId(),
        upcomingInfo(),
        totalQuantity,
        IfMatch.parse(IfMatch.eTagOf(performance.getVersion())));

    // then
    assertThat(freeTickets(performance)).isEqualTo(totalQuantity);
  }

  @Test
  @DisplayName("예약하면 예약 수량만큼 티켓을 배정한다")
  void assignsTicketsOnReserve() {
    // given
    Performance performance = saveOnSale(100);

    // when
    Reservation reservation = reservationService.reserve(memberId, performance.getId(), 3);

    // then
    assertThat(ticketsOf(reservation)).isEqualTo(3);
    assertThat(freeTickets(performance)).isEqualTo(97);
  }

  @Test
  @DisplayName("예약을 취소하면 배정했던 티켓을 돌려놓는다")
  void releasesTicketsOnCancel() {
    // given
    Performance performance = saveOnSale(100);
    Reservation reservation = reservationService.reserve(memberId, performance.getId(), 3);

    // when
    reservationService.cancel(memberId, reservation.getId());

    // then
    assertThat(ticketsOf(reservation)).isZero();
    assertThat(freeTickets(performance)).isEqualTo(100);
  }

  @Test
  @DisplayName("예약이 만료되면 배정했던 티켓을 돌려놓는다")
  void releasesTicketsOnExpire() {
    // given
    Performance performance = saveOnSale(100);
    Reservation reservation = saveOverdue(performance, 3);

    // when
    reservationService.expireOverdueBatch(performance.getId());

    // then
    assertThat(ticketsOf(reservation)).isZero();
    assertThat(freeTickets(performance)).isEqualTo(100);
  }

  @Test
  @DisplayName("매진된 공연의 예약이 빈 티켓을 찾는 동안 넥스트 키 락이나 갭 락을 걸지 않는다")
  void doesNotLockTicketGapsWhileSoldOutPerformanceIsSearched() throws Exception {
    // given
    Performance soldOut = saveOnSale(1);
    reservationService.reserve(memberId, soldOut.getId(), 1);
    CountDownLatch searched = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    willAnswer(
            invocation -> {
              try {
                return invocation.callRealMethod();
              } finally {
                searched.countDown();
                release.await(10, TimeUnit.SECONDS);
              }
            })
        .given(tickets)
        .take(eq(soldOut.getId()), anyInt());

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<Throwable> rejected =
          executor.submit(
              () -> catchThrowable(() -> reservationService.reserve(memberId, soldOut.getId(), 1)));
      searched.await(10, TimeUnit.SECONDS);

      // when
      Integer gapLocks = countTicketGapLocks();
      release.countDown();
      rejected.get(10, TimeUnit.SECONDS);

      // then
      assertThat(gapLocks).isZero();
    }
  }

  @Test
  @DisplayName("다른 예약이 확보 중인 티켓은 빼고 잔여 수량을 응답한다")
  void excludesTicketsTakenByOtherReservationFromRemainingQuantity() throws Exception {
    // given
    Performance performance = saveOnSale(4);
    CountDownLatch taken = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    willAnswer(
            invocation -> {
              try {
                return invocation.callRealMethod();
              } finally {
                taken.countDown();
                release.await(10, TimeUnit.SECONDS);
              }
            })
        .given(tickets)
        .take(performance.getId(), 3);

    try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
      Future<?> first =
          executor.submit(() -> reservationService.reserve(memberId, performance.getId(), 3));
      taken.await(10, TimeUnit.SECONDS);

      // when
      Throwable thrown =
          catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 2));
      release.countDown();
      first.get(10, TimeUnit.SECONDS);

      // then
      assertThat(thrown)
          .isInstanceOfSatisfying(
              BusinessException.class,
              e -> {
                assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INSUFFICIENT_STOCK);
                assertThat(e.getProperties()).containsEntry("remainingQuantity", 1);
              });
    }
  }

  @Test
  @DisplayName("총 판매 수량을 줄이는 동안 넥스트 키 락이나 갭 락을 걸지 않는다")
  void doesNotLockTicketGapsWhileTotalIsDecreased() {
    // given
    Performance performance = saveOnSale(2);

    // when
    Integer gapLocks =
        transactionTemplate.execute(
            status -> {
              tickets.changeTotal(performance.getId(), 2, 1);
              return countTicketGapLocks();
            });

    // then
    assertThat(gapLocks).isZero();
  }

  private Integer countTicketGapLocks() {
    return jdbcTemplate.queryForObject(
        """
        select count(*) from performance_schema.data_locks
        where object_name = 'ticket' and lock_type = 'RECORD'
          and lock_mode not like '%REC_NOT_GAP%'
        """,
        Integer.class);
  }

  private PerformanceInfo upcomingInfo() {
    return new PerformanceInfo(
        "공연", "공연장", now.plusDays(10), 50_000, now.plusDays(1), now.plusDays(9));
  }

  private Performance saveOnSale(int totalQuantity) {
    Performance performance =
        performanceRepository.save(
            Performance.create(
                new PerformanceInfo(
                    "공연", "공연장", now.plusDays(2), 50_000, now.minusDays(1), now.plusDays(1)),
                totalQuantity,
                now.minusDays(2)));
    ticketRepository.create(performance.getId(), totalQuantity);
    return performance;
  }

  private Reservation saveOverdue(Performance performance, int quantity) {
    Reservation saved =
        reservationRepository.save(
            Reservation.create(memberId, performance, quantity, now.minusMinutes(11)));
    tickets.assign(saved.getId(), tickets.take(performance.getId(), quantity));
    return saved;
  }

  private int freeTickets(Performance performance) {
    return ticketRepository.countFree(performance.getId());
  }

  private Integer ticketsOf(Reservation reservation) {
    return jdbcTemplate.queryForObject(
        "select count(*) from ticket where reservation_id = ?", Integer.class, reservation.getId());
  }
}
