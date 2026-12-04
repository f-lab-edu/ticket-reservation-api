package com.ticketing.reservation.payment.repository;

import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Payment p where p.id = :id")
  Optional<Payment> findByIdForUpdate(@Param("id") Long id);

  @Query("select p.reservationId from Payment p where p.id = :id")
  Optional<Long> findReservationIdById(@Param("id") Long id);

  @Query(
      """
      select p.id from Payment p
      where p.status = IN_PROGRESS
        and p.requestedAt <= :requestedBefore
      order by p.id
      """)
  List<Long> findInProgressIdsRequestedBefore(
      @Param("requestedBefore") LocalDateTime requestedBefore);

  @Query("select p.id from Payment p where p.status = :status order by p.id")
  List<Long> findIdsByStatus(@Param("status") PaymentStatus status);
}
