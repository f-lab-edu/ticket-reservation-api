package com.ticketing.reservation.payment.repository;

import com.ticketing.reservation.payment.domain.Payment;
import com.ticketing.reservation.payment.domain.PaymentStatus;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Payment p where p.id = :id")
  Optional<Payment> findByIdForUpdate(@Param("id") Long id);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Payment p where p.reservationId = :reservationId and p.status = SUCCEEDED")
  Optional<Payment> findSucceededByReservationIdForUpdate(
      @Param("reservationId") Long reservationId);

  @Query("select p.reservationId from Payment p where p.id = :id")
  Optional<Long> findReservationIdById(@Param("id") Long id);

  @Query(
      """
      select p.id from Payment p
      where p.status = :status
        and p.nextSyncAt <= :now
      order by p.id
      """)
  List<Long> findIdsDueForSync(
      @Param("status") PaymentStatus status, @Param("now") LocalDateTime now);

  @Modifying
  @Query(
      """
      update Payment p set p.nextSyncAt = :nextSyncAt
      where p.id = :id
        and p.status = :status
        and p.nextSyncAt <= :now
      """)
  int updateNextSyncAtIfDue(
      @Param("id") Long id,
      @Param("status") PaymentStatus status,
      @Param("now") LocalDateTime now,
      @Param("nextSyncAt") LocalDateTime nextSyncAt);
}
