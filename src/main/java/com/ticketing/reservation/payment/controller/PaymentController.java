package com.ticketing.reservation.payment.controller;

import com.ticketing.reservation.global.web.ApiPaths;
import com.ticketing.reservation.payment.dto.PaymentResponse;
import com.ticketing.reservation.payment.service.PaymentService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(ApiPaths.V1 + "/reservations")
public class PaymentController {

  private final PaymentService paymentService;

  public PaymentController(PaymentService paymentService) {
    this.paymentService = paymentService;
  }

  @PostMapping("/{reservationId}/payment")
  public PaymentResponse pay(
      @AuthenticationPrincipal Jwt accessToken, @PathVariable Long reservationId) {
    return PaymentResponse.from(
        paymentService.pay(Long.valueOf(accessToken.getSubject()), reservationId));
  }
}
