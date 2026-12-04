package com.ticketing.reservation.payment.gateway;

public interface PaymentGateway {

  PgResult pay(Long paymentId, long amount);

  PgResult inquire(Long paymentId);

  PgCancelResult cancel(Long paymentId);
}
