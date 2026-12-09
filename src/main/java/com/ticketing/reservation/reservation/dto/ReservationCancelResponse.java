package com.ticketing.reservation.reservation.dto;

import com.ticketing.reservation.reservation.domain.Reservation;
import com.ticketing.reservation.reservation.domain.ReservationStatus;

public record ReservationCancelResponse(Long id, ReservationStatus status) {

  public static ReservationCancelResponse from(Reservation reservation) {
    return new ReservationCancelResponse(reservation.getId(), reservation.getStatus());
  }
}
