package com.ticketing.reservation.integration.performance;

import static com.ticketing.reservation.integration.ConcurrencyTestSupport.runWhileOtherTransactionHoldsLock;
import static org.assertj.core.api.Assertions.assertThat;

import com.ticketing.reservation.integration.TestcontainersConfiguration;
import com.ticketing.reservation.performance.domain.Performance;
import com.ticketing.reservation.performance.domain.PerformanceInfo;
import com.ticketing.reservation.performance.repository.PerformanceRepository;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class PerformanceLockQueryTest {

  private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 1, 12, 0);

  @Autowired private PerformanceRepository performanceRepository;
  @Autowired private PlatformTransactionManager transactionManager;

  @AfterEach
  void tearDown() {
    performanceRepository.deleteAllInBatch();
  }

  @Test
  @DisplayName("공연 행이 배타 락으로 점유 중이면 공유 락 SKIP LOCKED 조회에서 제외한다")
  void locksPerformanceAgainstSkipLockedQuery() throws Exception {
    // given
    Performance performance = save();

    // when
    Optional<Long> idWhileLocked =
        runWhileOtherTransactionHoldsLock(
            transactionManager,
            () ->
                assertThat(performanceRepository.findByIdForUpdate(performance.getId()))
                    .isPresent(),
            () ->
                new TransactionTemplate(transactionManager)
                    .execute(
                        status ->
                            performanceRepository.findIdForShareSkipLocked(performance.getId())));

    // then
    assertThat(idWhileLocked).isEmpty();
  }

  private Performance save() {
    Performance performance =
        performanceRepository.save(
            Performance.create(
                new PerformanceInfo(
                    "공연", "공연장", NOW.plusDays(30), 50_000, NOW.minusDays(1), NOW.plusDays(1)),
                100,
                NOW.minusDays(2)));
    return performance;
  }
}
