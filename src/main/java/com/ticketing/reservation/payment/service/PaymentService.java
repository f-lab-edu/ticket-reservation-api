package com.ticketing.reservation.payment.service;

import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentCompletion;
import com.ticketing.reservation.payment.gateway.PaymentGateway;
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
      case IN_PROGRESS ->
          throw new IllegalStateException("결제 결과가 반영되지 않았습니다: id=" + completed.getId());
    };
  }

  private PgResult request(Payment payment) {
    try {
      return paymentGateway.pay(payment.getId(), payment.getAmount());
    } catch (RuntimeException e) {
      // TODO: PG 결과 조회 API로 동기화 필요 (승인이면 확정, 실패·거래 없음이면 결제 실패 처리, 조회 실패면 재시도)
      log.error("Payment result unknown: paymentId={}", payment.getId(), e);
      throw new BusinessException(ErrorCode.PAYMENT_RESULT_UNKNOWN, e);
    }
  }

  private PaymentCompletion complete(Payment payment, PgResult result) {
    try {
      return paymentProcessor.complete(payment.getId(), result);
    } catch (RuntimeException e) {
      // TODO: PG 결과 조회 API로 동기화 필요
      log.error(
          "Failed to record payment result: paymentId={}, approved={}",
          payment.getId(),
          result.approved(),
          e);
      throw new BusinessException(ErrorCode.PAYMENT_RESULT_UNKNOWN, e);
    }
  }
}
