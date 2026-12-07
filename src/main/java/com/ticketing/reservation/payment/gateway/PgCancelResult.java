package com.ticketing.reservation.payment.gateway;

import java.time.LocalDateTime;
import java.util.Objects;

public record PgCancelResult(LocalDateTime canceledAt) {

  public PgCancelResult {
    Objects.requireNonNull(canceledAt);
  }
}
