package com.ticketing.reservation.payment.gateway;

import java.time.LocalDateTime;
import java.util.Objects;

public record PgResult(Status status, LocalDateTime approvedAt, String failureReason) {

  public enum Status {
    APPROVED,
    DECLINED,
    PROCESSING
  }

  public static PgResult approve(LocalDateTime approvedAt) {
    return new PgResult(Status.APPROVED, Objects.requireNonNull(approvedAt), null);
  }

  public static PgResult decline(String failureReason) {
    return new PgResult(Status.DECLINED, null, Objects.requireNonNull(failureReason));
  }

  public static PgResult processing() {
    return new PgResult(Status.PROCESSING, null, null);
  }
}
