package com.centledger.service.metrics;

import com.centledger.repository.Repositories.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import org.springframework.stereotype.Component;

/**
 * CentLedger Micrometer meters (ADR-0009, observability).
 *
 * <p>Tags are deliberately coarse. Webhook outcomes are tagged by Stripe event type (a small,
 * bounded set: {@code invoice.paid}, {@code customer.subscription.updated}, …) and outcome — never
 * by a Stripe event id, tenant id, or subscription id, so cardinality stays bounded no matter how
 * many customers the service has. The two gauges are the ones the alerts fire on:
 * unpublished-outbox depth and the age of the oldest unpublished row. Both are computed from the
 * repository on scrape, not cached, so a stuck relay shows up within one scrape interval. HTTP,
 * JVM, and Hikari meters come from Spring Boot / Micrometer automatically; see {@code
 * docs/observability.md}.
 */
@Component
public class CentledgerMetrics {

  private final Counter outboxPublished;
  private final Counter outboxFailed;
  private final MeterRegistry registry;

  public CentledgerMetrics(MeterRegistry registry, OutboxEventRepository outbox) {
    this.registry = registry;
    this.outboxPublished =
        Counter.builder("centledger.outbox.published")
            .description("Outbox events successfully published to Kafka")
            .register(registry);
    this.outboxFailed =
        Counter.builder("centledger.outbox.failed")
            .description("Outbox publish attempts that failed and will be retried")
            .register(registry);
    Gauge.builder("centledger.outbox.unpublished", outbox, repo -> (double) repo.countUnpublished())
        .description("Outbox rows not yet published to Kafka")
        .register(registry);
    Gauge.builder(
            "centledger.outbox.oldest_unpublished_age_seconds",
            outbox,
            repo -> oldestAgeSeconds(repo))
        .description("Age in seconds of the oldest unpublished outbox row (0 when none)")
        .register(registry);
  }

  /**
   * Records a Stripe webhook outcome. {@code eventType} is the bounded Stripe type, never an id.
   */
  public void webhook(String eventType, String outcome) {
    registry
        .counter("centledger.webhooks.received", "event_type", eventType, "outcome", outcome)
        .increment();
  }

  public void outboxPublished() {
    outboxPublished.increment();
  }

  public void outboxFailed() {
    outboxFailed.increment();
  }

  private static double oldestAgeSeconds(OutboxEventRepository outbox) {
    Instant oldest = outbox.oldestUnpublishedCreatedAt();
    if (oldest == null) {
      return 0;
    }
    return (double) Duration.between(oldest, Instant.now()).getSeconds();
  }
}
