package com.ticketing.reservation.performance.repository;

import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

@Repository
public class TicketCounterRepository {

  private static final Logger log = LoggerFactory.getLogger(TicketCounterRepository.class);

  private static final String KEY_PREFIX = "ticket:remaining:";
  private static final String LOCK_KEY_PREFIX = "ticket:remaining:lock:";
  private static final long SCAN_COUNT = 1000;

  private static final RedisScript<Long> ADD =
      RedisScript.of(
          """
          if redis.call('EXISTS', KEYS[1]) == 1 then
            return redis.call('INCRBY', KEYS[1], ARGV[1])
          end
          return nil
          """,
          Long.class);

  private static final RedisScript<Long> REPLACE =
      RedisScript.of(
          """
          if redis.call('SET', KEYS[1], ARGV[1], 'XX', 'KEEPTTL') then
            return 1
          end
          return 0
          """,
          Long.class);

  private static final RedisScript<Long> UNLOCK =
      RedisScript.of(
          """
          if redis.call('GET', KEYS[1]) == ARGV[1] then
            return redis.call('DEL', KEYS[1])
          end
          return 0
          """,
          Long.class);

  public enum LockResult {
    ACQUIRED,
    BUSY,
    UNAVAILABLE
  }

  private final StringRedisTemplate redisTemplate;

  public TicketCounterRepository(StringRedisTemplate redisTemplate) {
    this.redisTemplate = redisTemplate;
  }

  public Map<Long, Integer> remaining(List<Long> performanceIds) {
    Map<Long, Integer> remaining = new HashMap<>();
    if (performanceIds.isEmpty()) {
      return remaining;
    }
    try {
      List<String> values =
          redisTemplate
              .opsForValue()
              .multiGet(performanceIds.stream().map(TicketCounterRepository::key).toList());
      if (values == null) {
        return remaining;
      }
      for (int i = 0; i < performanceIds.size(); i++) {
        if (values.get(i) != null) {
          remaining.put(performanceIds.get(i), Integer.parseInt(values.get(i)));
        }
      }
    } catch (DataAccessException e) {
      log.warn("Failed to read remaining tickets from Redis: performanceIds={}", performanceIds, e);
    }
    return remaining;
  }

  public void save(Long performanceId, int remaining, Duration ttl) {
    try {
      redisTemplate.opsForValue().set(key(performanceId), String.valueOf(remaining), ttl);
    } catch (DataAccessException e) {
      log.warn("Failed to save ticket counter: performanceId={}", performanceId, e);
    }
  }

  public boolean add(Long performanceId, int quantity) {
    try {
      redisTemplate.execute(ADD, List.of(key(performanceId)), String.valueOf(quantity));
      return true;
    } catch (DataAccessException e) {
      log.warn("Failed to add ticket counter: performanceId={}", performanceId, e);
      return false;
    }
  }

  public boolean delete(Long performanceId) {
    try {
      redisTemplate.delete(key(performanceId));
      return true;
    } catch (DataAccessException e) {
      log.warn("Failed to delete ticket counter: performanceId={}", performanceId, e);
      return false;
    }
  }

  public Optional<Set<Long>> cachedPerformanceIds() {
    ScanOptions options =
        ScanOptions.scanOptions().match(KEY_PREFIX + "[0-9]*").count(SCAN_COUNT).build();
    try (Cursor<String> cursor = redisTemplate.scan(options)) {
      Set<Long> performanceIds = new LinkedHashSet<>();
      cursor.forEachRemaining(
          key -> performanceIds.add(Long.parseLong(key.substring(KEY_PREFIX.length()))));
      return Optional.of(performanceIds);
    } catch (DataAccessException e) {
      log.warn("Failed to scan ticket counters", e);
      return Optional.empty();
    }
  }

  public boolean replace(Long performanceId, int remaining) {
    try {
      redisTemplate.execute(REPLACE, List.of(key(performanceId)), String.valueOf(remaining));
      return true;
    } catch (DataAccessException e) {
      log.warn("Failed to replace ticket counter: performanceId={}", performanceId, e);
      return false;
    }
  }

  public LockResult tryLock(Long performanceId, String token, Duration ttl) {
    try {
      Boolean acquired =
          redisTemplate.opsForValue().setIfAbsent(lockKey(performanceId), token, ttl);
      return Boolean.TRUE.equals(acquired) ? LockResult.ACQUIRED : LockResult.BUSY;
    } catch (DataAccessException e) {
      log.warn("Failed to lock ticket counter: performanceId={}", performanceId, e);
      return LockResult.UNAVAILABLE;
    }
  }

  public void unlock(Long performanceId, String token) {
    try {
      redisTemplate.execute(UNLOCK, List.of(lockKey(performanceId)), token);
    } catch (DataAccessException e) {
      log.warn("Failed to unlock ticket counter: performanceId={}", performanceId, e);
    }
  }

  private static String key(Long performanceId) {
    return KEY_PREFIX + performanceId;
  }

  private static String lockKey(Long performanceId) {
    return LOCK_KEY_PREFIX + performanceId;
  }
}
