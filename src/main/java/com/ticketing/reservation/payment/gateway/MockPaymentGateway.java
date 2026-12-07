package com.ticketing.reservation.payment.gateway;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class MockPaymentGateway implements PaymentGateway {

  private static final String KEY_PREFIX = "mock-pg:payment:";
  private static final String CANCEL_KEY_PREFIX = "mock-pg:cancel:";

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
    return Boolean.TRUE.equals(saved) ? PgResult.approve(approvedAt) : inquire(paymentId);
  }

  @Override
  public PgResult inquire(Long paymentId) {
    return PgResult.approve(approvedAtOf(paymentId));
  }

  @Override
  public PgCancelResult cancel(Long paymentId) {
    approvedAtOf(paymentId);
    LocalDateTime canceledAt = now();
    Boolean saved =
        redisTemplate.opsForValue().setIfAbsent(cancelKey(paymentId), canceledAt.toString());
    return new PgCancelResult(Boolean.TRUE.equals(saved) ? canceledAt : canceledAtOf(paymentId));
  }

  private LocalDateTime canceledAtOf(Long paymentId) {
    String canceledAt = redisTemplate.opsForValue().get(cancelKey(paymentId));
    if (canceledAt == null) {
      throw new IllegalStateException("결제 취소 결과를 찾을 수 없습니다. paymentId=" + paymentId);
    }
    return LocalDateTime.parse(canceledAt);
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

  private static String cancelKey(Long paymentId) {
    return CANCEL_KEY_PREFIX + paymentId;
  }
}
