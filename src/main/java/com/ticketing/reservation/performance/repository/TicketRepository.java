package com.ticketing.reservation.performance.repository;

import com.ticketing.reservation.performance.domain.Ticket;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

public interface TicketRepository extends JpaRepository<Ticket, Long> {

  @Transactional
  @Modifying
  @Query(
      value =
          """
          insert /*+ SET_VAR(cte_max_recursion_depth = 100000) */ into ticket (performance_id)
          with recursive seq (n) as (
              select 1 union all select n + 1 from seq where n < :count
          )
          select :performanceId from seq where n <= :count
          """,
      nativeQuery = true)
  int create(@Param("performanceId") Long performanceId, @Param("count") int count);

  @Query(
      value =
          """
          select id from ticket
          where performance_id = :performanceId and reservation_id is null and id > :afterId
          order by id
          limit :count
          """,
      nativeQuery = true)
  List<Long> findFreeIdsAfter(
      @Param("performanceId") Long performanceId,
      @Param("afterId") long afterId,
      @Param("count") int count);

  @Transactional
  @Query(
      value =
          """
          select /*+ INDEX(ticket PRIMARY) */ id from ticket
          where id in (:ids) and reservation_id is null
          order by id
          limit :count
          for update skip locked
          """,
      nativeQuery = true)
  List<Long> lockFreeByIds(@Param("ids") Collection<Long> ids, @Param("count") int count);

  @Query(
      "select count(t) from Ticket t where t.performanceId = :performanceId and t.reservationId is null")
  int countFree(@Param("performanceId") Long performanceId);

  @Query(
      """
      select t.performanceId as performanceId, count(t) as freeCount
      from Ticket t
      where t.performanceId in :performanceIds and t.reservationId is null
      group by t.performanceId
      """)
  List<FreeCount> countFreeByPerformanceIds(
      @Param("performanceIds") Collection<Long> performanceIds);

  interface FreeCount {

    Long getPerformanceId();

    long getFreeCount();
  }

  @Transactional
  @Modifying
  @Query(
      value =
          """
          update /*+ INDEX(ticket PRIMARY) */ ticket set reservation_id = :reservationId
          where id in (:ids)
          """,
      nativeQuery = true)
  int assign(@Param("reservationId") Long reservationId, @Param("ids") Collection<Long> ids);

  @Transactional
  @Modifying
  @Query(
      value =
          """
          select id from ticket
          where performance_id = :performanceId and reservation_id in (:reservationIds)
          """,
      nativeQuery = true)
  List<Long> findIdsByReservationIds(
      @Param("performanceId") Long performanceId,
      @Param("reservationIds") Collection<Long> reservationIds);

  @Transactional
  @Modifying
  @Query(
      value =
          """
          update /*+ INDEX(ticket PRIMARY) */ ticket set reservation_id = null
          where id in (:ids) and reservation_id in (:reservationIds)
          """,
      nativeQuery = true)
  int release(
      @Param("ids") Collection<Long> ids, @Param("reservationIds") Collection<Long> reservationIds);

  @Transactional
  @Modifying
  @Query(
      value = "delete /*+ INDEX(ticket PRIMARY) */ from ticket where id in (:ids)",
      nativeQuery = true)
  int delete(@Param("ids") Collection<Long> ids);
}
