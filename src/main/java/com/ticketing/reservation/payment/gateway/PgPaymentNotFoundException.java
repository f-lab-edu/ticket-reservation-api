package com.ticketing.reservation.payment.gateway;

public class PgPaymentNotFoundException extends RuntimeException {

  public PgPaymentNotFoundException(Long paymentId) {
    super("PG에 결제가 존재하지 않습니다: paymentId=" + paymentId);
  }
}
