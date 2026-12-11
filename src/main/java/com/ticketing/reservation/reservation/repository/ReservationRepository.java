package com.ticketing.reservation.reservation.repository;

import com.ticketing.reservation.reservation.domain.Reservation;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {

  List<Reservation> findAllByMemberIdOrderByIdDesc(Long memberId);

  Optional<Reservation> findByIdAndMemberId(Long id, Long memberId);

  @Query("select r.performanceId from Reservation r where r.id = :id")
  Optional<Long> findPerformanceIdById(@Param("id") Long id);

  @Query("select r.performanceId from Reservation r where r.id = :id and r.memberId = :memberId")
  Optional<Long> findPerformanceIdByIdAndMemberId(
      @Param("id") Long id, @Param("memberId") Long memberId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r from Reservation r where r.id = :id")
  Optional<Reservation> findByIdForUpdate(@Param("id") Long id);

  @Query(
      """
      select r.id from Reservation r
      where r.performanceId = :performanceId
        and r.status = PENDING_PAYMENT
        and r.paymentDeadlineAt <= :now
        and r.id > :afterId
      order by r.id
      """)
  List<Long> findOverdueIds(
      @Param("performanceId") Long performanceId,
      @Param("now") LocalDateTime now,
      @Param("afterId") Long afterId,
      Limit limit);

  // 옵티마이저가 다른 인덱스나 전체 스캔을 선택하면 다른 공연의 예약까지 넥스트 키 락이 걸릴 수 있어,
  // PK 인덱스로만 대상 예약을 조회하도록 옵티마이저 힌트를 사용한다.
  @Query(
      value =
          """
          select /*+ INDEX(reservation PRIMARY) */ * from reservation
          where id in (:ids)
            and status = 'PENDING_PAYMENT'
            and payment_deadline_at <= :now
          for update
          """,
      nativeQuery = true)
  List<Reservation> findOverdueByIdsForUpdate(
      @Param("ids") Collection<Long> ids, @Param("now") LocalDateTime now);

  @Query(
      value =
          """
          select /*+ INDEX(reservation PRIMARY) */ * from reservation
          where id in (:ids)
            and status = 'PENDING_PAYMENT'
            and payment_deadline_at <= :now
          for update skip locked
          """,
      nativeQuery = true)
  List<Reservation> findOverdueByIdsForUpdateSkipLocked(
      @Param("ids") Collection<Long> ids, @Param("now") LocalDateTime now);

  @Query(
      """
      select distinct r.performanceId from Reservation r
      where r.status = PENDING_PAYMENT
        and r.paymentDeadlineAt <= :now
      """)
  List<Long> findPerformanceIdsWithOverdue(@Param("now") LocalDateTime now);
}
