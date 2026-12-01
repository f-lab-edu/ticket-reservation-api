package com.ticketing.reservation.performance.domain;

import com.ticketing.reservation.global.error.ErrorCode;
import com.ticketing.reservation.global.error.RejectedRequestException;
import jakarta.persistence.Embeddable;
import java.time.LocalDateTime;

@Embeddable
public record SalePeriod(LocalDateTime saleStartAt, LocalDateTime saleEndAt) {

  public SalePeriod {
    if (!saleEndAt.isAfter(saleStartAt)) {
      throw new RejectedRequestException(ErrorCode.INVALID_SALE_PERIOD);
    }
  }

  public boolean isOnSale(LocalDateTime now) {
    return !now.isBefore(saleStartAt) && now.isBefore(saleEndAt);
  }
}
