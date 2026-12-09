package com.ticketing.reservation.payment.service;

import com.ticketing.reservation.payment.domain.PaymentStatus;
import com.ticketing.reservation.payment.repository.PaymentRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class PaymentSyncScheduler {

  private static final Logger log = LoggerFactory.getLogger(PaymentSyncScheduler.class);

  private final PaymentRepository paymentRepository;
  private final PaymentProcessor paymentProcessor;
  private final PaymentService paymentService;
  private final Clock clock;

  public PaymentSyncScheduler(
      PaymentRepository paymentRepository,
      PaymentProcessor paymentProcessor,
      PaymentService paymentService,
      Clock clock) {
    this.paymentRepository = paymentRepository;
    this.paymentProcessor = paymentProcessor;
    this.paymentService = paymentService;
    this.clock = clock;
  }

  @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
  public void sync() {
    syncDue(PaymentStatus.IN_PROGRESS, "sync payment result", paymentService::syncResult);
    syncDue(PaymentStatus.CANCEL_REQUESTED, "cancel payment", paymentService::cancel);
  }

  private void syncDue(PaymentStatus status, String action, Consumer<Long> task) {
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    paymentRepository
        .findIdsDueForSync(status, now)
        .forEach(paymentId -> run(action, paymentId, status, task));
  }

  private void run(String action, Long paymentId, PaymentStatus status, Consumer<Long> task) {
    try {
      if (paymentProcessor.tryOccupyForSync(paymentId, status)) {
        task.accept(paymentId);
      }
    } catch (RuntimeException e) {
      log.error("Failed to {}: paymentId={}", action, paymentId, e);
    }
  }
}
