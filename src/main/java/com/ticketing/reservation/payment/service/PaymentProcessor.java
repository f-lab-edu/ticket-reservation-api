package com.ticketing.reservation.payment.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentCompletion;
import com.ticketing.reservation.payment.domain.PaymentStatus;
import com.ticketing.reservation.payment.gateway.PgResult;
import com.ticketing.reservation.payment.repository.PaymentRepository;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PaymentProcessor {

  public static final Duration LATE_ADMISSION_PERIOD = Duration.ofMinutes(10);

  private final ReservationRepository reservationRepository;
  private final PaymentRepository paymentRepository;
  private final PerformanceRepository performanceRepository;
  private final Clock clock;

  public PaymentProcessor(
      ReservationRepository reservationRepository,
      PaymentRepository paymentRepository,
      PerformanceRepository performanceRepository,
      Clock clock) {
    this.reservationRepository = reservationRepository;
    this.paymentRepository = paymentRepository;
    this.performanceRepository = performanceRepository;
    this.clock = clock;
  }

  @Transactional
  public Payment start(Long memberId, Long reservationId) {
    Long performanceId =
        reservationRepository
            .findPerformanceIdByIdAndMemberId(reservationId, memberId)
            .orElseThrow(() -> new BusinessException(ErrorCode.RESERVATION_NOT_FOUND));
    try {
      lockPerformanceShared(performanceId);
    } catch (PessimisticLockingFailureException e) {
      throw new BusinessException(ErrorCode.STOCK_BUSY);
    }
    Reservation reservation = reservationRepository.findByIdForUpdate(reservationId).orElseThrow();
    LocalDateTime now = now();
    reservation.startPayment(now);
    return paymentRepository.save(Payment.start(reservation, now));
  }

  @Transactional
  public PaymentCompletion complete(Long paymentId, PgResult result) {
    Long reservationId = paymentRepository.findReservationIdById(paymentId).orElseThrow();
    lockPerformanceShared(reservationRepository.findPerformanceIdById(reservationId).orElseThrow());
    Reservation reservation = reservationRepository.findByIdForUpdate(reservationId).orElseThrow();
    Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
    if (payment.getStatus() != PaymentStatus.IN_PROGRESS
        || result.status() == PgResult.Status.PROCESSING) {
      return new PaymentCompletion(payment, reservation.getStatus(), false);
    }
    LocalDateTime checkedAt = now();
    if (result.status() == PgResult.Status.DECLINED) {
      reservation.failPayment();
      payment.fail(result.failureReason(), checkedAt);
    } else if (isWithinAdmissionPeriod(reservation, checkedAt)) {
      reservation.confirmPayment();
      payment.succeed(result.approvedAt(), checkedAt);
    } else {
      reservation.failPayment();
      payment.requestCancel(result.approvedAt(), checkedAt);
    }
    return new PaymentCompletion(
        payment, reservation.getStatus(), payment.getStatus() == PaymentStatus.CANCEL_REQUESTED);
  }

  @Transactional
  public void markCanceled(Long paymentId, LocalDateTime canceledAt) {
    Payment payment = paymentRepository.findByIdForUpdate(paymentId).orElseThrow();
    if (payment.getStatus() == PaymentStatus.CANCEL_REQUESTED) {
      payment.cancel(canceledAt);
    }
  }

  @Transactional
  public boolean tryOccupyForSync(Long paymentId, PaymentStatus status) {
    LocalDateTime now = now();
    LocalDateTime nextSyncAt = now.plus(Payment.SYNC_DELAY);
    return paymentRepository.updateNextSyncAtIfDue(paymentId, status, now, nextSyncAt) == 1;
  }

  @Transactional(readOnly = true)
  public long amountOf(Long paymentId) {
    return paymentRepository.findById(paymentId).orElseThrow().getAmount();
  }

  // 예약 상태 변경 시 외래 키 검사 과정에서 공연 행에 공유 락이 걸리므로, 공연 정보 수정과의 데드락이 발생하지 않도록 다른 요청처럼 공연 락을 먼저 잡는다.
  private void lockPerformanceShared(Long performanceId) {
    performanceRepository.findByIdForShare(performanceId).orElseThrow();
  }

  private boolean isWithinAdmissionPeriod(Reservation reservation, LocalDateTime checkedAt) {
    return checkedAt.isBefore(
        performanceRepository
            .findById(reservation.getPerformanceId())
            .orElseThrow()
            .getPerformanceAt()
            .plus(LATE_ADMISSION_PERIOD));
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }
}
