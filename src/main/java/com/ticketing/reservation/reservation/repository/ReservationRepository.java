package com.ticketing.reservation.reservation.repository;

import com.ticketing.reservation.reservation.domain.Reservation;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

  List<Reservation> findAllByMemberIdOrderByIdDesc(Long memberId);

  Optional<Reservation> findByIdAndMemberId(Long id, Long memberId);

  @Query(
      """
      select r.id from Reservation r
      where r.performanceId = :performanceId
        and r.status = PENDING_PAYMENT
        and r.paymentDeadlineAt <= :now
      """)
  List<Long> findOverdueIds(
      @Param("performanceId") Long performanceId, @Param("now") LocalDateTime now);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query(
      """
      select r from Reservation r
      where r.id in :ids
        and r.status = PENDING_PAYMENT
        and r.paymentDeadlineAt <= :now
      """)
  List<Reservation> findOverdueByIdsForUpdate(
      @Param("ids") Collection<Long> ids, @Param("now") LocalDateTime now);

  @Query(
      """
      select distinct r.performanceId from Reservation r
      where r.status = PENDING_PAYMENT
        and r.paymentDeadlineAt <= :now
      """)
  List<Long> findPerformanceIdsWithOverdue(@Param("now") LocalDateTime now);
}
