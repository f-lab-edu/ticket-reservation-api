package com.ticketing.reservation.payment.repository;

import com.ticketing.reservation.payment.domain.Payment;
import org.springframework.data.jpa.repository.JpaRepository;

public interface PaymentRepository extends JpaRepository<Payment, Long> {}
