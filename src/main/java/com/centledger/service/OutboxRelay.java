package com.centledger.service;

import com.centledger.model.OutboxEvent;
import com.centledger.repository.Repositories.OutboxEventRepository;
import com.centledger.service.metrics.CentledgerMetrics;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional-outbox relay (ADR-0005, ADR-0009).
 *
 * <p>Polls unpublished rows in creation order, publishes them to Kafka, then marks them published —
 * all in bounded batches of 100 ({@code FOR UPDATE SKIP LOCKED} in the repository query, so two
 * relay replicas never claim the same row and a relay can scale horizontally without a leader
 * election). At-least-once: a crash between the broker ack and marking the row published causes a
 * redelivery, which consumers deduplicate on {@code eventId}.
 *
 * <p>Ordering: rows publish sequentially in creation order within one relay run. That is deliberate
 * — parallelising across rows of the same tenant could reorder that tenant's events. Throughput
 * comes from the batch size and poll interval, not from concurrency; if the relay ever becomes the
 * bottleneck, the fix is a smaller poll interval first (see the runbook), not parallel publish.
 *
 * <p>A failed publish increments {@code attempts} and records the error on the row; the row stays
 * unpublished and is retried on the next poll. Rows are never auto-deleted or auto-dead-lettered —
 * see {@code OutboxEvent} for why.
 */
@Component
public class OutboxRelay {

  private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

  private final OutboxEventRepository outbox;
  private final OutboxKafkaPublisher publisher;
  private final CentledgerMetrics metrics;

  public OutboxRelay(
      OutboxEventRepository outbox, OutboxKafkaPublisher publisher, CentledgerMetrics metrics) {
    this.outbox = outbox;
    this.publisher = publisher;
    this.metrics = metrics;
  }

  @Scheduled(fixedDelayString = "${centledger.outbox.poll-ms:1000}")
  @Transactional
  public void publishPending() {
    List<OutboxEvent> batch = outbox.findUnpublishedBatch();
    for (OutboxEvent event : batch) {
      try {
        if (publisher.publish(event)) {
          event.markPublished();
          outbox.save(event);
          metrics.outboxPublished();
        } else {
          event.recordFailedAttempt("publish returned false (circuit breaker open or send failed)");
          outbox.save(event);
          metrics.outboxFailed();
        }
      } catch (Exception e) {
        log.warn(
            "Failed to publish outbox event {} ({}); will retry",
            event.getId(),
            event.getEventType(),
            e);
        event.recordFailedAttempt(e.getMessage());
        outbox.save(event);
        metrics.outboxFailed();
      }
    }
  }
}
