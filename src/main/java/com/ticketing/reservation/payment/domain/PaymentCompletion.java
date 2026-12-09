package com.ticketing.reservation.payment.domain;

import com.ticketing.reservation.reservation.domain.ReservationStatus;

public record PaymentCompletion(
    Payment payment, ReservationStatus reservationStatus, boolean cancelRequested) {}
