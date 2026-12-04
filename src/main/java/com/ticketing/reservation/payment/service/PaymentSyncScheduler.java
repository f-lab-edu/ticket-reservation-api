package com.ticketing.reservation.payment.service;

import com.ticketing.reservation.payment.domain.PaymentStatus;
import com.ticketing.reservation.payment.repository.PaymentRepository;
import java.time.Clock;
import java.time.Duration;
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

  public static final Duration SYNC_DELAY = Duration.ofMinutes(1);

  private static final Logger log = LoggerFactory.getLogger(PaymentSyncScheduler.class);

  private final PaymentRepository paymentRepository;
  private final PaymentService paymentService;
  private final Clock clock;

  public PaymentSyncScheduler(
      PaymentRepository paymentRepository, PaymentService paymentService, Clock clock) {
    this.paymentRepository = paymentRepository;
    this.paymentService = paymentService;
    this.clock = clock;
  }

  @Scheduled(fixedDelay = 10, timeUnit = TimeUnit.SECONDS)
  public void sync() {
    LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    paymentRepository
        .findInProgressIdsRequestedBefore(now.minus(SYNC_DELAY))
        .forEach(paymentId -> run("sync payment result", paymentId, paymentService::syncResult));
    paymentRepository
        .findIdsByStatus(PaymentStatus.CANCEL_REQUESTED)
        .forEach(paymentId -> run("cancel payment", paymentId, paymentService::cancel));
  }

  private void run(String action, Long paymentId, Consumer<Long> task) {
    try {
      task.accept(paymentId);
    } catch (RuntimeException e) {
      log.error("Failed to {}: paymentId={}", action, paymentId, e);
    }
  }
}
