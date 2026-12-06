package com.ticketing.reservation.payment.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentCompletion;
import com.ticketing.reservation.payment.domain.PaymentStatus;
import com.ticketing.reservation.payment.gateway.PaymentGateway;
import com.ticketing.reservation.payment.gateway.PgCancelResult;
import com.ticketing.reservation.payment.gateway.PgPaymentNotFoundException;
import com.ticketing.reservation.payment.gateway.PgResult;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PaymentService {

  private static final Logger log = LoggerFactory.getLogger(PaymentService.class);

  private final PaymentProcessor paymentProcessor;
  private final PaymentGateway paymentGateway;

  public PaymentService(PaymentProcessor paymentProcessor, PaymentGateway paymentGateway) {
    this.paymentProcessor = paymentProcessor;
    this.paymentGateway = paymentGateway;
  }

  public PaymentCompletion pay(Long memberId, Long reservationId) {
    Payment payment = paymentProcessor.start(memberId, reservationId);
    PgResult result = request(payment);
    PaymentCompletion completion = complete(payment, result);
    Payment completed = completion.payment();
    return switch (completed.getStatus()) {
      case SUCCEEDED -> completion;
      case FAILED ->
          throw new BusinessException(
              ErrorCode.PAYMENT_FAILED, Map.of("failureReason", completed.getFailureReason()));
      case CANCEL_REQUESTED, CANCELED -> throw new BusinessException(ErrorCode.PAYMENT_CANCELED);
      case IN_PROGRESS -> throw new BusinessException(ErrorCode.PAYMENT_RESULT_UNKNOWN);
    };
  }

  public void syncResult(Long paymentId) {
    PgResult result = inquireOrRequestAgain(paymentId);
    paymentProcessor.complete(paymentId, result);
  }

  private PgResult inquireOrRequestAgain(Long paymentId) {
    try {
      return paymentGateway.inquire(paymentId);
    } catch (PgPaymentNotFoundException e) {
      log.warn("Payment not found in PG, requesting again: paymentId={}", paymentId);
      return paymentGateway.pay(paymentId, paymentProcessor.amountOf(paymentId));
    }
  }

  public void cancel(Long paymentId) {
    PgCancelResult result = paymentGateway.cancel(paymentId);
    paymentProcessor.markCanceled(paymentId, result.canceledAt());
  }

  private PgResult request(Payment payment) {
    try {
      return paymentGateway.pay(payment.getId(), payment.getAmount());
    } catch (RuntimeException e) {
      log.error("Payment result unknown: paymentId={}", payment.getId(), e);
      throw new BusinessException(ErrorCode.PAYMENT_RESULT_UNKNOWN, e);
    }
  }

  private PaymentCompletion complete(Payment payment, PgResult result) {
    PaymentCompletion completion;
    try {
      completion = paymentProcessor.complete(payment.getId(), result);
    } catch (RuntimeException e) {
      log.error(
          "Failed to record payment result: paymentId={}, status={}",
          payment.getId(),
          result.status(),
          e);
      throw new BusinessException(ErrorCode.PAYMENT_RESULT_UNKNOWN, e);
    }
    try {
      cancelIfRequested(completion.payment());
    } catch (RuntimeException e) {
      log.error("Failed to cancel payment: paymentId={}", payment.getId(), e);
    }
    return completion;
  }

  private void cancelIfRequested(Payment payment) {
    if (payment.getStatus() == PaymentStatus.CANCEL_REQUESTED) {
      cancel(payment.getId());
    }
  }
}
