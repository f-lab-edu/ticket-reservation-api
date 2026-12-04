package com.ticketing.reservation.integration.payment;

import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runBlockedByOtherTransactionLock;
import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runConcurrently;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.times;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.integration.TestcontainersConfiguration;
import com.ticketing.reservation.member.domain.Member;
import com.ticketing.reservation.member.repository.MemberRepository;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentCompletion;
import com.ticketing.reservation.payment.domain.PaymentStatus;
import com.ticketing.reservation.payment.gateway.PaymentGateway;
import com.ticketing.reservation.payment.gateway.PgResult;
import com.ticketing.reservation.payment.repository.PaymentRepository;
import com.ticketing.reservation.payment.service.PaymentProcessor;
import com.ticketing.reservation.payment.service.PaymentService;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.performance.domain.PerformanceStock;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.repository.PerformanceStockRepository;
import com.ticketing.reservation.performance.service.PerformanceStockLocker;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import com.ticketing.reservation.reservation.service.ReservationExpiryScheduler;
import com.ticketing.reservation.reservation.service.ReservationService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentServiceTest {

  private static final LocalDateTime APPROVED_AT =
      LocalDateTime.of(2026, 12, 5, 12, 1, 0, 123_456_000);

  @Autowired private PaymentService paymentService;
  @MockitoSpyBean private PaymentProcessor paymentProcessor;
  @Autowired private ReservationService reservationService;
  @Autowired private PaymentRepository paymentRepository;
  @Autowired private ReservationRepository reservationRepository;
  @Autowired private PerformanceRepository performanceRepository;
  @Autowired private PerformanceStockRepository stockRepository;
  @Autowired private MemberRepository memberRepository;
  @Autowired private ReservationExpiryScheduler expiryScheduler;
  @Autowired private Clock clock;
  @Autowired private PerformanceStockLocker stockLocker;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbcTemplate;

  @MockitoBean private PaymentGateway paymentGateway;

  private Long memberId;
  private Performance performance;

  @BeforeEach
  void setUp() {
    memberId = memberRepository.save(Member.create("member@example.com", "{bcrypt}hash")).getId();
    performance = savePerformance();
  }

  @AfterEach
  void tearDown() {
    paymentRepository.deleteAllInBatch();
    reservationRepository.deleteAllInBatch();
    stockRepository.deleteAllInBatch();
    performanceRepository.deleteAllInBatch();
    memberRepository.deleteAllInBatch();
  }

  @Test
  @DisplayName("결제에 성공하면 예약을 확정하고 결제를 기록한다")
  void confirmsReservationWhenApproved() {
    // given
    Reservation reservation = reserve(2);
    given(paymentGateway.pay(anyLong(), anyLong())).willReturn(approved());

    // when
    PaymentCompletion completion = paymentService.pay(memberId, reservation.getId());

    // then
    assertThat(completion.reservationStatus()).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
    Payment payment = paymentRepository.findById(completion.payment().getId()).orElseThrow();
    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(payment.getAmount()).isEqualTo(100_000L);
    assertThat(payment.getApprovedAt()).isEqualTo(APPROVED_AT);
    then(paymentGateway).should().pay(payment.getId(), 100_000L);
    assertThat(remaining()).isEqualTo(98);
  }

  @Test
  @DisplayName("결제가 실패하면 결제 대기로 되돌리고 실패 사유를 기록한다")
  void returnsToPendingWhenDeclined() {
    // given
    Reservation reservation = reserve(2);
    given(paymentGateway.pay(anyLong(), anyLong())).willReturn(PgResult.decline("한도 초과"));

    // when
    Throwable thrown = catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_FAILED));
    assertThat(((BusinessException) thrown).getProperties())
        .containsEntry("failureReason", "한도 초과");
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(paymentRepository.findAll())
        .singleElement()
        .satisfies(
            payment -> {
              assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
              assertThat(payment.getFailureReason()).isEqualTo("한도 초과");
            });
    assertThat(remaining()).isEqualTo(98);
  }

  @Test
  @DisplayName("결제 실패 후 결제 제한 시각 전이면 다시 결제할 수 있다")
  void paysAgainAfterDecline() {
    // given
    Reservation reservation = reserve(1);
    given(paymentGateway.pay(anyLong(), anyLong()))
        .willReturn(PgResult.decline("한도 초과"), approved());
    catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));

    // when
    PaymentCompletion completion = paymentService.pay(memberId, reservation.getId());

    // then
    assertThat(completion.reservationStatus()).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(paymentRepository.findAll())
        .extracting(Payment::getStatus)
        .containsExactlyInAnyOrder(PaymentStatus.FAILED, PaymentStatus.SUCCEEDED);
  }

  @Test
  @DisplayName("결제 실패 후 결제 제한 시각이 지나면 다시 결제할 수 없다")
  void rejectsPayAgainAfterDeadline() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    paymentProcessor.complete(paymentIdOf(reservation), PgResult.decline("한도 초과"));

    // when
    Throwable thrown = catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_DEADLINE_PASSED));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(paymentRepository.count()).isOne();
    then(paymentGateway).shouldHaveNoInteractions();
  }

  @Test
  @DisplayName("결제 결과를 알 수 없으면 결제 중으로 두고 다시 결제할 수 없다")
  void keepsInProgressWhenResultUnknown() {
    // given
    Reservation reservation = reserve(1);
    given(paymentGateway.pay(anyLong(), anyLong())).willThrow(new IllegalStateException("타임아웃"));

    // when
    Throwable unknown = catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));
    Throwable retried = catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));

    // then
    assertThat(unknown).satisfies(hasErrorCode(ErrorCode.PAYMENT_RESULT_UNKNOWN));
    assertThat(retried).satisfies(hasErrorCode(ErrorCode.PAYMENT_IN_PROGRESS));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
    assertThat(paymentRepository.findAll())
        .extracting(Payment::getStatus)
        .containsExactly(PaymentStatus.IN_PROGRESS);
    then(paymentGateway).should(times(1)).pay(anyLong(), anyLong());
  }

  @Test
  @DisplayName("결제 결과 저장에 실패하면 결제 중으로 남긴다")
  void keepsInProgressWhenRecordingFails() {
    // given
    Reservation reservation = reserve(1);
    given(paymentGateway.pay(anyLong(), anyLong())).willReturn(approved());
    willThrow(new IllegalStateException("DB 오류"))
        .given(paymentProcessor)
        .complete(anyLong(), any());

    // when
    Throwable thrown = catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_RESULT_UNKNOWN));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
    assertThat(paymentRepository.findAll())
        .extracting(Payment::getStatus)
        .containsExactly(PaymentStatus.IN_PROGRESS);
  }

  @Test
  @DisplayName("다른 회원의 예약은 결제할 수 없다")
  void rejectsOtherMembersReservation() {
    // given
    Long otherMemberId =
        memberRepository.save(Member.create("other@example.com", "{bcrypt}hash")).getId();
    Reservation others = reservationService.reserve(otherMemberId, performance.getId(), 1);

    // when
    Throwable thrown = catchThrowable(() -> paymentService.pay(memberId, others.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.RESERVATION_NOT_FOUND));
    assertThat(storedStatusOf(others)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(paymentRepository.count()).isZero();
  }

  @Test
  @DisplayName("PG사 호출 중에는 트랜잭션이 활성화되지 않는다")
  void callsGatewayWithoutTransaction() {
    // given
    Reservation reservation = reserve(1);
    given(paymentGateway.pay(anyLong(), anyLong()))
        .willAnswer(
            invocation -> {
              assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
              return approved();
            });

    // when
    PaymentCompletion completion = paymentService.pay(memberId, reservation.getId());

    // then
    assertThat(completion.reservationStatus()).isEqualTo(ReservationStatus.CONFIRMED);
  }

  @Test
  @DisplayName("같은 예약에 결제를 동시에 요청해도 결제는 한 번만 진행한다")
  void paysOnceWhenRequestedConcurrently() throws Exception {
    // given
    Reservation reservation = reserve(1);
    given(paymentGateway.pay(anyLong(), anyLong())).willReturn(approved());

    // when
    List<Boolean> results =
        runConcurrently(
            5, () -> succeeded(() -> paymentService.pay(memberId, reservation.getId())));

    // then
    assertThat(results).containsOnlyOnce(true);
    assertThat(paymentRepository.count()).isOne();
    then(paymentGateway).should(times(1)).pay(anyLong(), anyLong());
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
  }

  @Test
  @DisplayName("결제 중 예약은 결제 제한 시각이 지나도 만료하지 않는다")
  void doesNotExpireInProgressAfterDeadline() {
    // given
    Reservation reservation = inProgressPastDeadline(1);

    // when
    expiryScheduler.expireOverdue();

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
    assertThat(remaining()).isEqualTo(99);
  }

  @Test
  @DisplayName("결제 제한 시각 직전에 시작한 결제와 만료 처리가 겹치면 그 예약만 만료하지 않는다")
  void doesNotExpireWhenPaymentStartsBeforeExpiry() throws Exception {
    // given
    LocalDateTime reservedAt = now().minus(Reservation.PAYMENT_TIME_LIMIT);
    Reservation reservation = reservationRepository.save(reserveAt(reservedAt, 1));
    Reservation overdue = reservationRepository.save(reserveAt(reservedAt, 1));
    PaymentProcessor processor = processorJustBeforeDeadlineOf(reservation);

    // when
    runBlockedByOtherTransactionLock(
        transactionManager,
        jdbcTemplate,
        () -> processor.start(memberId, reservation.getId()),
        () -> {
          expiryScheduler.expireOverdue();
          return null;
        });

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remaining()).isEqualTo(99);
  }

  @Test
  @DisplayName("만료 처리가 먼저 잠근 예약은 결제 제한 시각 직전에 결제를 시작해도 거절한다")
  void rejectsPaymentStartedWhileExpiring() throws Exception {
    // given
    Reservation reservation =
        reservationRepository.save(reserveAt(now().minus(Reservation.PAYMENT_TIME_LIMIT), 1));
    PaymentProcessor processor = processorJustBeforeDeadlineOf(reservation);
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> stockLocker.tryLockAndExpireOverdueBatch(performance.getId()),
            () ->
                catchThrowable(
                    () ->
                        transaction.executeWithoutResult(
                            status -> processor.start(memberId, reservation.getId()))));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_DEADLINE_PASSED));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(paymentRepository.count()).isZero();
    assertThat(remaining()).isEqualTo(100);
  }

  @Test
  @DisplayName("결제 제한 시각이 지난 뒤 승인 응답을 받아도 예약을 확정한다")
  void confirmsWhenApprovedAfterDeadline() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    expiryScheduler.expireOverdue();

    // when
    PaymentCompletion completion = receivePgResult(reservation, approved());

    // then
    assertThat(completion.payment().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(remaining()).isEqualTo(99);
  }

  @Test
  @DisplayName("결제 제한 시각이 지난 뒤 실패 응답을 받으면 다음 만료 처리에서 만료한다")
  void expiresWhenDeclinedAfterDeadline() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    receivePgResult(reservation, PgResult.decline("한도 초과"));

    // when
    expiryScheduler.expireOverdue();

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remaining()).isEqualTo(100);
  }

  private Reservation reserve(int quantity) {
    return reservationService.reserve(memberId, performance.getId(), quantity);
  }

  private Reservation reserveAt(LocalDateTime reservedAt, int quantity) {
    PerformanceStock stock = stockRepository.findById(performance.getId()).orElseThrow();
    stock.reserve(quantity);
    stockRepository.save(stock);
    return Reservation.create(memberId, performance, quantity, reservedAt);
  }

  private Reservation inProgressPastDeadline(int quantity) {
    LocalDateTime reservedAt = wellPastDeadline();
    Reservation reservation = reserveAt(reservedAt, quantity);
    reservation.startPayment(reservedAt);
    reservationRepository.save(reservation);
    paymentRepository.save(Payment.start(reservation, reservedAt));
    return reservation;
  }

  private PaymentProcessor processorJustBeforeDeadlineOf(Reservation reservation) {
    LocalDateTime startedAt = reservation.getPaymentDeadlineAt().minus(1, ChronoUnit.MICROS);
    Clock fixed = Clock.fixed(startedAt.atZone(clock.getZone()).toInstant(), clock.getZone());
    return new PaymentProcessor(reservationRepository, paymentRepository, fixed);
  }

  private PaymentCompletion receivePgResult(Reservation reservation, PgResult result) {
    return paymentProcessor.complete(paymentIdOf(reservation), result);
  }

  private LocalDateTime wellPastDeadline() {
    return now().minus(Reservation.PAYMENT_TIME_LIMIT).minusMinutes(1);
  }

  private Long paymentIdOf(Reservation reservation) {
    return paymentRepository.findAll().stream()
        .filter(payment -> payment.getReservationId().equals(reservation.getId()))
        .findFirst()
        .orElseThrow()
        .getId();
  }

  private static PgResult approved() {
    return PgResult.approve(APPROVED_AT);
  }

  private ReservationStatus storedStatusOf(Reservation reservation) {
    return reservationRepository.findById(reservation.getId()).orElseThrow().getStatus();
  }

  private int remaining() {
    return stockRepository.findById(performance.getId()).orElseThrow().getRemainingQuantity();
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
  }

  private Performance savePerformance() {
    LocalDateTime now = now();
    Performance saved =
        performanceRepository.save(
            Performance.create(
                new PerformanceInfo(
                    "공연", "공연장", now.plusDays(2), 50_000, now.minusDays(1), now.plusDays(1)),
                now.minusDays(2)));
    stockRepository.save(PerformanceStock.create(saved.getId(), 100));
    return saved;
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
