package com.ticketing.reservation.integration.performance;

import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runBlockedByOtherTransactionLock;
import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runConcurrently;
import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runWhileOtherTransactionHoldsLock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.reset;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.web.IfMatch;
import com.ticketing.reservation.integration.TestcontainersConfiguration;
import com.ticketing.reservation.member.domain.Member;
import com.ticketing.reservation.member.repository.MemberRepository;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.performance.domain.PerformanceSummary;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.repository.TicketRepository;
import com.ticketing.reservation.performance.service.PerformanceService;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.performance.service.TicketCounter;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import com.ticketing.reservation.reservation.service.ReservationService;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class TicketCounterTest {

  @Autowired private ReservationService reservationService;
  @Autowired private PerformanceService performanceService;
  @MockitoSpyBean private PerformanceRepository performanceRepository;
  @Autowired private TicketRepository ticketRepository;
  @Autowired private PerformanceTickets tickets;
  @Autowired private TicketCounter ticketCounter;
  @Autowired private ReservationRepository reservationRepository;
  @Autowired private MemberRepository memberRepository;
  @MockitoSpyBean private StringRedisTemplate redisTemplate;
  @Autowired private Clock clock;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbcTemplate;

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
  @DisplayName("Redis에 잔여 수량이 없으면 DB에서 조회하여 캐싱한다")
  void countsRemainingFromDbWhenMissing() {
    // given
    Performance performance = saveOnSale(10);
    reservationService.reserve(memberId, performance.getId(), 3);

    // when
    int remaining = performanceService.getRemainingQuantity(performance.getId());

    // then
    assertThat(remaining).isEqualTo(7);
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("7");
  }

  @Test
  @DisplayName("Redis에 잔여 수량이 있으면 캐시 값을 반환한다")
  void returnsCachedRemaining() {
    // given
    Performance performance = saveOnSale(10);
    saveCounter(performance, "4", Duration.ofMinutes(5));

    // when
    int remaining = performanceService.getRemainingQuantity(performance.getId());

    // then
    assertThat(remaining).isEqualTo(4);
  }

  @Test
  @DisplayName("Redis를 쓸 수 없으면 DB에서 잔여 수량을 조회한다")
  void countsRemainingFromDbWhenRedisUnavailable() {
    // given
    Performance performance = saveOnSale(10);
    reservationService.reserve(memberId, performance.getId(), 3);
    willThrow(new RedisConnectionFailureException("Redis 연결 실패"))
        .given(redisTemplate)
        .opsForValue();

    // when
    int remaining = performanceService.getRemainingQuantity(performance.getId());

    // then
    assertThat(remaining).isEqualTo(7);
  }

  @Test
  @DisplayName("빈 티켓이 없으면 잔여 수량은 0이다")
  void countsZeroWhenNoFreeTicket() {
    // given
    Performance performance = saveOnSale(1);
    reservationService.reserve(memberId, performance.getId(), 1);

    // when
    int remaining = performanceService.getRemainingQuantity(performance.getId());

    // then
    assertThat(remaining).isZero();
  }

  @Test
  @DisplayName("잔여 수량 캐시는 9~10분 사이에 만료된다")
  void expiresCounterWithinTenMinutes() {
    // given
    Performance performance = saveOnSale(10);

    // when
    performanceService.getRemainingQuantity(performance.getId());

    // then
    assertThat(redisTemplate.getExpire(counterKey(performance), TimeUnit.MILLISECONDS))
        .isBetween(540_000L, 600_000L);
  }

  @Test
  @DisplayName("공연 목록에서 Redis에 잔여 수량이 있는 공연은 캐시 값을 반환한다")
  void returnsCachedRemainingInList() {
    // given
    Performance performance = saveOnSale(10);
    saveCounter(performance, "4", Duration.ofMinutes(5));

    // when
    List<PerformanceSummary> performances = performanceService.getPerformances(false);

    // then
    assertThat(performances)
        .singleElement()
        .extracting(PerformanceSummary::remainingQuantity)
        .isEqualTo(4);
  }

  @Test
  @DisplayName("판매 중 공연 목록에서 빈 티켓이 있어도 잔여 수량이 0으로 조회되면 제외한다")
  void excludesZeroRemainingFromAvailableList() {
    // given
    Performance performance = saveOnSale(10);
    saveCounter(performance, "0", Duration.ofMinutes(5));

    // when
    List<PerformanceSummary> performances = performanceService.getPerformances(true);

    // then
    assertThat(performances).isEmpty();
  }

  @Test
  @DisplayName("공연 목록에서 Redis에 잔여 수량이 없는 공연은 DB에서 조회한다")
  void countsRemainingInListFromDbWhenMissing() {
    // given
    Performance performance = saveOnSale(10);
    reservationService.reserve(memberId, performance.getId(), 3);

    // when
    List<PerformanceSummary> performances = performanceService.getPerformances(false);

    // then
    assertThat(performances)
        .singleElement()
        .extracting(PerformanceSummary::remainingQuantity)
        .isEqualTo(7);
  }

  @Test
  @DisplayName("공연 목록에서 Redis에 잔여 수량이 없고 빈 티켓도 없는 공연의 잔여 수량은 0이다")
  void countsZeroInListWhenMissingAndNoFreeTicket() {
    // given
    Performance performance = saveOnSale(1);
    reservationService.reserve(memberId, performance.getId(), 1);

    // when
    List<PerformanceSummary> performances = performanceService.getPerformances(false);

    // then
    assertThat(performances)
        .singleElement()
        .extracting(PerformanceSummary::remainingQuantity)
        .isEqualTo(0);
  }

  @Test
  @DisplayName("예약 결과를 잔여 수량 캐시에 반영한다")
  void reflectsReserveInRemainingQuantity() {
    // given
    Performance performance = saveOnSale(10);
    performanceService.getRemainingQuantity(performance.getId());

    // when
    reservationService.reserve(memberId, performance.getId(), 3);

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("7");
  }

  @Test
  @DisplayName("취소 결과를 잔여 수량 캐시에 반영한다")
  void reflectsCancelInRemainingQuantity() {
    // given
    Performance performance = saveOnSale(10);
    Reservation reservation = reservationService.reserve(memberId, performance.getId(), 3);
    performanceService.getRemainingQuantity(performance.getId());

    // when
    reservationService.cancel(memberId, reservation.getId());

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("10");
  }

  @Test
  @DisplayName("총 판매 수량 변경을 잔여 수량 캐시에 반영한다")
  void reflectsTotalChangeInRemainingQuantity() {
    // given
    Performance performance = saveOnSale(10);
    performanceService.getRemainingQuantity(performance.getId());

    // when
    performanceService.update(
        performance.getId(),
        infoOf(performance),
        15,
        IfMatch.parse(IfMatch.eTagOf(performance.getVersion())));

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("15");
  }

  @Test
  @DisplayName("만료된 예약 수량을 잔여 수량 캐시에 반영한다")
  void reflectsExpiryInRemainingQuantity() {
    // given
    Performance performance = saveOnSale(10);
    performanceService.getRemainingQuantity(performance.getId());
    saveOverdue(performance, 3);

    // when
    reservationService.expireOverdueBatch(performance.getId());

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("10");
  }

  @Test
  @DisplayName("진행 중인 예약이 커밋된 후 잔여 수량을 재집계한다")
  void recountsAfterInFlightReservationCommits() throws Exception {
    // given
    Performance performance = saveOnSale(10);

    // when
    int remaining =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> reservationService.reserve(memberId, performance.getId(), 3),
            () -> performanceService.getRemainingQuantity(performance.getId()));

    // then
    assertThat(remaining).isEqualTo(7);
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("7");
  }

  @Test
  @DisplayName("재집계 중 공연 락을 얻지 못하면 DB에서 조회한 잔여 수량을 반환하고 캐싱하지 않는다")
  void countsFromDbWithoutCachingWhenRecountLockTimesOut() throws Exception {
    // given
    Performance performance = saveOnSale(10);
    reservationService.reserve(memberId, performance.getId(), 3);

    // when
    int remaining =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () -> performanceRepository.findByIdForUpdate(performance.getId()),
            () -> performanceService.getRemainingQuantity(performance.getId()));

    // then
    assertThat(remaining).isEqualTo(7);
    assertThat(redisTemplate.hasKey(counterKey(performance))).isFalse();
  }

  @Test
  @DisplayName("예약·취소·만료와 잔여 수량 조회가 동시에 일어나도 잔여 수량은 빈 티켓 수와 같다")
  void keepsRemainingEqualToFreeTicketsWhileRecounting() throws Exception {
    // given
    Performance performance = saveOnSale(100);
    Long performanceId = performance.getId();
    List<Reservation> toCancel =
        IntStream.range(0, 5)
            .mapToObj(i -> reservationService.reserve(memberId, performanceId, 1))
            .toList();
    IntStream.range(0, 5).forEach(i -> saveOverdue(performance, 1));

    List<Callable<Object>> tasks = new ArrayList<>();
    IntStream.range(0, 10)
        .forEach(i -> tasks.add(() -> reservationService.reserve(memberId, performanceId, 1)));
    toCancel.forEach(r -> tasks.add(() -> reservationService.cancel(memberId, r.getId())));
    tasks.add(() -> reservationService.expireOverdueBatch(performanceId));
    IntStream.range(0, 3)
        .forEach(i -> tasks.add(() -> performanceService.getRemainingQuantity(performanceId)));

    // when
    runConcurrently(tasks);

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance)))
        .isEqualTo(String.valueOf(tickets.countFreeTickets(performanceId)));
  }

  @Test
  @DisplayName("예약·취소·총 판매 수량 변경이 동시에 일어나도 잔여 수량 캐시는 빈 티켓 수와 같다")
  void keepsCounterEqualToFreeTicketsUnderConcurrentChanges() throws Exception {
    // given
    Performance performance = saveOnSale(100);
    Long performanceId = performance.getId();
    List<Reservation> toCancel =
        IntStream.range(0, 5)
            .mapToObj(i -> reservationService.reserve(memberId, performanceId, 1))
            .toList();
    performanceService.getRemainingQuantity(performanceId);

    List<Callable<Object>> tasks = new ArrayList<>();
    IntStream.range(0, 10)
        .forEach(i -> tasks.add(() -> reservationService.reserve(memberId, performanceId, 1)));
    toCancel.forEach(r -> tasks.add(() -> reservationService.cancel(memberId, r.getId())));
    tasks.add(() -> changeTotal(performanceId, 110));

    // when
    runConcurrently(tasks);

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance)))
        .isEqualTo(String.valueOf(tickets.countFreeTickets(performanceId)));
  }

  @Test
  @DisplayName("캐시 반영 후 트랜잭션이 롤백되면 잔여 수량 캐시를 삭제한다")
  void deletesCounterWhenCommitFailsAfterReflecting() {
    // given
    Performance performance = saveOnSale(10);
    performanceService.getRemainingQuantity(performance.getId());

    // when
    reserveAndFailCommit(performance, 3);

    // then
    assertThat(redisTemplate.hasKey(counterKey(performance))).isFalse();
  }

  @Test
  @DisplayName("잔여 수량 캐시 반영에 실패하면 캐시를 삭제한다")
  void deletesCounterWhenReflectingFails() {
    // given
    Performance performance = saveOnSale(10);
    performanceService.getRemainingQuantity(performance.getId());
    assertThat(redisTemplate.hasKey(counterKey(performance))).isTrue();
    willThrow(new RedisConnectionFailureException("Redis 연결 실패"))
        .given(redisTemplate)
        .execute(any(RedisScript.class), anyList(), any());

    // when
    reservationService.reserve(memberId, performance.getId(), 3);

    // then
    assertThat(redisTemplate.hasKey(counterKey(performance))).isFalse();
  }

  @Test
  @DisplayName("잔여 수량 캐시 삭제에 실패하면 재시도한다")
  void deletesCounterLaterWhenDeleteFails() {
    // given
    Performance performance = saveOnSale(10);
    performanceService.getRemainingQuantity(performance.getId());
    willThrow(new RedisConnectionFailureException("Redis 연결 실패"))
        .willCallRealMethod()
        .given(redisTemplate)
        .delete(counterKey(performance));
    reserveAndFailCommit(performance, 3);
    assertThat(redisTemplate.hasKey(counterKey(performance))).isTrue();

    // when
    ticketCounter.retryPendingDeletes();

    // then
    assertThat(redisTemplate.hasKey(counterKey(performance))).isFalse();
  }

  @Test
  @DisplayName("애플리케이션 시작 시 잔여 수량 캐시를 재집계한다")
  void refreshesCountersOnStartup() {
    // given
    Performance performance = saveOnSale(10);
    saveCounter(performance, "4", Duration.ofMinutes(5));

    // when
    ticketCounter.refreshAllOrRetryLater();

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("10");
  }

  @Test
  @DisplayName("애플리케이션 시작 시 재집계해도 캐시 TTL을 유지한다")
  void keepsTtlWhenRefreshingOnStartup() {
    // given
    Performance performance = saveOnSale(10);
    saveCounter(performance, "4", Duration.ofMinutes(5));

    // when
    ticketCounter.refreshAllOrRetryLater();

    // then
    assertThat(redisTemplate.getExpire(counterKey(performance), TimeUnit.MILLISECONDS))
        .isBetween(290_000L, 300_000L);
  }

  @Test
  @DisplayName("애플리케이션 시작 시 잔여 수량 캐시가 없는 공연은 캐시를 만들지 않는다")
  void skipsUncachedPerformanceOnStartup() {
    // given
    Performance performance = saveOnSale(10);

    // when
    ticketCounter.refreshAllOrRetryLater();

    // then
    assertThat(redisTemplate.hasKey(counterKey(performance))).isFalse();
  }

  @Test
  @DisplayName("애플리케이션 시작 시 Redis 조회에 실패하면 잔여 수량 캐시 재집계를 재시도한다")
  void refreshesCountersLaterWhenStartupRefreshFails() {
    // given
    Performance performance = saveOnSale(10);
    saveCounter(performance, "4", Duration.ofMinutes(5));
    willThrow(new RedisConnectionFailureException("Redis 연결 실패"))
        .willCallRealMethod()
        .given(redisTemplate)
        .scan(any(ScanOptions.class));
    ticketCounter.refreshAllOrRetryLater();
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("4");

    // when
    ticketCounter.retryRefreshAll();

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("10");
  }

  @Test
  @DisplayName("잔여 수량 캐시 재집계 재시도 중 DB 예외가 발생하면 다시 재시도한다")
  void refreshesCountersLaterWhenRetryFailsOnDb() {
    // given
    Performance performance = saveOnSale(10);
    saveCounter(performance, "4", Duration.ofMinutes(5));
    willThrow(new QueryTimeoutException("쿼리 타임아웃"))
        .given(performanceRepository)
        .findByIdForUpdate(performance.getId());
    ticketCounter.refreshAllOrRetryLater();
    ticketCounter.retryRefreshAll();
    reset(performanceRepository);
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("4");

    // when
    ticketCounter.retryRefreshAll();

    // then
    assertThat(redisTemplate.opsForValue().get(counterKey(performance))).isEqualTo("10");
  }

  @Test
  @DisplayName("존재하지 않는 공연의 잔여 수량 조회를 거부한다")
  void rejectsRemainingOfUnknownPerformance() {
    // when
    Throwable thrown = catchThrowable(() -> performanceService.getRemainingQuantity(-1L));

    // then
    assertThat(thrown)
        .isInstanceOfSatisfying(
            BusinessException.class,
            e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.PERFORMANCE_NOT_FOUND));
  }

  private Performance changeTotal(Long performanceId, int totalQuantity) {
    Performance current = performanceRepository.findById(performanceId).orElseThrow();
    return performanceService.update(
        performanceId,
        infoOf(current),
        totalQuantity,
        IfMatch.parse(IfMatch.eTagOf(current.getVersion())));
  }

  private void reserveAndFailCommit(Performance performance, int quantity) {
    catchThrowable(
        () ->
            new TransactionTemplate(transactionManager)
                .executeWithoutResult(
                    status -> {
                      reservationService.reserve(memberId, performance.getId(), quantity);
                      failCommit();
                    }));
  }

  private static void failCommit() {
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronization() {
          @Override
          public void beforeCommit(boolean readOnly) {
            throw new IllegalStateException("커밋 실패");
          }
        });
  }

  private void saveCounter(Performance performance, String remaining, Duration ttl) {
    redisTemplate.opsForValue().set(counterKey(performance), remaining, ttl);
  }

  private static String counterKey(Performance performance) {
    return "ticket:remaining:" + performance.getId();
  }

  private PerformanceInfo infoOf(Performance performance) {
    return new PerformanceInfo(
        performance.getTitle(),
        performance.getVenue(),
        performance.getPerformanceAt(),
        performance.getPrice(),
        performance.getSalePeriod().saleStartAt(),
        performance.getSalePeriod().saleEndAt());
  }

  private void saveOverdue(Performance performance, int quantity) {
    Reservation saved =
        reservationRepository.save(
            Reservation.create(memberId, performance, quantity, now.minusMinutes(11)));
    tickets.assign(saved.getId(), tickets.take(performance.getId(), quantity));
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
}
