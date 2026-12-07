package com.ticketing.reservation.payment.gateway;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class MockPaymentGateway implements PaymentGateway {

  private static final String KEY_PREFIX = "mock-pg:payment:";

  private final StringRedisTemplate redisTemplate;
  private final Clock clock;

  public MockPaymentGateway(StringRedisTemplate redisTemplate, Clock clock) {
    this.redisTemplate = redisTemplate;
    this.clock = clock;
  }

  @Override
  public PgResult pay(Long paymentId, long amount) {
    LocalDateTime approvedAt = now();
    Boolean saved = redisTemplate.opsForValue().setIfAbsent(key(paymentId), approvedAt.toString());
    if (!Boolean.TRUE.equals(saved)) {
      return inquire(paymentId);
    }
    return PgResult.approve(approvedAt);
  }

  @Override
  public PgResult inquire(Long paymentId) {
    return PgResult.approve(approvedAtOf(paymentId));
  }

  @Override
  public PgCancelResult cancel(Long paymentId) {
    approvedAtOf(paymentId);
    return new PgCancelResult(now());
  }

  private LocalDateTime approvedAtOf(Long paymentId) {
    String approvedAt = redisTemplate.opsForValue().get(key(paymentId));
    if (approvedAt == null) {
      throw new PgPaymentNotFoundException(paymentId);
    }
    return LocalDateTime.parse(approvedAt);
  }

  private LocalDateTime now() {
    return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
  }

  private static String key(Long paymentId) {
    return KEY_PREFIX + paymentId;
  }
}
