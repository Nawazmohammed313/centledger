package com.centledger.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Outbox row (ADR-0005): factory fields, markPublished, failed-attempt bookkeeping with error
 * truncation. Written in a VM without Java/Maven — run {@code mvn test} before claiming a green
 * build.
 */
class OutboxEventTest {

  private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  private OutboxEvent event() {
    return new OutboxEvent(
        TENANT,
        "centledger.subscription-events.v1",
        "evt-1",
        TENANT.toString(),
        "sub_1",
        "subscription.created",
        "{\"plan\":\"PRO\"}",
        "corr-1");
  }

  @Test
  void factorySetsEveryField() {
    OutboxEvent e = event();

    assertNotNull(e.getId());
    assertEquals(TENANT, e.getTenantId());
    assertEquals("centledger.subscription-events.v1", e.getTopic());
    assertEquals("evt-1", e.getEventId());
    assertEquals(TENANT.toString(), e.getPartitionKey());
    assertEquals("sub_1", e.getAggregateId());
    assertEquals("subscription.created", e.getEventType());
    assertEquals("{\"plan\":\"PRO\"}", e.getPayload());
    assertEquals("corr-1", e.getCorrelationId());
    assertNotNull(e.getCreatedAt());
    assertNull(e.getPublishedAt());
    assertEquals(0, e.getAttempts());
    assertNull(e.getLastError());
  }

  @Test
  void markPublishedSetsPublishedAt() {
    OutboxEvent e = event();
    e.markPublished();
    assertNotNull(e.getPublishedAt());
  }

  @Test
  void recordFailedAttemptCountsAndKeepsTheError() {
    OutboxEvent e = event();

    e.recordFailedAttempt("broker down");
    assertEquals(1, e.getAttempts());
    assertEquals("broker down", e.getLastError());

    e.recordFailedAttempt("broker still down");
    assertEquals(2, e.getAttempts());
    assertEquals("broker still down", e.getLastError());
  }

  @Test
  void recordFailedAttemptTruncatesLongErrors() {
    OutboxEvent e = event();
    String longError = "x".repeat(5000);

    e.recordFailedAttempt(longError);

    assertEquals(2000, e.getLastError().length());
    assertTrue(longError.startsWith(e.getLastError()));
  }

  @Test
  void recordFailedAttemptAcceptsNullError() {
    OutboxEvent e = event();
    e.recordFailedAttempt(null);
    assertEquals(1, e.getAttempts());
    assertNull(e.getLastError());
  }
}
