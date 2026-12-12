package com.ticketing.reservation.integration.payment;

import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runBlockedByOtherTransactionLock;
import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runWhileOtherTransactionHoldsLock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.BDDMockito.willThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.web.IfMatch;
import com.ticketing.reservation.integration.TestcontainersConfiguration;
import com.ticketing.reservation.member.domain.Member;
import com.ticketing.reservation.member.repository.MemberRepository;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentCompletion;
import com.ticketing.reservation.payment.domain.PaymentStatus;
import com.ticketing.reservation.payment.gateway.PaymentGateway;
import com.ticketing.reservation.payment.gateway.PgCancelResult;
import com.ticketing.reservation.payment.gateway.PgPaymentNotFoundException;
import com.ticketing.reservation.payment.gateway.PgResult;
import com.ticketing.reservation.payment.repository.PaymentRepository;
import com.ticketing.reservation.payment.service.PaymentProcessor;
import com.ticketing.reservation.payment.service.PaymentService;
import com.ticketing.reservation.payment.service.PaymentSyncScheduler;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.repository.TicketRepository;
import com.ticketing.reservation.performance.service.PerformanceLocker;
import com.ticketing.reservation.performance.service.PerformanceService;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import com.ticketing.reservation.reservation.service.ReservationExpiryScheduler;
import com.ticketing.reservation.reservation.service.ReservationService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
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
  private static final LocalDateTime CANCELED_AT =
      LocalDateTime.of(2026, 12, 5, 12, 2, 0, 654_321_000);

  @Autowired private PaymentService paymentService;
  @MockitoSpyBean private PaymentProcessor paymentProcessor;
  @Autowired private ReservationService reservationService;
  @Autowired private PaymentRepository paymentRepository;
  @Autowired private ReservationRepository reservationRepository;
  @Autowired private PerformanceRepository performanceRepository;
  @Autowired private TicketRepository ticketRepository;
  @Autowired private PerformanceTickets tickets;
  @Autowired private MemberRepository memberRepository;
  @Autowired private ReservationExpiryScheduler expiryScheduler;
  @Autowired private PaymentSyncScheduler paymentSyncScheduler;
  @Autowired private Clock clock;
  @Autowired private PerformanceLocker performanceLocker;
  @Autowired private PerformanceService performanceService;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbcTemplate;

  @MockitoBean private PaymentGateway paymentGateway;

  private Long memberId;
  private Performance performance;

  @BeforeEach
  void setUp() {
    memberId = memberRepository.save(Member.create("member@example.com", "{bcrypt}hash")).getId();
    performance = savePerformance(now().plusDays(2));
  }

  @AfterEach
  void tearDown() {
    paymentRepository.deleteAllInBatch();
    ticketRepository.deleteAllInBatch();
    reservationRepository.deleteAllInBatch();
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
  @DisplayName("PG 처리 중 응답 시 결제 중 상태를 유지하고 결과를 알 수 없음으로 응답한다")
  void keepsInProgressWhenProcessing() {
    // given
    Reservation reservation = reserve(1);
    given(paymentGateway.pay(anyLong(), anyLong())).willReturn(PgResult.processing());

    // when
    Throwable thrown = catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_RESULT_UNKNOWN));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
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
  @DisplayName("같은 예약에 결제를 동시에 요청하면 후속 요청은 거절한다")
  void rejectsPaymentWhileOtherPaymentStarts() throws Exception {
    // given
    Reservation reservation = reserve(1);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> paymentProcessor.start(memberId, reservation.getId()),
            () -> catchThrowable(() -> paymentService.pay(memberId, reservation.getId())));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_IN_PROGRESS));
    assertThat(paymentRepository.count()).isOne();
    then(paymentGateway).shouldHaveNoInteractions();
  }

  @Test
  @DisplayName("결제 중인 예약은 결제 제한 시각이 지나도 만료하지 않는다")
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
  @DisplayName("공연 정보 수정이 공연 락을 제한 시간 넘게 쥐고 있으면 결제를 재고 혼잡 오류로 거절한다")
  void rejectsPaymentWhenPerformanceLockTimesOut() throws Exception {
    // given
    Reservation reservation = reserve(1);

    // when
    Throwable thrown =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () -> performanceRepository.findByIdForUpdate(performance.getId()),
            () -> catchThrowable(() -> paymentService.pay(memberId, reservation.getId())));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.STOCK_BUSY));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    then(paymentGateway).shouldHaveNoInteractions();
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
        () ->
            performanceService.update(
                performance.getId(),
                new PerformanceInfo(
                    performance.getTitle(),
                    performance.getVenue(),
                    performance.getPerformanceAt(),
                    performance.getPrice(),
                    performance.getSalePeriod().saleStartAt(),
                    performance.getSalePeriod().saleEndAt()),
                performance.getTotalQuantity(),
                IfMatch.parse(IfMatch.eTagOf(performance.getVersion()))));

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
            () -> performanceLocker.tryLockAndExpireOverdueBatch(performance.getId()),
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

  @Test
  @DisplayName("동기화 스케줄러가 반영한 결제 결과는 이후 도착한 PG 응답으로 변경하지 않는다")
  void ignoresLatePgResponseAfterSync() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    given(paymentGateway.inquire(anyLong())).willReturn(approved());
    paymentSyncScheduler.sync();

    // when
    PaymentCompletion completion = receivePgResult(reservation, PgResult.decline("한도 초과"));

    // then
    assertThat(completion.payment().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(completion.reservationStatus()).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
  }

  @Test
  @DisplayName("PG 응답을 기다리는 중 동기화 스케줄러가 결과를 반영하면 그 결과로 응답한다")
  void respondsWithSyncedResultWhenPgResponseIsLate() {
    // given
    Reservation reservation = reserve(1);
    given(paymentGateway.inquire(anyLong())).willReturn(approved());
    given(paymentGateway.pay(anyLong(), anyLong()))
        .willAnswer(
            invocation -> {
              passSyncDelay(invocation.getArgument(0));
              paymentSyncScheduler.sync();
              return approved();
            });

    // when
    PaymentCompletion completion = paymentService.pay(memberId, reservation.getId());

    // then
    assertThat(completion.payment().getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(completion.reservationStatus()).isEqualTo(ReservationStatus.CONFIRMED);
    then(paymentGateway).should().inquire(completion.payment().getId());
  }

  @Test
  @DisplayName("입장 제한 시각 이후 승인 응답을 받으면 결제를 취소하고 예약을 만료한다")
  void cancelsWhenApprovedAfterAdmissionDeadline() {
    // given
    Reservation reservation = reserve(2);
    given(paymentGateway.pay(anyLong(), anyLong()))
        .willAnswer(
            invocation -> {
              passAdmissionDeadline();
              return approved();
            });
    given(paymentGateway.cancel(anyLong())).willReturn(canceled());

    // when
    Throwable thrown = catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));
    expiryScheduler.expireOverdue();

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_CANCELED));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.EXPIRED);
    Payment payment = storedPaymentOf(reservation);
    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(payment.getCanceledAt()).isEqualTo(CANCELED_AT);
    then(paymentGateway).should().cancel(paymentIdOf(reservation));
    assertThat(remaining()).isEqualTo(100);
  }

  @Test
  @DisplayName("입장 제한 시각 전에 승인을 확인하면 예약을 확정한다")
  void confirmsWhenApprovedJustBeforeAdmissionDeadline() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(11, 1);
    PaymentProcessor processor = processorAt(admissionDeadline().minus(1, ChronoUnit.MICROS));

    // when
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> processor.complete(paymentIdOf(reservation), approved()));

    // then
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
  }

  @Test
  @DisplayName("입장 제한 시각부터 승인을 확인하면 결제를 취소한다")
  void cancelsWhenApprovedAtAdmissionDeadline() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(11, 1);
    PaymentProcessor processor = processorAt(admissionDeadline());

    // when
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> processor.complete(paymentIdOf(reservation), approved()));

    // then
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCEL_REQUESTED);
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
  }

  @Test
  @DisplayName("입장 제한 시각 이후 도착한 승인 응답의 PG 취소에 실패해도 결제 취소로 응답한다")
  void respondsCanceledWhenCancelFails() {
    // given
    Reservation reservation = reserve(1);
    given(paymentGateway.pay(anyLong(), anyLong()))
        .willAnswer(
            invocation -> {
              passAdmissionDeadline();
              return approved();
            });
    given(paymentGateway.cancel(anyLong())).willThrow(new IllegalStateException("PG사 서버 장애"));

    // when
    Throwable thrown = catchThrowable(() -> paymentService.pay(memberId, reservation.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_CANCELED));
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCEL_REQUESTED);
  }

  @Test
  @DisplayName("동기화 스케줄러는 결제 시작 직후의 결제를 조회하지 않는다")
  void syncSkipsRecentPayment() {
    // given
    Reservation reservation = reserve(1);
    paymentProcessor.start(memberId, reservation.getId());

    // when
    paymentSyncScheduler.sync();

    // then
    then(paymentGateway).should(never()).inquire(anyLong());
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
  }

  @Test
  @DisplayName("동기화 스케줄러는 PG 조회 결과가 승인이면 예약을 확정한다")
  void syncConfirmsApprovedPayment() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    given(paymentGateway.inquire(anyLong())).willReturn(approved());

    // when
    paymentSyncScheduler.sync();

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    assertThat(storedPaymentOf(reservation).getApprovedAt()).isEqualTo(APPROVED_AT);
  }

  @Test
  @DisplayName("동기화 스케줄러는 PG 조회 결과가 실패이면 결제 대기로 되돌린다")
  void syncReturnsToPendingWhenDeclined() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    given(paymentGateway.inquire(anyLong())).willReturn(PgResult.decline("한도 초과"));

    // when
    paymentSyncScheduler.sync();

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.FAILED);
    assertThat(storedPaymentOf(reservation).getFailureReason()).isEqualTo("한도 초과");
  }

  @Test
  @DisplayName("동기화 스케줄러는 PG에 결제가 없으면 같은 결제로 다시 요청해 결과를 반영한다")
  void syncRequestsAgainWhenPgHasNoPayment() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    Payment payment = storedPaymentOf(reservation);
    given(paymentGateway.inquire(anyLong()))
        .willThrow(new PgPaymentNotFoundException(payment.getId()));
    given(paymentGateway.pay(anyLong(), anyLong())).willReturn(approved());

    // when
    paymentSyncScheduler.sync();

    // then
    then(paymentGateway).should().pay(payment.getId(), payment.getAmount());
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
  }

  @Test
  @DisplayName("동기화 스케줄러는 PG 조회 결과가 처리 중이면 결제 중으로 두고 다음 동기화에서 최종 결과를 반영한다")
  void syncKeepsInProgressWhileProcessing() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    given(paymentGateway.inquire(anyLong())).willReturn(PgResult.processing(), approved());
    paymentSyncScheduler.sync();
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.IN_PROGRESS);
    passSyncDelay(paymentIdOf(reservation));

    // when
    paymentSyncScheduler.sync();

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
  }

  @Test
  @DisplayName("동기화 스케줄러는 결과 조회에 실패하면 결제 중으로 두고 다음 동기화에서 다시 조회한다")
  void syncRetriesWhenInquiryFails() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    given(paymentGateway.inquire(anyLong()))
        .willThrow(new IllegalStateException("PG사 서버 장애"))
        .willReturn(approved());
    paymentSyncScheduler.sync();
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
    passSyncDelay(paymentIdOf(reservation));

    // when
    paymentSyncScheduler.sync();

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
  }

  @Test
  @DisplayName("동기화 스케줄러는 결제 하나의 결과 조회에 실패해도 나머지 결제를 동기화한다")
  void syncContinuesWhenOneInquiryFails() {
    // given
    Reservation failing = inProgressPastDeadline(1);
    Reservation other = inProgressPastDeadline(1);
    given(paymentGateway.inquire(paymentIdOf(failing)))
        .willThrow(new IllegalStateException("PG사 서버 장애"));
    given(paymentGateway.inquire(paymentIdOf(other))).willReturn(approved());

    // when
    paymentSyncScheduler.sync();

    // then
    assertThat(storedStatusOf(failing)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
    assertThat(storedStatusOf(other)).isEqualTo(ReservationStatus.CONFIRMED);
  }

  @Test
  @DisplayName("동기화 스케줄러는 다른 서버가 조회 중인 결제를 조회하지 않는다")
  void syncSkipsPaymentClaimedByOtherServer() {
    // given
    Reservation reservation = inProgressPastDeadline(1);
    given(paymentGateway.inquire(anyLong()))
        .willAnswer(
            invocation -> {
              paymentSyncScheduler.sync();
              return approved();
            })
        .willReturn(approved());

    // when
    paymentSyncScheduler.sync();

    // then
    then(paymentGateway).should(times(1)).inquire(paymentIdOf(reservation));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
  }

  @Test
  @DisplayName("동기화 스케줄러는 공연이 시작됐어도 입장 제한 시각 전에 승인을 확인하면 예약을 확정한다")
  void syncConfirmsBeforeAdmissionDeadline() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(9, 1);
    given(paymentGateway.inquire(anyLong())).willReturn(approved());

    // when
    paymentSyncScheduler.sync();

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CONFIRMED);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.SUCCEEDED);
    then(paymentGateway).should(never()).cancel(anyLong());
  }

  @Test
  @DisplayName("동기화 스케줄러는 입장 제한 시각 이후 승인을 확인하면 결제를 취소하고 예약을 만료한다")
  void syncCancelsWhenApprovedAfterAdmissionDeadline() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(11, 1);
    given(paymentGateway.inquire(anyLong())).willReturn(approved());
    given(paymentGateway.cancel(anyLong())).willReturn(canceled());

    // when
    paymentSyncScheduler.sync();
    expiryScheduler.expireOverdue();

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCELED);
    then(paymentGateway).should().cancel(paymentIdOf(reservation));
    assertThat(remaining()).isEqualTo(100);
  }

  @Test
  @DisplayName("결제 취소는 취소 요청을 기록한 쪽만 요청한다")
  void doesNotCancelAgainWhenOtherServerRequestedCancel() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(11, 1);
    Long paymentId = paymentIdOf(reservation);
    given(paymentGateway.inquire(anyLong())).willReturn(approved());
    given(paymentGateway.cancel(anyLong()))
        .willAnswer(
            invocation -> {
              paymentService.syncResult(paymentId);
              return canceled();
            })
        .willReturn(canceled());

    // when
    paymentService.syncResult(paymentId);

    // then
    then(paymentGateway).should(times(1)).cancel(paymentId);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCELED);
  }

  @Test
  @DisplayName("동기화 스케줄러는 결제 취소에 실패하면 다음 동기화에서 다시 취소한다")
  void syncRetriesCancel() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(11, 1);
    given(paymentGateway.inquire(anyLong())).willReturn(approved());
    given(paymentGateway.cancel(anyLong()))
        .willThrow(new IllegalStateException("PG사 서버 장애"))
        .willReturn(canceled());
    paymentSyncScheduler.sync();
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCEL_REQUESTED);
    passSyncDelay(paymentIdOf(reservation));

    // when
    paymentSyncScheduler.sync();

    // then
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCELED);
    then(paymentGateway).should(times(2)).cancel(paymentIdOf(reservation));
  }

  @Test
  @DisplayName("동기화 스케줄러는 다른 서버가 취소 중인 결제를 다시 취소하지 않는다")
  void syncSkipsCancelClaimedByOtherServer() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(11, 1);
    receivePgResult(reservation, approved());
    passSyncDelay(paymentIdOf(reservation));
    given(paymentGateway.cancel(anyLong()))
        .willAnswer(
            invocation -> {
              paymentSyncScheduler.sync();
              return canceled();
            })
        .willReturn(canceled());

    // when
    paymentSyncScheduler.sync();

    // then
    then(paymentGateway).should(times(1)).cancel(paymentIdOf(reservation));
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCELED);
  }

  @Test
  @DisplayName("동기화 스케줄러는 취소 요청 직후의 결제를 다시 취소하지 않는다")
  void syncSkipsRecentCancelRequest() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(11, 1);
    receivePgResult(reservation, approved());

    // when
    paymentSyncScheduler.sync();

    // then
    then(paymentGateway).should(never()).cancel(anyLong());
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCEL_REQUESTED);
  }

  @Test
  @DisplayName("이미 취소된 결제를 다시 취소해도 오류 없이 취소 상태를 유지한다")
  void cancelsAlreadyCanceledPayment() {
    // given
    Reservation reservation = inProgressForPerformanceStartedMinutesAgo(11, 1);
    receivePgResult(reservation, approved());
    given(paymentGateway.cancel(anyLong())).willReturn(canceled());
    paymentService.cancel(paymentIdOf(reservation));

    // when
    Throwable thrown = catchThrowable(() -> paymentService.cancel(paymentIdOf(reservation)));

    // then
    assertThat(thrown).isNull();
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCELED);
  }

  private Reservation reserve(int quantity) {
    return reservationService.reserve(memberId, performance.getId(), quantity);
  }

  private Reservation reserveAt(LocalDateTime reservedAt, int quantity) {
    Reservation saved =
        reservationRepository.save(Reservation.create(memberId, performance, quantity, reservedAt));
    tickets.assign(saved.getId(), tickets.take(performance.getId(), quantity));
    return saved;
  }

  private Reservation inProgressPastDeadline(int quantity) {
    return inProgressReservedAt(wellPastDeadline(), quantity);
  }

  private Reservation inProgressForPerformanceStartedMinutesAgo(int minutes, int quantity) {
    performance = savePerformance(now().minusMinutes(minutes));
    return inProgressReservedAt(performance.getPerformanceAt().minusDays(2), quantity);
  }

  private Reservation inProgressReservedAt(LocalDateTime reservedAt, int quantity) {
    Reservation reservation = reserveAt(reservedAt, quantity);
    reservation.startPayment(reservedAt);
    reservationRepository.save(reservation);
    paymentRepository.save(Payment.start(reservation, reservedAt));
    return reservation;
  }

  private PaymentProcessor processorJustBeforeDeadlineOf(Reservation reservation) {
    return processorAt(reservation.getPaymentDeadlineAt().minus(1, ChronoUnit.MICROS));
  }

  private PaymentProcessor processorAt(LocalDateTime now) {
    Clock fixed = Clock.fixed(now.atZone(clock.getZone()).toInstant(), clock.getZone());
    return new PaymentProcessor(
        reservationRepository, paymentRepository, performanceRepository, fixed);
  }

  private LocalDateTime admissionDeadline() {
    return performance.getPerformanceAt().plus(PaymentProcessor.LATE_ADMISSION_PERIOD);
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

  private Payment storedPaymentOf(Reservation reservation) {
    return paymentRepository.findById(paymentIdOf(reservation)).orElseThrow();
  }

  private void passAdmissionDeadline() {
    LocalDateTime performanceAt = now().minusMinutes(11);
    jdbcTemplate.update(
        "update performance set performance_at = ? where id = ?",
        performanceAt,
        performance.getId());
    jdbcTemplate.update(
        "update reservation set payment_deadline_at = ? where performance_id = ?"
            + " and payment_deadline_at > ?",
        performanceAt,
        performance.getId(),
        performanceAt);
  }

  private void passSyncDelay(Long paymentId) {
    jdbcTemplate.update(
        "update payment set next_sync_at = next_sync_at - interval ? second where id = ?",
        Payment.SYNC_DELAY.toSeconds(),
        paymentId);
  }

  private static PgCancelResult canceled() {
    return new PgCancelResult(CANCELED_AT);
  }

  private static PgResult approved() {
    return PgResult.approve(APPROVED_AT);
  }

  private ReservationStatus storedStatusOf(Reservation reservation) {
    return reservationRepository.findById(reservation.getId()).orElseThrow().getStatus();
  }

  private int remaining() {
    return tickets.countFreeTickets(performance.getId());
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
  }

  private Performance savePerformance(LocalDateTime performanceAt) {
    Performance saved =
        performanceRepository.save(
            Performance.create(
                new PerformanceInfo(
                    "공연",
                    "공연장",
                    performanceAt,
                    50_000,
                    performanceAt.minusDays(3),
                    performanceAt.minusDays(1)),
                100,
                performanceAt.minusDays(4)));
    ticketRepository.create(saved.getId(), 100);
    return saved;
  }

  private static Consumer<Throwable> hasErrorCode(ErrorCode errorCode) {
    return thrown ->
        assertThat(thrown)
            .isInstanceOfSatisfying(
                BusinessException.class, e -> assertThat(e.getErrorCode()).isEqualTo(errorCode));
  }
}
