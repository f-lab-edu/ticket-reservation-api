package com.ticketing.reservation.payment.service;

import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.repository.PaymentRepository;
import com.ticketing.reservation.reservation.service.PaymentCanceler;
import java.time.LocalDateTime;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ReservationPaymentCanceler implements PaymentCanceler {

  private final PaymentRepository paymentRepository;
  private final PaymentService paymentService;

  public ReservationPaymentCanceler(
      PaymentRepository paymentRepository, PaymentService paymentService) {
    this.paymentRepository = paymentRepository;
    this.paymentService = paymentService;
  }

  @Override
  @Transactional(propagation = Propagation.MANDATORY)
  public Long markCancelRequested(Long reservationId, LocalDateTime now) {
    Payment payment =
        paymentRepository.findSucceededByReservationIdForUpdate(reservationId).orElseThrow();
    payment.requestCancelOfSucceeded(now);
    return payment.getId();
  }

  @Override
  public void cancel(Long paymentId) {
    paymentService.cancel(paymentId);
  }
}
