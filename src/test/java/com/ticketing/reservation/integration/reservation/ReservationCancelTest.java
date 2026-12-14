package com.ticketing.reservation.integration.reservation;

import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runBlockedByOtherTransactionLock;
import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runConcurrently;
import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runWhileOtherTransactionHoldsLock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.integration.TestcontainersConfiguration;
import com.ticketing.reservation.member.domain.Member;
import com.ticketing.reservation.member.repository.MemberRepository;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentStatus;
import com.ticketing.reservation.payment.gateway.PaymentGateway;
import com.ticketing.reservation.payment.gateway.PgCancelResult;
import com.ticketing.reservation.payment.gateway.PgResult;
import com.ticketing.reservation.payment.repository.PaymentRepository;
import com.ticketing.reservation.payment.service.PaymentProcessor;
import com.ticketing.reservation.payment.service.PaymentService;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.performance.repository.TicketRepository;
import com.ticketing.reservation.performance.service.PerformanceTickets;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import com.ticketing.reservation.reservation.service.ReservationService;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReservationCancelTest {

  private static final LocalDateTime APPROVED_AT =
      LocalDateTime.of(2026, 12, 5, 12, 1, 0, 123_456_000);
  private static final LocalDateTime CANCELED_AT =
      LocalDateTime.of(2026, 12, 5, 12, 2, 0, 654_321_000);

  @Autowired private ReservationService reservationService;
  @Autowired private PaymentService paymentService;
  @Autowired private PaymentProcessor paymentProcessor;
  @Autowired private PaymentRepository paymentRepository;
  @Autowired private ReservationRepository reservationRepository;
  @Autowired private PerformanceRepository performanceRepository;
  @Autowired private TicketRepository ticketRepository;
  @Autowired private PerformanceTickets tickets;
  @Autowired private MemberRepository memberRepository;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private Clock clock;

  @MockitoBean private PaymentGateway paymentGateway;

  private Long memberId;
  private Performance performance;

  @BeforeEach
  void setUp() {
    memberId = memberRepository.save(Member.create("member@example.com", "{bcrypt}hash")).getId();
    performance = savePerformance(now().plusDays(2));
    given(paymentGateway.pay(anyLong(), anyLong())).willReturn(PgResult.approve(APPROVED_AT));
    given(paymentGateway.cancel(anyLong())).willReturn(new PgCancelResult(CANCELED_AT));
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
  @DisplayName("결제 대기 예약을 취소하면 수량을 복구한다")
  void cancelsPendingAndReleasesStock() {
    // given
    Reservation reservation = reserve(2);

    // when
    Reservation canceled = reservationService.cancel(memberId, reservation.getId());

    // then
    assertThat(canceled.getStatus()).isEqualTo(ReservationStatus.CANCELED);
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CANCELED);
    assertThat(remaining()).isEqualTo(100);
    then(paymentGateway).should(never()).cancel(anyLong());
  }

  @Test
  @DisplayName("확정된 예약을 취소하면 수량을 복구하고 결제를 취소한다")
  void cancelsConfirmedAndPayment() {
    // given
    Reservation reservation = confirmed(2);

    // when
    reservationService.cancel(memberId, reservation.getId());

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CANCELED);
    assertThat(remaining()).isEqualTo(100);
    Payment payment = storedPaymentOf(reservation);
    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(payment.getCanceledAt()).isEqualTo(CANCELED_AT);
    then(paymentGateway).should().cancel(payment.getId());
  }

  @Test
  @DisplayName("PG 결제 취소에 실패해도 예약 취소는 유지하고 결제는 취소 요청 상태로 남긴다")
  void keepsCancelWhenPgCancelFails() {
    // given
    Reservation reservation = confirmed(2);
    given(paymentGateway.cancel(anyLong())).willThrow(new IllegalStateException("PG사 서버 장애"));

    // when
    reservationService.cancel(memberId, reservation.getId());

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CANCELED);
    assertThat(remaining()).isEqualTo(100);
    Payment payment = storedPaymentOf(reservation);
    assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CANCEL_REQUESTED);
    assertThat(payment.getCancelRequestedAt()).isNotNull();
  }

  @Test
  @DisplayName("다른 회원의 예약은 취소할 수 없다")
  void rejectsOthersReservation() {
    // given
    Reservation reservation = reserve(2);
    Long otherId =
        memberRepository.save(Member.create("other@example.com", "{bcrypt}hash")).getId();

    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.cancel(otherId, reservation.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.RESERVATION_NOT_FOUND));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(remaining()).isEqualTo(98);
  }

  @Test
  @DisplayName("같은 예약을 동시에 취소하면 하나만 취소하고 수량을 복구한다")
  void cancelsOnceWhenRequestedConcurrently() throws Exception {
    // given
    Reservation reservation = reserve(2);

    // when
    List<Throwable> results =
        runConcurrently(
            5,
            () -> catchThrowable(() -> reservationService.cancel(memberId, reservation.getId())));

    // then
    assertThat(results).filteredOn(Objects::isNull).hasSize(1);
    assertThat(results)
        .filteredOn(Objects::nonNull)
        .allSatisfy(hasErrorCode(ErrorCode.RESERVATION_NOT_CANCELABLE));
    assertThat(remaining()).isEqualTo(100);
  }

  @Test
  @DisplayName("결제를 시작한 예약은 취소를 거절한다")
  void rejectsCancelWhilePaymentStarts() throws Exception {
    // given
    Reservation reservation = reserve(2);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> paymentProcessor.start(memberId, reservation.getId()),
            () -> catchThrowable(() -> reservationService.cancel(memberId, reservation.getId())));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_IN_PROGRESS));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PAYMENT_IN_PROGRESS);
    assertThat(remaining()).isEqualTo(98);
  }

  @Test
  @DisplayName("결제 승인 반영 중에 들어온 취소는 결제까지 취소한다")
  void cancelsPaymentConfirmedByCompletionItWaitedFor() throws Exception {
    // given
    Reservation reservation = reserve(2);
    Payment payment = paymentProcessor.start(memberId, reservation.getId());

    // when
    runBlockedByOtherTransactionLock(
        transactionManager,
        jdbcTemplate,
        () -> paymentProcessor.complete(payment.getId(), PgResult.approve(APPROVED_AT)),
        () -> reservationService.cancel(memberId, reservation.getId()));

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CANCELED);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.CANCELED);
    assertThat(remaining()).isEqualTo(100);
  }

  @Test
  @DisplayName("결제 실패 반영 중에 들어온 취소는 결제 취소 없이 예약을 취소한다")
  void cancelsWithoutPaymentCancelAfterFailureItWaitedFor() throws Exception {
    // given
    Reservation reservation = reserve(2);
    Payment payment = paymentProcessor.start(memberId, reservation.getId());

    // when
    runBlockedByOtherTransactionLock(
        transactionManager,
        jdbcTemplate,
        () -> paymentProcessor.complete(payment.getId(), PgResult.decline("한도 초과")),
        () -> reservationService.cancel(memberId, reservation.getId()));

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CANCELED);
    assertThat(storedPaymentOf(reservation).getStatus()).isEqualTo(PaymentStatus.FAILED);
    assertThat(remaining()).isEqualTo(100);
    then(paymentGateway).should(never()).cancel(anyLong());
  }

  @Test
  @DisplayName("예약 행 락을 제한 시간 안에 획득하지 못하면 재고 혼잡 오류를 반환한다")
  void rejectsWhenReservationLockTimesOut() throws Exception {
    // given
    Reservation reservation = reserve(2);

    // when
    Throwable thrown =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () -> reservationRepository.findByIdForUpdate(reservation.getId()),
            () -> catchThrowable(() -> reservationService.cancel(memberId, reservation.getId())));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.STOCK_BUSY));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(remaining()).isEqualTo(98);
  }

  @Test
  @DisplayName("예약 취소는 다른 요청이 잠근 만료 대상 예약을 기다리지 않고 건너뛴다")
  void cancelSkipsOverdueReservationLockedByOthers() throws Exception {
    // given
    Reservation reservation = reserve(2);
    Reservation overdue = saveOverdue(1);

    // when
    runWhileOtherTransactionHoldsLock(
        transactionManager,
        () -> reservationRepository.findByIdForUpdate(overdue.getId()),
        () -> reservationService.cancel(memberId, reservation.getId()));

    // then
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CANCELED);
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.PENDING_PAYMENT);
    assertThat(remaining()).isEqualTo(99);
  }

  @Test
  @DisplayName("결제 기한이 지난 두 예약을 동시에 취소해도 교착 상태가 생기지 않는다")
  void cancelsOverdueReservationsWithoutDeadlock() throws Exception {
    // given
    Reservation first = saveOverdue(1);
    Reservation second = saveOverdue(1);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> reservationRepository.findByIdForUpdate(first.getId()),
            () -> catchThrowable(() -> reservationService.cancel(memberId, first.getId())),
            () -> reservationRepository.findByIdForUpdate(second.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.RESERVATION_NOT_CANCELABLE));
    assertThat(storedStatusOf(first)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(storedStatusOf(second)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remaining()).isEqualTo(100);
  }

  @Test
  @DisplayName("예약 취소 중에 들어온 결제는 거절한다")
  void rejectsPaymentWaitingForCancel() throws Exception {
    // given
    Reservation reservation = reserve(2);

    // when
    Throwable thrown =
        runBlockedByOtherTransactionLock(
            transactionManager,
            jdbcTemplate,
            () -> reservationService.cancel(memberId, reservation.getId()),
            () -> catchThrowable(() -> paymentService.pay(memberId, reservation.getId())));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.RESERVATION_NOT_PAYABLE));
    assertThat(storedStatusOf(reservation)).isEqualTo(ReservationStatus.CANCELED);
    assertThat(paymentRepository.count()).isZero();
  }

  @Test
  @DisplayName("예약 취소가 거절돼도 처리했던 예약 만료는 유지된다")
  void keepsExpiryWhenCancelIsRejected() {
    // given
    Reservation reservation = reserve(2);
    paymentProcessor.start(memberId, reservation.getId());
    Reservation overdue = saveOverdue(1);

    // when
    Throwable thrown =
        catchThrowable(() -> reservationService.cancel(memberId, reservation.getId()));

    // then
    assertThat(thrown).satisfies(hasErrorCode(ErrorCode.PAYMENT_IN_PROGRESS));
    assertThat(storedStatusOf(overdue)).isEqualTo(ReservationStatus.EXPIRED);
    assertThat(remaining()).isEqualTo(98);
  }

  private Reservation reserve(int quantity) {
    return reservationService.reserve(memberId, performance.getId(), quantity);
  }

  private Reservation confirmed(int quantity) {
    Reservation reservation = reserve(quantity);
    paymentService.pay(memberId, reservation.getId());
    return reservation;
  }

  private Reservation saveOverdue(int quantity) {
    Reservation saved =
        reservationRepository.save(
            Reservation.create(memberId, performance, quantity, now().minusMinutes(11)));
    tickets.assign(saved.getId(), tickets.take(performance.getId(), quantity));
    return saved;
  }

  private Payment storedPaymentOf(Reservation reservation) {
    return paymentRepository.findAll().stream()
        .filter(payment -> payment.getReservationId().equals(reservation.getId()))
        .findFirst()
        .orElseThrow();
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
