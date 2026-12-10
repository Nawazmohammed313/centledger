package com.centledger.platform;

import com.centledger.repository.Repositories.OutboxEventRepository;
import java.time.Duration;
import java.time.Instant;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Outbox-lag health indicator (ADR-0009, reliability).
 *
 * <p>The outbox is the durability boundary of this service: as long as rows accumulate there, no
 * billing event is lost even if Kafka is down. But an outbox that grows without bound means events
 * are not reaching consumers, so the relay lag is a readiness signal, not just a metric. Thresholds
 * (see {@code docs/alerts.md}): the indicator reports DOWN when the oldest unpublished row is older
 * than 10 minutes or more than 1,000 rows are unpublished — either means the relay is stuck, not
 * merely behind. Liveness is unaffected: a stuck relay must not cause Kubernetes to restart the
 * pod, which would only make the lag worse. The details (count, oldest age) are always present so
 * an operator can see the trend before it trips.
 */
@Component("outboxLag")
public class OutboxHealthIndicator implements HealthIndicator {

  static final long MAX_AGE_SECONDS = 600;
  static final long MAX_UNPUBLISHED = 1_000;

  private final OutboxEventRepository outbox;

  public OutboxHealthIndicator(OutboxEventRepository outbox) {
    this.outbox = outbox;
  }

  @Override
  public Health health() {
    long unpublished = outbox.countUnpublished();
    Instant oldest = outbox.oldestUnpublishedCreatedAt();
    long ageSeconds = oldest == null ? 0 : Duration.between(oldest, Instant.now()).getSeconds();
    Health.Builder builder =
        Health.up()
            .withDetail("unpublished", unpublished)
            .withDetail("oldestUnpublishedAgeSeconds", ageSeconds);
    if (ageSeconds > MAX_AGE_SECONDS || unpublished > MAX_UNPUBLISHED) {
      builder.status("DOWN").withDetail("reason", "outbox relay lag exceeds threshold");
    }
    return builder.build();
  }
}
