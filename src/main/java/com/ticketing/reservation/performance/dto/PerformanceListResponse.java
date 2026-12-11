package com.ticketing.reservation.performance.dto;

import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceSummary;
import java.time.LocalDateTime;
import java.util.List;

public record PerformanceListResponse(List<Item> performances) {

  public static PerformanceListResponse from(List<PerformanceSummary> summaries) {
    return new PerformanceListResponse(summaries.stream().map(Item::from).toList());
  }

  public record Item(
      Long id,
      String title,
      String venue,
      LocalDateTime performanceAt,
      int price,
      int remainingQuantity) {

    private static Item from(PerformanceSummary summary) {
      Performance performance = summary.performance();
      return new Item(
          performance.getId(),
          performance.getTitle(),
          performance.getVenue(),
          performance.getPerformanceAt(),
          performance.getPrice(),
          summary.remainingQuantity());
    }
  }
}
