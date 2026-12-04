package com.ticketing.reservation.payment.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentCompletion;
import com.ticketing.reservation.payment.domain.PaymentStatus;
import com.ticketing.reservation.reservation.domain.ReservationStatus;
import java.time.LocalDateTime;

public record PaymentResponse(
    Long id,
    Long reservationId,
    long amount,
    PaymentStatus status,
    ReservationStatus reservationStatus,
    @JsonFormat(pattern = "uuuu-MM-dd'T'HH:mm:ss.SSSSSS") LocalDateTime paidAt) {

  public static PaymentResponse from(PaymentCompletion completion) {
    Payment payment = completion.payment();
    return new PaymentResponse(
        payment.getId(),
        payment.getReservationId(),
        payment.getAmount(),
        payment.getStatus(),
        completion.reservationStatus(),
        payment.getApprovedAt());
  }
}
