package com.ticketing.reservation.performance.domain;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

@Entity
public class Ticket {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private Long performanceId;

  private Long reservationId;

  protected Ticket() {}

  public Long getId() {
    return id;
  }

  public Long getPerformanceId() {
    return performanceId;
  }

  public Long getReservationId() {
    return reservationId;
  }
}
