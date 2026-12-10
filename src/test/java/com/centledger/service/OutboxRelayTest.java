package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.centledger.model.OutboxEvent;
import com.centledger.repository.Repositories.OutboxEventRepository;
import com.centledger.service.metrics.CentledgerMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/**
 * Outbox relay (ADR-0005/0009): published rows are marked published, failed rows record an attempt
 * and stay unpublished, a throwing publisher does not kill the batch. Written in a VM without
 * Java/Maven — run {@code mvn test} before claiming a green build.
 */
@ExtendWith(MockitoExtension.class)
class OutboxRelayTest {

  private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Mock OutboxEventRepository outbox;

  @Mock OutboxKafkaPublisher publisher;

  @Mock OutboxEventRepository metricsOutbox;

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

  private OutboxRelay relay() {
    return new OutboxRelay(outbox, publisher, new CentledgerMetrics(registry, metricsOutbox));
  }

  private OutboxEvent event(String eventId) {
    return new OutboxEvent(
        TENANT,
        "centledger.subscription-events.v1",
        eventId,
        TENANT.toString(),
        "sub_1",
        "subscription.created",
        "{}",
        null);
  }

  @Test
  void publishedRowsAreMarkedPublished() {
    OutboxEvent first = event("evt-1");
    OutboxEvent second = event("evt-2");
    when(outbox.findUnpublishedBatch()).thenReturn(List.of(first, second));
    when(publisher.publish(any(OutboxEvent.class))).thenReturn(true);

    relay().publishPending();

    assertNotNull(first.getPublishedAt());
    assertNotNull(second.getPublishedAt());
    verify(outbox, times(2)).save(any(OutboxEvent.class));
    assertEquals(2.0, registry.counter("centledger.outbox.published").count());
  }

  @Test
  void failedPublishRecordsAnAttemptAndStaysUnpublished() {
    OutboxEvent failed = event("evt-1");
    when(outbox.findUnpublishedBatch()).thenReturn(List.of(failed));
    when(publisher.publish(any(OutboxEvent.class))).thenReturn(false);

    relay().publishPending();

    assertNull(failed.getPublishedAt(), "a failed row must stay unpublished");
    assertEquals(1, failed.getAttempts());
    assertNotNull(failed.getLastError());
    verify(outbox, times(1)).save(failed);
    assertEquals(1.0, registry.counter("centledger.outbox.failed").count());
  }

  @Test
  void throwingPublisherDoesNotKillTheBatch() {
    OutboxEvent bad = event("evt-1");
    OutboxEvent good = event("evt-2");
    when(outbox.findUnpublishedBatch()).thenReturn(List.of(bad, good));
    when(publisher.publish(bad)).thenThrow(new RuntimeException("broker down"));
    when(publisher.publish(good)).thenReturn(true);

    relay().publishPending(); // must not throw

    assertEquals(1, bad.getAttempts());
    assertTrue(bad.getLastError().contains("broker down"));
    assertNotNull(good.getPublishedAt(), "the good row must still publish");
    verify(outbox, times(2)).save(any(OutboxEvent.class));
  }

  @Test
  void emptyBatchDoesNothing() {
    when(outbox.findUnpublishedBatch()).thenReturn(List.of());

    relay().publishPending();

    verify(publisher, times(0)).publish(any(OutboxEvent.class));
    verify(outbox, times(0)).save(any(OutboxEvent.class));
  }
}
