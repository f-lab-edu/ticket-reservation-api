package com.ticketing.reservation.payment.domain;

import com.ticketing.reservation.reservation.domain.Reservation;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

@Entity
public class Payment {

  public static final Duration SYNC_DELAY = Duration.ofMinutes(1);

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  private Long reservationId;

  private long amount;

  @Enumerated(EnumType.STRING)
  private PaymentStatus status;

  private String failureReason;

  private LocalDateTime requestedAt;

  private LocalDateTime approvedAt;

  private LocalDateTime completedAt;

  private LocalDateTime cancelRequestedAt;

  private LocalDateTime canceledAt;

  private LocalDateTime nextSyncAt;

  protected Payment() {}

  private Payment(Long reservationId, long amount, LocalDateTime requestedAt) {
    this.reservationId = reservationId;
    this.amount = amount;
    this.status = PaymentStatus.IN_PROGRESS;
    this.requestedAt = requestedAt.truncatedTo(ChronoUnit.MICROS);
    this.nextSyncAt = this.requestedAt.plus(SYNC_DELAY);
  }

  public static Payment start(Reservation reservation, LocalDateTime now) {
    return new Payment(reservation.getId(), reservation.getTotalPrice(), now);
  }

  public void succeed(LocalDateTime approvedAt, LocalDateTime now) {
    complete(PaymentStatus.SUCCEEDED, now);
    this.approvedAt = approvedAt.truncatedTo(ChronoUnit.MICROS);
  }

  public void fail(String failureReason, LocalDateTime now) {
    complete(PaymentStatus.FAILED, now);
    this.failureReason = failureReason;
  }

  public void requestCancel(LocalDateTime approvedAt, LocalDateTime now) {
    complete(PaymentStatus.CANCEL_REQUESTED, now);
    this.approvedAt = approvedAt.truncatedTo(ChronoUnit.MICROS);
    this.cancelRequestedAt = now.truncatedTo(ChronoUnit.MICROS);
    this.nextSyncAt = this.cancelRequestedAt.plus(SYNC_DELAY);
  }

  public void requestCancelOfSucceeded(LocalDateTime now) {
    if (status != PaymentStatus.SUCCEEDED) {
      throw new IllegalStateException("성공한 결제만 취소를 요청할 수 있습니다: id=" + id);
    }
    this.status = PaymentStatus.CANCEL_REQUESTED;
    this.cancelRequestedAt = now.truncatedTo(ChronoUnit.MICROS);
    this.nextSyncAt = this.cancelRequestedAt.plus(SYNC_DELAY);
  }

  public void cancel(LocalDateTime canceledAt) {
    if (status != PaymentStatus.CANCEL_REQUESTED) {
      throw new IllegalStateException("취소 요청한 결제만 취소할 수 있습니다: id=" + id);
    }
    this.status = PaymentStatus.CANCELED;
    this.canceledAt = canceledAt.truncatedTo(ChronoUnit.MICROS);
  }

  private void complete(PaymentStatus result, LocalDateTime now) {
    if (status != PaymentStatus.IN_PROGRESS) {
      throw new IllegalStateException("진행 중인 결제만 결과를 반영할 수 있습니다: id=" + id);
    }
    this.status = result;
    this.completedAt = now.truncatedTo(ChronoUnit.MICROS);
  }

  public Long getId() {
    return id;
  }

  public Long getReservationId() {
    return reservationId;
  }

  public long getAmount() {
    return amount;
  }

  public PaymentStatus getStatus() {
    return status;
  }

  public String getFailureReason() {
    return failureReason;
  }

  public LocalDateTime getRequestedAt() {
    return requestedAt;
  }

  public LocalDateTime getApprovedAt() {
    return approvedAt;
  }

  public LocalDateTime getCompletedAt() {
    return completedAt;
  }

  public LocalDateTime getCancelRequestedAt() {
    return cancelRequestedAt;
  }

  public LocalDateTime getCanceledAt() {
    return canceledAt;
  }
}
