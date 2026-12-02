package com.ticketing.reservation.payment.gateway;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Component;

@Component
public class MockPaymentGateway implements PaymentGateway {

  private final Clock clock;

  public MockPaymentGateway(Clock clock) {
    this.clock = clock;
  }

  @Override
  public PgResult pay(Long paymentId, long amount) {
    return PgResult.approve(LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS));
  }
}
