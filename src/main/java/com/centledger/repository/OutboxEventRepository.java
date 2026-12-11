package com.centledger.repository;

import com.centledger.model.OutboxEvent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

/**
 * Transactional outbox (ADR-0005). The relay claims rows with {@code FOR UPDATE SKIP LOCKED} so two
 * relay replicas never publish the same row.
 */
public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {
  @Query(
      value =
          "select * from outbox_events where published_at is null"
              + " order by created_at limit 100 for update skip locked",
      nativeQuery = true)
  List<OutboxEvent> findUnpublishedBatch();

  @Query("select count(o) from OutboxEvent o where o.publishedAt is null")
  long countUnpublished();

  @Query("select min(o.createdAt) from OutboxEvent o where o.publishedAt is null")
  Instant oldestUnpublishedCreatedAt();
}
