package com.ticketing.reservation.reservation.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("reservation.expiry")
public record ReservationExpiryProperties(int batchSize) {

  public ReservationExpiryProperties {
    if (batchSize <= 0) {
      throw new IllegalArgumentException("reservation.expiry.batch-size는 0보다 커야 합니다.");
    }
  }
}
