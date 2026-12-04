package com.ticketing.reservation.payment.gateway;

import java.time.LocalDateTime;
import java.util.Objects;

public record PgResult(boolean approved, LocalDateTime approvedAt, String failureReason) {

  public static PgResult approve(LocalDateTime approvedAt) {
    return new PgResult(true, Objects.requireNonNull(approvedAt), null);
  }

  public static PgResult decline(String failureReason) {
    return new PgResult(false, null, Objects.requireNonNull(failureReason));
  }
}
