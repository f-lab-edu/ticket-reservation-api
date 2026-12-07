package com.ticketing.reservation.reservation.domain;

public enum ReservationStatus {
  PENDING_PAYMENT,
  PAYMENT_IN_PROGRESS,
  CONFIRMED,
  EXPIRED,
  CANCELED
}
