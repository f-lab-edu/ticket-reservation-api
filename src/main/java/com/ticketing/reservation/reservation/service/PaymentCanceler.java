package com.ticketing.reservation.reservation.service;

import java.time.LocalDateTime;

public interface PaymentCanceler {

  Long markCancelRequested(Long reservationId, LocalDateTime now);

  void cancel(Long paymentId);
}
