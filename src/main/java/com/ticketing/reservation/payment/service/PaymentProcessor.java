package com.ticketing.reservation.payment.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentCompletion;
import com.ticketing.reservation.payment.gateway.PgResult;
import com.ticketing.reservation.payment.repository.PaymentRepository;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.repository.ReservationRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class PaymentProcessor {

  private final ReservationRepository reservationRepository;
  private final PaymentRepository paymentRepository;
  private final Clock clock;

  public PaymentProcessor(
      ReservationRepository reservationRepository,
      PaymentRepository paymentRepository,
      Clock clock) {
    this.reservationRepository = reservationRepository;
    this.paymentRepository = paymentRepository;
    this.clock = clock;
  }

  @Transactional
  public Payment start(Long memberId, Long reservationId) {
    if (!reservationRepository.existsByIdAndMemberId(reservationId, memberId)) {
      throw new BusinessException(ErrorCode.RESERVATION_NOT_FOUND);
    }
    Reservation reservation = reservationRepository.findByIdForUpdate(reservationId).orElseThrow();
    LocalDateTime now = now();
    reservation.startPayment(now);
    return paymentRepository.save(Payment.start(reservation, now));
  }

  @Transactional
  public PaymentCompletion complete(Long paymentId, PgResult result) {
    Payment payment = paymentRepository.findById(paymentId).orElseThrow();
    Reservation reservation =
        reservationRepository.findByIdForUpdate(payment.getReservationId()).orElseThrow();
    LocalDateTime now = now();
    if (result.approved()) {
      reservation.confirmPayment();
      payment.succeed(result.approvedAt(), now);
    } else {
      reservation.failPayment();
      payment.fail(result.failureReason(), now);
    }
    return new PaymentCompletion(payment, reservation.getStatus());
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }
}
