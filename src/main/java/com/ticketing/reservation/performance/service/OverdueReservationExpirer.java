package com.ticketing.reservation.performance.service;

import java.time.LocalDateTime;

public interface OverdueReservationExpirer {

  void expireOverdue(Long performanceId, LocalDateTime now);

  void expireOverdueSkipLocked(Long performanceId, LocalDateTime now);

  boolean expireOverdueBatch(Long performanceId, LocalDateTime now);
}
