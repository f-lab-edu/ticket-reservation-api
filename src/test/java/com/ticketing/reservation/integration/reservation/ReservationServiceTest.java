package com.ticketing.reservation.integration.reservation;

import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runBlockedByOtherTransactionLock;
import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runConcurrently;
import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runWhileOtherTransactionHoldsLock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.params.provider.Arguments.arguments;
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
import com.ticketing.reservation.performance.service.OverdueReservationExpirer;
import com.ticketing.reservation.performance.service.PerformanceLocker;
import com.ticketing.reservation.performance.service.PerformanceService;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.reservation.config.ReservationExpiryProperties;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationDetail;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import com.ticketing.reservation.reservation.service.PaymentCanceler;
import com.ticketing.reservation.reservation.service.ReservationCanceler;
import com.ticketing.reservation.reservation.service.ReservationCreator;
import com.ticketing.reservation.reservation.service.ReservationExpirer;
import com.ticketing.reservation.reservation.service.ReservationExpiryScheduler;
import com.ticketing.reservation.reservation.service.ReservationService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReservationServiceTest {

  private static final Duration BULK_LOCK_LIMIT = Duration.ofSeconds(60);

  @Autowired private ReservationService reservationService;
  @Autowired private PerformanceService performanceService;
  @Autowired private ReservationRepository reservationRepository;
  @Autowired private PerformanceRepository performanceRepository;
  @Autowired private TicketRepository ticketRepository;
  @Autowired private PerformanceTickets tickets;
  @Autowired private MemberRepository memberRepository;
  @Autowired private PerformanceLocker performanceLocker;
  @Autowired private ReservationCanceler reservationCanceler;
  @MockitoSpyBean private ReservationCreator reservationCreator;
  @Autowired private PaymentCanceler paymentCanceler;
  @Autowired private OverdueReservationExpirer overdueReservationExpirer;
  @Autowired private ReservationExpiryScheduler expiryScheduler;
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
  @DisplayName("예약하면 결제 대기 예약을 저장하고 재고를 차감한다")
  void savesReservationAndDecreasesStock() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);

    // when
    Reservation reservation = reservationService.reserve(memberId, performance.getId(), 3);

    // then
    Reservation saved = reservationRepository.findById(reservation.getId()).orElseThrow();
    assertThat(saved.getMemberId()).isEqualTo(memberId);
    assertThat(saved.getPerformanceId()).isEqualTo(performance.getId());
    assertThat(saved.getQuantity()).isEqualTo(3);
    assertThat(saved.getUnitPrice()).isEqualTo(50_000);
    assertThat(saved.getTotalPrice()).isEqualTo(150_000L);
    assertThat(saved.getStatus()).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(saved.getReservedAt()).isEqualTo(reservation.getReservedAt());
    assertThat(saved.getPaymentDeadlineAt()).isEqualTo(reservation.getPaymentDeadlineAt());
    assertThat(remainingOf(performance)).isEqualTo(97);
  }

  @Test
  @DisplayName("잔여 수량보다 많이 예약하면 거절하고 예약을 저장하지 않는다")
  void rejectsOverRemaining() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 98);

    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 3));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.INSUFFICIENT_STOCK));
    assertThat(remainingOf(performance)).isEqualTo(2);
    assertThat(reservationRepository.count()).isZero();
  }

  @Test
  @DisplayName("판매 기간이 아니면서 재고도 부족하면 판매 기간 오류를 먼저 반환한다")
  void rejectsNotOnSaleBeforeStockCheck() {
    // given
    Performance performance = save(now.plusDays(1), now.plusDays(2), 100, 100);

    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 1));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.NOT_ON_SALE));
    assertThat(remainingOf(performance)).isZero();
    assertThat(reservationRepository.count()).isZero();
  }

  @Test
  @DisplayName("예약 신청 시 재고 락을 제한 시간 안에 획득하지 못하면 재고 혼잡 오류를 반환한다")
  void rejectsWhenStockLockTimesOut() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);

    // when
    Throwable thrown =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () -> performanceRepository.findByIdForUpdate(performance.getId()),
            () ->
                catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 1)));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.STOCK_BUSY));
    assertThat(remainingOf(performance)).isEqualTo(100);
    assertThat(reservationRepository.count()).isZero();
  }

  @Test
  @DisplayName("예약 신청은 다른 요청이 잠근 만료 대상 예약을 기다리지 않고 건너뛴다")
  void reserveSkipsOverdueReservationLockedByOthers() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation overdue = saveOverdue(performance, 1);

    // when
    Throwable thrown =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () -> reservationRepository.findByIdForUpdate(overdue.getId()),
            () ->
                catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 1)));

    // then
    assertThat(thrown).isNull();
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(remainingOf(performance)).isEqualTo(98);
  }

  @Test
  @DisplayName("공연 수정 시 재고 락을 제한 시간 안에 획득하지 못하면 재고 혼잡 오류를 반환한다")
  void rejectsUpdateWhenStockLockTimesOut() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);

    // when
    Throwable thrown =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () -> performanceRepository.findByIdForUpdate(performance.getId()),
            () ->
                catchThrowable(
                    () ->
                        performanceService.update(
                            performance.getId(),
                            infoOf(
                                performance, "수정된 공연", performance.getSalePeriod().saleStartAt()),
                            50,
                            IfMatch.parse(IfMatch.eTagOf(performance.getVersion())))));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.STOCK_BUSY));
    assertThat(performanceRepository.findById(performance.getId()).orElseThrow().getVersion())
        .isEqualTo(performance.getVersion());
    assertThat(totalQuantityOf(performance)).isEqualTo(100);
  }

  @Test
  @DisplayName("없는 공연은 예약할 수 없다")
  void rejectsMissingPerformance() {
    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.reserve(memberId, Long.MAX_VALUE, 1));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PERFORMANCE_NOT_FOUND));
  }

  @Test
  @DisplayName("동시에 예약해도 총 판매 수량을 초과하지 않는다")
  void doesNotOversellUnderConcurrentReservations() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 10, 0);

    // when
    List<Boolean> results =
        runConcurrently(
            50,
            () -> succeeded(() -> reservationService.reserve(memberId, performance.getId(), 1)));

    // then
    assertThat(results).filteredOn(Boolean::booleanValue).hasSize(10);
    assertThat(remainingOf(performance)).isZero();
    assertThat(reservationRepository.count()).isEqualTo(10);
  }

  @Test
  @DisplayName("가장 최근 예약이 결제 제한 시각을 지났어도 동시 예약은 모두 성공한다")
  void reservesConcurrentlyWhenLatestReservationsAreOverdue() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Stream.generate(() -> saveOverdue(performance, 1)).limit(5).toList();

    // when
    runConcurrently(20, () -> reservationService.reserve(memberId, performance.getId(), 1));

    // then
    assertThat(remainingOf(performance)).isEqualTo(80);
  }

  @Test
  @DisplayName("같은 공연에 처리 중인 예약이 있어도 다음 예약은 기다리지 않고 성공한다")
  void reservesSamePerformanceWithoutWaiting() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        () -> reservationService.reserve(memberId, performance.getId(), 1),
        () -> reservationService.reserve(memberId, performance.getId(), 1));

    // then
    assertThat(remainingOf(performance)).isEqualTo(98);
    assertThat(reservationRepository.count()).isEqualTo(2);
  }

  @Test
  @DisplayName("다른 공연의 예약이 처리 중이어도 예약할 수 있다")
  void reservesDifferentPerformancesConcurrently() throws Exception {
    // given
    Performance first = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Performance second = save(now.minusDays(1), now.plusDays(1), 100, 0);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        () -> reservationService.reserve(memberId, first.getId(), 1),
        () -> reservationService.reserve(memberId, second.getId(), 1));

    // then
    assertThat(reservationRepository.count()).isEqualTo(2);
  }

  @Test
  @DisplayName("다른 공연의 수정이 처리 중이어도 예약할 수 있다")
  void updatesAndReservesDifferentPerformancesConcurrently() throws Exception {
    // given
    Performance updated = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Performance reserved = save(now.minusDays(1), now.plusDays(1), 100, 0);
    saveOverdue(updated, 1);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        () -> update(updated),
        () -> reservationService.reserve(memberId, reserved.getId(), 1));

    // then
    assertThat(remainingOf(reserved)).isEqualTo(99);
  }

  @Test
  @DisplayName("다른 공연의 티켓을 대량 삭제하는 중에도 남은 티켓을 모두 예약할 수 있다")
  void reservesAllTicketsWhileOtherPerformanceTicketsAreDeleted() throws Exception {
    // given
    Performance decreased = save(now.minusDays(1), now.plusDays(1), 100_000, 0);
    Performance reserved = save(now.minusDays(1), now.plusDays(1), 1000, 0);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        BULK_LOCK_LIMIT,
        () ->
            performanceService.update(
                decreased.getId(),
                infoOf(decreased, "공연", decreased.getSalePeriod().saleStartAt()),
                1,
                IfMatch.parse(IfMatch.eTagOf(decreased.getVersion()))),
        () -> reservationService.reserve(memberId, reserved.getId(), 1000));

    // then
    assertThat(remainingOf(reserved)).isZero();
    assertThat(remainingOf(decreased)).isEqualTo(1);
  }

  @Test
  @DisplayName("다른 공연의 티켓을 대량 배정하는 중에도 남은 티켓을 모두 예약할 수 있다")
  void reservesAllTicketsWhileOtherPerformanceTicketsAreAssigned() throws Exception {
    // given
    Performance first = save(now.minusDays(1), now.plusDays(1), 100_000, 0);
    Performance second = save(now.minusDays(1), now.plusDays(1), 1000, 0);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        BULK_LOCK_LIMIT,
        () -> reservationService.reserve(memberId, first.getId(), 100_000),
        () -> reservationService.reserve(memberId, second.getId(), 1000));

    // then
    assertThat(remainingOf(first)).isZero();
    assertThat(remainingOf(second)).isZero();
  }

  @Test
  @DisplayName("다른 공연의 티켓을 대량 반환하는 중에도 남은 티켓을 모두 예약할 수 있다")
  void reservesAllTicketsWhileOtherPerformanceTicketsAreReleased() throws Exception {
    // given
    Performance canceled = save(now.minusDays(1), now.plusDays(1), 100_000, 0);
    Performance reserved = save(now.minusDays(1), now.plusDays(1), 1000, 0);
    Reservation reservation = reservationService.reserve(memberId, canceled.getId(), 100_000);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        BULK_LOCK_LIMIT,
        () -> reservationCanceler.cancel(memberId, reservation.getId()),
        () -> reservationService.reserve(memberId, reserved.getId(), 1000));

    // then
    assertThat(remainingOf(canceled)).isEqualTo(100_000);
    assertThat(remainingOf(reserved)).isZero();
  }

  @Test
  @DisplayName("다른 공연의 수정이 처리 중이어도 공연을 수정할 수 있다")
  void updatesDifferentPerformancesConcurrently() throws Exception {
    // given
    Performance first = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Performance second = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation firstOverdue = saveOverdue(first, 1);
    saveOverdue(second, 1);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager, () -> update(second), () -> update(first));

    // then
    assertThat(performanceRepository.findById(first.getId()).orElseThrow().getTitle())
        .isEqualTo("수정된 공연");
    assertThat(storedStatusOf(firstOverdue)).isEqualTo(ReservationStatus.EXPIRED);
  }

  @Test
  @DisplayName("다른 공연의 만료 처리가 진행 중이어도 예약할 수 있다")
  void expiresAndReservesDifferentPerformancesConcurrently() throws Exception {
    // given
    Performance expired = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Performance reserved = save(now.minusDays(1), now.plusDays(1), 100, 0);
    saveOverdue(expired, 1);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        () -> reservationService.expireOverdueBatch(expired.getId()),
        () -> reservationService.reserve(memberId, reserved.getId(), 1));

    // then
    assertThat(remainingOf(reserved)).isEqualTo(99);
  }

  @Test
  @DisplayName("다른 공연의 만료 처리가 진행 중이어도 공연을 수정할 수 있다")
  void expiresAndUpdatesDifferentPerformancesConcurrently() throws Exception {
    // given
    Performance updated = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Performance expired = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation updatedOverdue = saveOverdue(updated, 1);
    saveOverdue(expired, 1);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        () -> reservationService.expireOverdueBatch(expired.getId()),
        () -> update(updated));

    // then
    assertThat(performanceRepository.findById(updated.getId()).orElseThrow().getTitle())
        .isEqualTo("수정된 공연");
    assertThat(storedStatusOf(updatedOverdue)).isEqualTo(ReservationStatus.EXPIRED);
  }

  @Test
  @DisplayName("다른 공연의 만료 처리가 진행 중이어도 만료 처리할 수 있다")
  void expiresDifferentPerformancesConcurrently() throws Exception {
    // given
    Performance first = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Performance second = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation firstOverdue = saveOverdue(first, 1);
    saveOverdue(second, 1);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        () -> reservationService.expireOverdueBatch(second.getId()),
        () -> reservationService.expireOverdueBatch(first.getId()));

    // then
    assertThat(storedStatusOf(firstOverdue)).isEqualTo(ReservationStatus.EXPIRED);
  }

  @Test
  @DisplayName("수정 중인 공연을 예약하면 수정이 끝난 재고를 기준으로 판단한다")
  void reservesAgainstStockUpdatedByWaitedUpdate() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 80);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () ->
                performanceService.update(
                    performance.getId(),
                    infoOf(performance, "공연", performance.getSalePeriod().saleStartAt()),
                    80,
                    IfMatch.parse(IfMatch.eTagOf(performance.getVersion()))),
            () ->
                catchThrowable(
                    () -> reservationService.reserve(memberId, performance.getId(), 10)));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.INSUFFICIENT_STOCK));
    assertThat(remainingOf(performance)).isZero();
    assertThat(reservationRepository.count()).isZero();
  }

  @Test
  @DisplayName("예약 중인 공연을 수정하면 예약이 끝난 재고를 기준으로 판단한다")
  void updatesAgainstStockReservedByWaitedReservation() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 80);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> reservationService.reserve(memberId, performance.getId(), 10),
            () ->
                catchThrowable(
                    () ->
                        performanceService.update(
                            performance.getId(),
                            infoOf(performance, "공연", performance.getSalePeriod().saleStartAt()),
                            80,
                            IfMatch.parse(IfMatch.eTagOf(performance.getVersion())))));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.TOTAL_QUANTITY_BELOW_RESERVED));
    assertThat(totalQuantityOf(performance)).isEqualTo(100);
    assertThat(performanceService.getRemainingQuantity(performance.getId())).isEqualTo(10);
  }

  @Test
  @DisplayName("예약으로 재고가 변경된 후에도 기존 ETag로 공연 정보를 수정한다")
  void updatesWithExistingETagAfterReservation() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    IfMatch ifMatch = IfMatch.parse(IfMatch.eTagOf(performance.getVersion()));
    reservationService.reserve(memberId, performance.getId(), 3);

    // when
    performanceService.update(
        performance.getId(),
        infoOf(performance, "새 공연", performance.getSalePeriod().saleStartAt()),
        50,
        ifMatch);

    // then
    Performance saved = performanceRepository.findById(performance.getId()).orElseThrow();
    assertThat(saved.getTitle()).isEqualTo("새 공연");
    assertThat(saved.getVersion()).isEqualTo(performance.getVersion() + 1);
    assertThat(remainingOf(performance)).isEqualTo(47);
  }

  @ParameterizedTest(name = "{0}")
  @DisplayName("예약으로 재고가 변경된 후 기존 ETag로 수정하면 비즈니스 규칙 오류를 반환한다")
  @MethodSource("ruleViolationsAfterReservation")
  void returnsBusinessRuleErrorWithExistingETagAfterReservation(
      String situation, boolean changeSaleStart, int totalQuantity, ErrorCode expected) {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    IfMatch ifMatch = IfMatch.parse(IfMatch.eTagOf(performance.getVersion()));
    reservationService.reserve(memberId, performance.getId(), 3);
    LocalDateTime saleStartAt =
        changeSaleStart ? now.plusHours(1) : performance.getSalePeriod().saleStartAt();

    // when
    Throwable thrown =
        catchThrowable(
            () ->
                performanceService.update(
                    performance.getId(),
                    infoOf(performance, "공연", saleStartAt),
                    totalQuantity,
                    ifMatch));

    // then
    assertThat(thrown).satisfies(hasErrorCode(expected));
    assertThat(performanceRepository.findById(performance.getId()).orElseThrow().getVersion())
        .isEqualTo(performance.getVersion());
    assertThat(totalQuantityOf(performance)).isEqualTo(100);
  }

  static Stream<Arguments> ruleViolationsAfterReservation() {
    return Stream.of(
        arguments("예약보다 적은 총 수량 → 예약 수량 오류", false, 2, ErrorCode.TOTAL_QUANTITY_BELOW_RESERVED),
        arguments("판매 시작 일시 변경 → 일정 변경 불가 오류", true, 100, ErrorCode.SCHEDULE_CHANGE_NOT_ALLOWED));
  }

  @Test
  @DisplayName("판매 시작 일시 수정이 먼저 처리되면 동시에 요청된 첫 예약은 거절한다")
  void rejectsFirstReservationWaitingForSaleStartChange() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    LocalDateTime delayedSaleStartAt = now.plusHours(1);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> updateSaleStartAt(performance, delayedSaleStartAt),
            () ->
                catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 1)));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.NOT_ON_SALE));
    assertThat(
            performanceRepository
                .findById(performance.getId())
                .orElseThrow()
                .getSalePeriod()
                .saleStartAt())
        .isEqualTo(delayedSaleStartAt);
    assertThat(reservationRepository.count()).isZero();
  }

  @Test
  @DisplayName("첫 예약이 먼저 처리되면 동시에 요청된 판매 시작 일시 수정은 거절한다")
  void rejectsSaleStartChangeWaitingForFirstReservation() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> reservationService.reserve(memberId, performance.getId(), 1),
            () -> catchThrowable(() -> updateSaleStartAt(performance, now.plusHours(1))));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.SCHEDULE_CHANGE_NOT_ALLOWED));
    assertThat(
            performanceRepository
                .findById(performance.getId())
                .orElseThrow()
                .getSalePeriod()
                .saleStartAt())
        .isEqualTo(performance.getSalePeriod().saleStartAt());
    assertThat(reservationRepository.count()).isOne();
  }

  @Test
  @DisplayName("결제 제한 시각이 지난 예약 수량은 예약 신청 시 다시 판매한다")
  void resellsExpiredQuantityOnReserve() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 1, 0);
    Reservation expired = saveOverdue(performance, 1);

    // when
    Reservation reservation = reservationService.reserve(memberId, performance.getId(), 1);

    // then
    assertThat(storedStatusOf(expired)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(remainingOf(performance)).isZero();
  }

  @Test
  @DisplayName("예약 신청이 만료로 복구한 수량을 다른 예약이 먼저 차감해도 초과 판매하지 않는다")
  void doesNotOversellWhenOtherReservationTakesExpiredQuantityFirst() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 1, 0);
    Reservation overdue = saveOverdue(performance, 1);
    Long otherMemberId = otherMemberId();
    Reservation[] otherReservation = new Reservation[1];
    willAnswer(
            invocation -> {
              otherReservation[0] =
                  CompletableFuture.supplyAsync(
                          () -> reservationService.reserve(otherMemberId, performance.getId(), 1))
                      .get();
              return invocation.callRealMethod();
            })
        .given(reservationCreator)
        .create(memberId, performance.getId(), 1);

    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 1));

    // then
    assertThat(otherReservation[0]).isNotNull();
    assertThat(storedStatusOf(otherReservation[0])).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.INSUFFICIENT_STOCK));
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remainingOf(performance)).isZero();
    assertThat(reservationRepository.count()).isEqualTo(2);
  }

  @Test
  @DisplayName("잔여 수량 부족으로 거절돼도 처리했던 예약 만료는 유지된다")
  void keepsExpiryWhenRejectedForInsufficientStock() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 10, 8);
    Reservation overdue = saveOverdue(performance, 1);

    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 3));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.INSUFFICIENT_STOCK));
    assertThat(((BusinessException) thrown).getProperties()).containsEntry("remainingQuantity", 2);
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remainingOf(performance)).isEqualTo(2);
    assertThat(reservationRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("판매 기간이 아니어서 거절돼도 처리했던 예약 만료는 유지된다")
  void keepsExpiryWhenRejectedForNotOnSale() {
    // given
    Performance performance = save(now.minusDays(1), now.minusMinutes(5), 10, 8);
    Reservation overdue = saveOverdue(performance, 1);

    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.reserve(memberId, performance.getId(), 1));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.NOT_ON_SALE));
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remainingOf(performance)).isEqualTo(2);
    assertThat(reservationRepository.count()).isEqualTo(1);
  }

  @Test
  @DisplayName("공연 수정이 거절돼도 처리했던 예약 만료는 유지된다")
  void keepsExpiryWhenUpdateIsRejected() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 5);
    Reservation overdue = saveOverdue(performance, 3);

    // when
    Throwable thrown =
        catchThrowable(
            () ->
                performanceService.update(
                    performance.getId(),
                    infoOf(performance, "새 공연", performance.getSalePeriod().saleStartAt()),
                    4,
                    IfMatch.parse(IfMatch.eTagOf(performance.getVersion()))));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.TOTAL_QUANTITY_BELOW_RESERVED));
    assertThat(((BusinessException) thrown).getProperties()).containsEntry("reservedQuantity", 5);
    Performance stored = performanceRepository.findById(performance.getId()).orElseThrow();
    assertThat(stored.getTitle()).isEqualTo(performance.getTitle());
    assertThat(stored.getVersion()).isEqualTo(performance.getVersion());
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(reservedQuantityOf(performance)).isEqualTo(5);
  }

  @ParameterizedTest(name = "{0}")
  @DisplayName("만료된 예약은 공연 수정 시 예약 수량에 포함하지 않는다")
  @MethodSource("expiredReservationUpdateCases")
  void ignoresExpiredReservationsOnUpdate(
      String situation, boolean changeSaleStart, int totalQuantity) {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    saveOverdue(performance, 3);
    LocalDateTime saleStartAt =
        changeSaleStart ? now.plusHours(1) : performance.getSalePeriod().saleStartAt();

    // when
    performanceService.update(
        performance.getId(),
        infoOf(performance, "공연", saleStartAt),
        totalQuantity,
        IfMatch.parse(IfMatch.eTagOf(performance.getVersion())));

    // then
    Performance saved = performanceRepository.findById(performance.getId()).orElseThrow();
    assertThat(saved.getSalePeriod().saleStartAt()).isEqualTo(saleStartAt);
    assertThat(saved.getTotalQuantity()).isEqualTo(totalQuantity);
    assertThat(reservedQuantityOf(performance)).isZero();
  }

  static Stream<Arguments> expiredReservationUpdateCases() {
    return Stream.of(arguments("총 판매 수량 축소", false, 2), arguments("판매 시작 일시 변경", true, 100));
  }

  @Test
  @DisplayName("이미 만료된 예약은 스케줄러가 다시 만료하지 않는다")
  void schedulerSkipsAlreadyExpiredReservations() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 10, 0);
    Reservation overdue = saveOverdue(performance, 3);
    reservationService.reserve(memberId, performance.getId(), 1);

    // when
    expiryScheduler.expireOverdue();

    // then
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remainingOf(performance)).isEqualTo(9);
  }

  @Test
  @DisplayName("스케줄러는 결제 제한 시각이 지난 예약만 만료하고 재고를 복구한다")
  void schedulerExpiresOnlyOverdueReservations() {
    // given
    Performance first = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Performance second = save(now.minusDays(1), now.plusDays(1), 50, 0);
    Reservation reserved = reservationService.reserve(memberId, first.getId(), 1);
    Reservation overdueFirst = saveOverdue(first, 2);
    Reservation overdueSecond = saveOverdue(second, 3);

    // when
    expiryScheduler.expireOverdue();

    // then
    assertThat(storedStatusOf(reserved)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(storedStatusOf(overdueFirst)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(storedStatusOf(overdueSecond)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remainingOf(first)).isEqualTo(99);
    assertThat(remainingOf(second)).isEqualTo(50);
  }

  @Test
  @DisplayName("스케줄러는 다른 트랜잭션이 재고 락을 보유한 공연을 기다리지 않고 건너뛴다")
  void expireOverdueDoesNotWaitForLockedPerformance() throws Exception {
    // given
    Performance lockedPerformance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation lockedOverdue = saveOverdue(lockedPerformance, 1);
    Duration lockWaitTimeout =
        Duration.ofSeconds(
            Objects.requireNonNull(
                jdbcTemplate.queryForObject("select @@innodb_lock_wait_timeout", Long.class)));

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        () -> performanceRepository.findByIdForUpdate(lockedPerformance.getId()),
        () ->
            assertTimeout(
                lockWaitTimeout.dividedBy(2),
                () -> reservationService.expireOverdueBatch(lockedPerformance.getId())));

    // then
    assertThat(storedStatusOf(lockedOverdue)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(remainingOf(lockedPerformance)).isEqualTo(99);
  }

  @Test
  @DisplayName("스케줄러가 티켓을 돌려주는 중에도 같은 공연의 예약은 기다리지 않는다")
  void reservesWhileSchedulerReleasesTickets() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 10, 0);
    saveOverdue(performance, 3);

    // when
    Reservation reserved =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () -> performanceLocker.tryLockAndExpireOverdueBatch(performance.getId()),
            () -> reservationService.reserve(memberId, performance.getId(), 1));

    // then
    assertThat(storedStatusOf(reserved)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(remainingOf(performance)).isEqualTo(9);
  }

  @Test
  @DisplayName("스케줄러는 다른 요청이 잠근 만료 대상 예약을 기다리지 않고 건너뛴다")
  void schedulerSkipsOverdueReservationLockedByOthers() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 10, 0);
    Reservation locked = saveOverdue(performance, 1);
    Reservation unlocked = saveOverdue(performance, 2);

    // when
    Throwable thrown =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () -> reservationRepository.findByIdForUpdate(locked.getId()),
            () ->
                catchThrowable(
                    () ->
                        new TransactionTemplate(transactionManager)
                            .execute(
                                s ->
                                    performanceLocker.tryLockAndExpireOverdueBatch(
                                        performance.getId()))));

    // then
    assertThat(thrown).isNull();
    assertThat(storedStatusOf(locked)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(storedStatusOf(unlocked)).isEqualTo(ReservationStatus.EXPIRED);
  }

  @Test
  @DisplayName("만료 처리 중인 공연을 수정하면 만료가 반영된 예약 수량을 기준으로 판단한다")
  void updatesAgainstStockReleasedByWaitedExpiry() throws Exception {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 10, 0);
    Reservation overdue = saveOverdue(performance, 3);

    // when
    runBlockedByOtherTransactionLock(
        transactionManager,
        jdbcTemplate,
        () -> performanceLocker.tryLockAndExpireOverdueBatch(performance.getId()),
        () ->
            performanceService.update(
                performance.getId(),
                infoOf(performance, "공연", performance.getSalePeriod().saleStartAt()),
                2,
                IfMatch.parse(IfMatch.eTagOf(performance.getVersion()))));

    // then
    assertThat(totalQuantityOf(performance)).isEqualTo(2);
    assertThat(reservedQuantityOf(performance)).isZero();
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.EXPIRED);
  }

  @ParameterizedTest(name = "제한 시각 {0}ns → {1}")
  @DisplayName("재고 락 획득 시 결제 제한 시각 경계를 기준으로 예약을 만료한다")
  @CsvSource({"-1, PENDING_PAYMENT", "0, EXPIRED"})
  void expiresAtDeadlineBoundaryOnLock(long nanosFromDeadline, ReservationStatus status) {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 1);
    Reservation reservation =
        reservationRepository.save(Reservation.create(memberId, performance, 1, now));
    tickets.assign(reservation.getId(), tickets.take(performance.getId(), 1));
    LocalDateTime lockedAt = reservation.getPaymentDeadlineAt().plusNanos(nanosFromDeadline);
    Clock fixed = Clock.fixed(lockedAt.atZone(clock.getZone()).toInstant(), clock.getZone());
    PerformanceLocker locker =
        new PerformanceLocker(performanceRepository, overdueReservationExpirer, fixed);

    // when
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(s -> locker.lockAndExpireOverdue(performance.getId()));

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(status);
  }

  @Test
  @DisplayName("예약·공연 수정 시 배치 크기와 관계없이 모든 만료 대상을 처리한다")
  void expiresAllOverdueRegardlessOfBatchSize() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    List<Reservation> overdue =
        Stream.generate(() -> saveOverdue(performance, 1)).limit(5).toList();
    PerformanceLocker locker = lockerWithBatchSize(2);

    // when
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(s -> locker.lockAndExpireOverdue(performance.getId()));

    // then
    assertThat(overdue).map(this::storedStatusOf).containsOnly(ReservationStatus.EXPIRED);
    assertThat(remainingOf(performance)).isEqualTo(100);
  }

  @Test
  @DisplayName("스케줄러는 한 배치만 처리하고 남은 만료 대상이 있음을 반환한다")
  void expiresOneBatchAndReportsRemaining() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    saveOverdue(performance, 1);
    saveOverdue(performance, 1);
    saveOverdue(performance, 1);
    PerformanceLocker locker = lockerWithBatchSize(2);

    // when
    Boolean hasMore =
        new TransactionTemplate(transactionManager)
            .execute(s -> locker.tryLockAndExpireOverdueBatch(performance.getId()));

    // then
    assertThat(hasMore).isTrue();
    assertThat(remainingOf(performance)).isEqualTo(99);
  }

  @Test
  @DisplayName("내 예약 목록을 조회하면 본인 예약만 최신순으로 공연 정보와 함께 반환한다")
  void returnsOnlyMyReservationsLatestFirst() {
    // given
    Performance first = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Performance second = save(now.minusDays(1), now.plusDays(2), 100, 0);
    Reservation older = reservationService.reserve(memberId, first.getId(), 1);
    Reservation newer = reservationService.reserve(memberId, second.getId(), 2);
    reservationService.reserve(otherMemberId(), first.getId(), 3);

    // when
    List<ReservationDetail> details = reservationService.getMyReservations(memberId, Set.of());

    // then
    assertThat(details)
        .extracting(d -> d.reservation().getId(), d -> d.performance().getId())
        .containsExactly(tuple(newer.getId(), second.getId()), tuple(older.getId(), first.getId()));
  }

  @Test
  @DisplayName("예약이 없으면 빈 목록을 반환한다")
  void returnsEmptyListWithoutReservations() {
    // when
    List<ReservationDetail> details = reservationService.getMyReservations(memberId, Set.of());

    // then
    assertThat(details).isEmpty();
  }

  @Test
  @DisplayName("상태를 지정하지 않으면 모든 상태의 예약을 조회한다")
  void includesExpiredWithoutStatusFilter() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation expired = saveOverdue(performance, 1);
    Reservation pending = reservationService.reserve(memberId, performance.getId(), 1);

    // when
    List<ReservationDetail> details = reservationService.getMyReservations(memberId, Set.of());

    // then
    assertThat(details)
        .extracting(d -> d.reservation().getId(), ReservationDetail::status)
        .containsExactly(
            tuple(pending.getId(), ReservationStatus.PENDING_PAYMENT),
            tuple(expired.getId(), ReservationStatus.EXPIRED));
  }

  @ParameterizedTest(name = "{0}")
  @DisplayName("상태를 지정하면 조회 시점 상태가 일치하는 예약만 반환한다")
  @MethodSource("statusFilters")
  void filtersByStatus(Set<ReservationStatus> statuses, List<ReservationStatus> expected) {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    saveOverdue(performance, 1);
    reservationService.reserve(memberId, performance.getId(), 1);

    // when
    List<ReservationDetail> details = reservationService.getMyReservations(memberId, statuses);

    // then
    assertThat(details).extracting(ReservationDetail::status).containsExactlyElementsOf(expected);
  }

  static Stream<Arguments> statusFilters() {
    return Stream.of(
        arguments(
            Set.of(ReservationStatus.PENDING_PAYMENT), List.of(ReservationStatus.PENDING_PAYMENT)),
        arguments(Set.of(ReservationStatus.EXPIRED), List.of(ReservationStatus.EXPIRED)),
        arguments(
            Set.of(ReservationStatus.PENDING_PAYMENT, ReservationStatus.EXPIRED),
            List.of(ReservationStatus.PENDING_PAYMENT, ReservationStatus.EXPIRED)));
  }

  @ParameterizedTest(name = "제한 시각 {0}ns → {1}")
  @DisplayName("결제 제한 시각 경계에서 상태를 걸러 조회한다")
  @CsvSource({"-1, PENDING_PAYMENT", "0, EXPIRED"})
  void filtersByStatusAtDeadlineBoundary(long nanosFromDeadline, ReservationStatus status) {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation reservation =
        reservationRepository.save(Reservation.create(memberId, performance, 1, now));
    LocalDateTime queriedAt = reservation.getPaymentDeadlineAt().plusNanos(nanosFromDeadline);
    Clock fixed = Clock.fixed(queriedAt.atZone(clock.getZone()).toInstant(), clock.getZone());
    ReservationService service =
        new ReservationService(
            reservationRepository,
            performanceRepository,
            performanceLocker,
            reservationCreator,
            reservationCanceler,
            paymentCanceler,
            fixed);

    // when
    List<ReservationDetail> details = service.getMyReservations(memberId, Set.of(status));

    // then
    assertThat(details).extracting(ReservationDetail::status).containsExactly(status);
  }

  @Test
  @DisplayName("기준 시각을 구할 때 커밋된 만료는 목록 조회에 보이지 않는다")
  void ignoresExpiryCommittedWhileGettingQueriedAt() {
    // given
    Performance expiredPerformance = save(now.minusDays(1), now.plusDays(1), 100, 1);
    Performance pendingPerformance = save(now.minusDays(1), now.plusDays(1), 100, 1);
    Reservation expiredReservation =
        reservationRepository.save(Reservation.create(memberId, expiredPerformance, 1, now));
    Reservation pendingReservation =
        reservationRepository.save(Reservation.create(memberId, pendingPerformance, 1, now));
    tickets.assign(expiredReservation.getId(), tickets.take(expiredPerformance.getId(), 1));
    tickets.assign(pendingReservation.getId(), tickets.take(pendingPerformance.getId(), 1));
    LocalDateTime deadline = expiredReservation.getPaymentDeadlineAt();
    Instant queriedAt = deadline.minus(1, ChronoUnit.MICROS).atZone(clock.getZone()).toInstant();
    Clock expiresOnTimeRead =
        new Clock() {
          @Override
          public Instant instant() {
            expireAt(expiredPerformance, deadline);
            return queriedAt;
          }

          @Override
          public ZoneId getZone() {
            return clock.getZone();
          }

          @Override
          public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
          }
        };
    ReservationService service =
        new ReservationService(
            reservationRepository,
            performanceRepository,
            performanceLocker,
            reservationCreator,
            reservationCanceler,
            paymentCanceler,
            expiresOnTimeRead);

    // when
    List<ReservationDetail> details = service.getMyReservations(memberId, Set.of());

    // then
    assertThat(details)
        .extracting(d -> d.reservation().getId(), ReservationDetail::status)
        .containsExactly(
            tuple(pendingReservation.getId(), ReservationStatus.PENDING_PAYMENT),
            tuple(expiredReservation.getId(), ReservationStatus.PENDING_PAYMENT));
    assertThat(storedStatusOf(expiredReservation)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(storedStatusOf(pendingReservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
  }

  @Test
  @DisplayName("결제 제한 시각이 지난 예약을 상세 조회하면 만료 상태로 반환한다")
  void showsExpiredInDetail() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation expired = saveOverdue(performance, 1);

    // when
    ReservationDetail detail = reservationService.getMyReservation(memberId, expired.getId());

    // then
    assertThat(detail.status()).isEqualTo(ReservationStatus.EXPIRED);
  }

  @Test
  @DisplayName("내 예약을 상세 조회하면 공연 정보와 함께 반환한다")
  void returnsMyReservationDetail() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation reservation = reservationService.reserve(memberId, performance.getId(), 2);

    // when
    ReservationDetail detail = reservationService.getMyReservation(memberId, reservation.getId());

    // then
    assertThat(detail.reservation().getId()).isEqualTo(reservation.getId());
    assertThat(detail.performance().getId()).isEqualTo(performance.getId());
    assertThat(detail.status()).isEqualTo(ReservationStatus.PENDING_PAYMENT);
  }

  @Test
  @DisplayName("다른 회원의 예약은 찾을 수 없다")
  void rejectsOtherMembersReservation() {
    // given
    Performance performance = save(now.minusDays(1), now.plusDays(1), 100, 0);
    Reservation others = reservationService.reserve(otherMemberId(), performance.getId(), 1);

    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.getMyReservation(memberId, others.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.RESERVATION_NOT_FOUND));
  }

  @Test
  @DisplayName("없는 예약은 찾을 수 없다")
  void rejectsMissingReservation() {
    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.getMyReservation(memberId, Long.MAX_VALUE));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.RESERVATION_NOT_FOUND));
  }

  private Reservation saveOverdue(Performance performance, int quantity) {
    Reservation saved =
        reservationRepository.save(
            Reservation.create(memberId, performance, quantity, now.minusMinutes(11)));
    tickets.assign(saved.getId(), tickets.take(performance.getId(), quantity));
    return saved;
  }

  private void expireAt(Performance performance, LocalDateTime expiredAt) {
    Clock fixed = Clock.fixed(expiredAt.atZone(clock.getZone()).toInstant(), clock.getZone());
    PerformanceLocker locker =
        new PerformanceLocker(performanceRepository, overdueReservationExpirer, fixed);
    TransactionTemplate newTransaction = new TransactionTemplate(transactionManager);
    newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    newTransaction.executeWithoutResult(s -> locker.lockAndExpireOverdue(performance.getId()));
  }

  private PerformanceLocker lockerWithBatchSize(int batchSize) {
    ReservationExpirer expirer =
        new ReservationExpirer(
            reservationRepository, tickets, new ReservationExpiryProperties(batchSize));
    return new PerformanceLocker(performanceRepository, expirer, clock);
  }

  private int totalQuantityOf(Performance performance) {
    return performanceRepository.findById(performance.getId()).orElseThrow().getTotalQuantity();
  }

  private int reservedQuantityOf(Performance performance) {
    return totalQuantityOf(performance)
        - performanceService.getRemainingQuantity(performance.getId());
  }

  private ReservationStatus storedStatusOf(Reservation reservation) {
    return reservationRepository.findById(reservation.getId()).orElseThrow().getStatus();
  }

  private Long otherMemberId() {
    return memberRepository.save(Member.create("other@example.com", "{bcrypt}hash")).getId();
  }

  private Performance save(
      LocalDateTime saleStartAt, LocalDateTime saleEndAt, int totalQuantity, int reservedQuantity) {
    Performance performance =
        performanceRepository.save(
            Performance.create(
                new PerformanceInfo(
                    "공연", "공연장", saleEndAt.plusDays(1), 50_000, saleStartAt, saleEndAt),
                totalQuantity,
                saleStartAt.minusDays(1)));
    ticketRepository.create(performance.getId(), totalQuantity - reservedQuantity);
    return performance;
  }

  private void update(Performance performance) {
    performanceService.update(
        performance.getId(),
        infoOf(performance, "수정된 공연", performance.getSalePeriod().saleStartAt()),
        100,
        IfMatch.parse(IfMatch.eTagOf(performance.getVersion())));
  }

  private void updateSaleStartAt(Performance performance, LocalDateTime saleStartAt) {
    performanceService.update(
        performance.getId(),
        infoOf(performance, "공연", saleStartAt),
        100,
        IfMatch.parse(IfMatch.eTagOf(performance.getVersion())));
  }

  private static PerformanceInfo infoOf(
      Performance performance, String title, LocalDateTime saleStartAt) {
    return new PerformanceInfo(
        title,
        performance.getVenue(),
        performance.getPerformanceAt(),
        performance.getPrice(),
        saleStartAt,
        performance.getSalePeriod().saleEndAt());
  }

  private int remainingOf(Performance performance) {
    return tickets.countFreeTickets(performance.getId());
  }

  private static Consumer<Throwable> hasErrorCode(ErrorCode errorCode) {
    return thrown ->
        assertThat(thrown)
            .isInstanceOfSatisfying(
                BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(errorCode));
  }

  private static boolean succeeded(Runnable task) {
    try {
      task.run();
      return true;
    } catch (BusinessException e) {
      return false;
    }
  }
}
