package com.ticketing.reservation.payment.controller;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.ticketing.reservation.auth.config.AuthProperties;
import com.ticketing.reservation.auth.config.JwtConfig;
import com.ticketing.reservation.auth.repository.RefreshTokenRepository;
import com.ticketing.reservation.auth.token.AccessTokenProvider;
import com.ticketing.reservation.global.config.SecurityConfig;
import com.ticketing.reservation.global.error.BusinessException;
import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.member.domain.Member;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentCompletion;
import com.ticketing.reservation.payment.service.PaymentService;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

@WebMvcTest(PaymentController.class)
@Import({SecurityConfig.class, JwtConfig.class})
class PaymentControllerTest {

  private static final long MEMBER_ID = 7L;
  private static final LocalDateTime NOW = LocalDateTime.parse("2026-12-05T12:01:00.123456");

  @Autowired private MockMvc mockMvc;
  @Autowired private JwtEncoder jwtEncoder;
  @Autowired private AuthProperties properties;

  @MockitoBean private PaymentService paymentService;
  @MockitoBean private RefreshTokenRepository refreshTokenRepository;

  private String memberToken;

  @BeforeEach
  void setUp() {
    Member member = Member.create("member@example.com", "{bcrypt}hash");
    ReflectionTestUtils.setField(member, "id", MEMBER_ID);
    memberToken =
        new AccessTokenProvider(jwtEncoder, properties, Clock.systemUTC()).issue(member, "family");
  }

  @Test
  @DisplayName("결제에 성공하면 200과 결제 정보, 예약 상태를 반환한다")
  void returnsOkWhenApproved() throws Exception {
    // given
    given(paymentService.pay(MEMBER_ID, 10L))
        .willReturn(new PaymentCompletion(succeededPayment(), ReservationStatus.CONFIRMED, false));

    // when
    ResultActions result = pay(memberToken);

    // then
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value(100))
        .andExpect(jsonPath("$.reservationId").value(10))
        .andExpect(jsonPath("$.amount").value(100000))
        .andExpect(jsonPath("$.status").value("SUCCEEDED"))
        .andExpect(jsonPath("$.reservationStatus").value("CONFIRMED"))
        .andExpect(jsonPath("$.paidAt").value("2026-12-05T12:01:00.123456"));
  }

  @Test
  @DisplayName("결제가 실패하면 402와 오류 코드, 실패 사유를 반환한다")
  void returnsPaymentRequiredWhenDeclined() throws Exception {
    // given
    given(paymentService.pay(anyLong(), anyLong()))
        .willThrow(
            new BusinessException(ErrorCode.PAYMENT_FAILED, Map.of("failureReason", "한도 초과")));

    // when
    ResultActions result = pay(memberToken);

    // then
    result
        .andExpect(status().isPaymentRequired())
        .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("PAYMENT_FAILED"))
        .andExpect(jsonPath("$.failureReason").value("한도 초과"));
  }

  private ResultActions pay(String token) throws Exception {
    return mockMvc.perform(
        post("/api/v1/reservations/10/payment")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
  }

  private static Payment succeededPayment() {
    Reservation reservation = Reservation.create(MEMBER_ID, performance(), 2, NOW.minusMinutes(1));
    ReflectionTestUtils.setField(reservation, "id", 10L);
    Payment payment = Payment.start(reservation, NOW);
    payment.succeed(NOW, NOW.plusSeconds(1));
    ReflectionTestUtils.setField(payment, "id", 100L);
    return payment;
  }

  private static Performance performance() {
    Performance performance =
        Performance.create(
            new PerformanceInfo(
                "공연",
                "공연장",
                LocalDateTime.parse("2026-12-20T19:00:00"),
                50_000,
                LocalDateTime.parse("2026-12-01T10:00:00"),
                LocalDateTime.parse("2026-12-19T18:00:00")),
            100,
            LocalDateTime.parse("2026-11-12T12:00:00"));
    ReflectionTestUtils.setField(performance, "id", 1L);
    return performance;
  }
}
