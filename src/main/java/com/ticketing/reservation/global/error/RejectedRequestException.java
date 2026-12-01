package com.ticketing.reservation.global.error;

import java.util.Map;

public class RejectedRequestException extends BusinessException {

  public RejectedRequestException(ErrorCode errorCode) {
    super(errorCode);
  }

  public RejectedRequestException(ErrorCode errorCode, Map<String, Object> properties) {
    super(errorCode, properties);
  }
}
