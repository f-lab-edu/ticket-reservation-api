package com.ticketing.reservation.integration.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.ticketing.reservation.integration.TestcontainersConfiguration;
import com.ticketing.reservation.payment.gateway.MockPaymentGateway;
import com.ticketing.reservation.payment.gateway.PgCancelResult;
import com.ticketing.reservation.payment.gateway.PgPaymentNotFoundException;
import com.ticketing.reservation.payment.gateway.PgResult;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

class MockPaymentGatewayTest {

  private static final ZoneId ZONE = ZoneId.of("Asia/Seoul");
  private static final LocalDateTime PAID_AT = LocalDateTime.of(2026, 12, 6, 10, 0);
  private static final LocalDateTime LATER = PAID_AT.plusMinutes(1);
  private static final Long PAYMENT_ID = 1L;

  private static final GenericContainer<?> REDIS = TestcontainersConfiguration.newRedisContainer();

  private static LettuceConnectionFactory connectionFactory;
  private static StringRedisTemplate redisTemplate;

  @BeforeAll
  static void startRedis() {
    REDIS.start();
    connectionFactory =
        new LettuceConnectionFactory(
            REDIS.getHost(), REDIS.getMappedPort(TestcontainersConfiguration.REDIS_PORT));
    connectionFactory.afterPropertiesSet();
    redisTemplate = new StringRedisTemplate(connectionFactory);
  }

  @AfterAll
  static void stopRedis() {
    connectionFactory.destroy();
    REDIS.stop();
  }

  @BeforeEach
  void setUp() {
    try (RedisConnection connection = connectionFactory.getConnection()) {
      connection.serverCommands().flushAll();
    }
  }

  @Test
  @DisplayName("다른 서버에서 조회해도 결제 당시의 승인 결과를 돌려준다")
  void inquiresPaymentFromAnotherServer() {
    // given
    MockPaymentGateway server1 = gatewayAt(PAID_AT);
    MockPaymentGateway server2 = gatewayAt(LATER);
    server1.pay(PAYMENT_ID, 100_000L);

    // when
    PgResult result = server2.inquire(PAYMENT_ID);

    // then
    assertThat(result).isEqualTo(PgResult.approve(PAID_AT));
  }

  @Test
  @DisplayName("결제하지 않은 결제는 조회할 수 없다")
  void rejectsInquiryOfUnknownPayment() {
    // when
    Throwable thrown = catchThrowable(() -> gatewayAt(PAID_AT).inquire(PAYMENT_ID));

    // then
    assertThat(thrown).isInstanceOf(PgPaymentNotFoundException.class);
  }

  @Test
  @DisplayName("결제한 결제는 취소할 수 있다")
  void cancelsPayment() {
    // given
    gatewayAt(PAID_AT).pay(PAYMENT_ID, 100_000L);

    // when & then
    assertThat(gatewayAt(LATER).cancel(PAYMENT_ID).canceledAt()).isEqualTo(LATER);
  }

  @Test
  @DisplayName("결제하지 않은 결제는 취소할 수 없다")
  void rejectsCancelOfUnknownPayment() {
    // when
    Throwable thrown = catchThrowable(() -> gatewayAt(PAID_AT).cancel(PAYMENT_ID));

    // then
    assertThat(thrown).isInstanceOf(PgPaymentNotFoundException.class);
  }

  @Test
  @DisplayName("같은 결제를 다시 요청하면 처음 승인 결과를 돌려준다")
  void returnsFirstResultForDuplicatePayment() {
    // given
    gatewayAt(PAID_AT).pay(PAYMENT_ID, 100_000L);

    // when
    PgResult result = gatewayAt(LATER).pay(PAYMENT_ID, 100_000L);

    // then
    assertThat(result).isEqualTo(PgResult.approve(PAID_AT));
  }

  @Test
  @DisplayName("취소한 결제를 다시 취소하면 처음 취소 결과를 돌려준다")
  void returnsFirstResultForDuplicateCancel() {
    // given
    gatewayAt(PAID_AT).pay(PAYMENT_ID, 100_000L);
    gatewayAt(LATER).cancel(PAYMENT_ID);

    // when
    PgCancelResult result = gatewayAt(LATER.plusMinutes(1)).cancel(PAYMENT_ID);

    // then
    assertThat(result.canceledAt()).isEqualTo(LATER);
  }

  private static MockPaymentGateway gatewayAt(LocalDateTime now) {
    return new MockPaymentGateway(redisTemplate, Clock.fixed(now.atZone(ZONE).toInstant(), ZONE));
  }
}
