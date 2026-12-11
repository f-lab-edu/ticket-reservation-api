package com.ticketing.reservation.performance.repository;

import com.ticketing.reservation.performance.domain.Performance;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PerformanceRepository extends JpaRepository<Performance, Long> {

  List<Performance> findAllByOrderByPerformanceAtAscIdAsc();

  @Query(
      """
      select p from Performance p
      where p.salePeriod.saleStartAt <= :now
        and p.salePeriod.saleEndAt > :now
        and exists (
          select 1 from Ticket t where t.performanceId = p.id and t.reservationId is null
        )
      order by p.performanceAt asc, p.id asc
      """)
  List<Performance> findAvailable(@Param("now") LocalDateTime now);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from Performance p where p.id = :performanceId")
  Optional<Performance> findByIdForUpdate(@Param("performanceId") Long performanceId);

  @Lock(LockModeType.PESSIMISTIC_READ)
  @Query("select p from Performance p where p.id = :performanceId")
  Optional<Performance> findByIdForShare(@Param("performanceId") Long performanceId);

  @Query(
      value = "select id from performance where id = :performanceId for share skip locked",
      nativeQuery = true)
  Optional<Long> findIdForShareSkipLocked(@Param("performanceId") Long performanceId);
}
