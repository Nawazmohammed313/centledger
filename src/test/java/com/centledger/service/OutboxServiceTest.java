package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.centledger.model.OutboxEvent;
import com.centledger.repository.Repositories.OutboxEventRepository;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.MDC;

/**
 * Outbox staging (ADR-0005, implemented Dec 2026): the staged row carries the topic, partition key,
 * event type, payload, tenant, and the envelope event id; the correlation id comes from MDC.
 * Written in a VM without Java/Maven — run {@code mvn test} before claiming a green build.
 */
@ExtendWith(MockitoExtension.class)
class OutboxServiceTest {

  private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");

  @Mock OutboxEventRepository outbox;

  @AfterEach
  void clearMdc() {
    MDC.clear();
  }

  private OutboxService service() {
    return new OutboxService(outbox);
  }

  @Test
  void stageWithEventIdPersistsTheRowWithTheSuppliedId() {
    MDC.put("correlationId", "corr-abc-123");
    OutboxService svc = service();

    String returned =
        svc.stageWithEventId(
            TENANT,
            "centledger.subscription-events.v1",
            TENANT.toString(),
            "sub_1",
            "subscription.created",
            "evt-1",
            "{\"plan\":\"PRO\"}");

    assertEquals("evt-1", returned, "the staged event id is the envelope id");
    ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
    verify(outbox, times(1)).save(captor.capture());
    OutboxEvent saved = captor.getValue();
    assertEquals(TENANT, saved.getTenantId());
    assertEquals("centledger.subscription-events.v1", saved.getTopic());
    assertEquals(TENANT.toString(), saved.getPartitionKey());
    assertEquals("sub_1", saved.getAggregateId());
    assertEquals("subscription.created", saved.getEventType());
    assertEquals("evt-1", saved.getEventId());
    assertEquals("{\"plan\":\"PRO\"}", saved.getPayload());
    assertEquals(
        "corr-abc-123",
        saved.getCorrelationId(),
        "the MDC correlation id must travel with the event");
    assertEquals(0, saved.getAttempts());
    assertNotNull(saved.getCreatedAt());
  }

  @Test
  void stageGeneratesAnEventIdAndUsesItForTheRow() {
    String returned =
        service()
            .stage(
                TENANT,
                "centledger.ledger-postings.v1",
                TENANT.toString(),
                "posting_1",
                "ledger.posting.created",
                "{\"amountCents\":4999}");

    assertNotNull(returned);
    UUID.fromString(returned); // must be a valid UUID
    ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
    verify(outbox).save(captor.capture());
    assertEquals(
        returned,
        captor.getValue().getEventId(),
        "the generated id is the envelope id, not a different one");
    assertEquals("centledger.ledger-postings.v1", captor.getValue().getTopic());
  }

  @Test
  void stageWithoutMdcCorrelationLeavesItNull() {
    service()
        .stageWithEventId(
            TENANT,
            "centledger.invoice-events.v1",
            TENANT.toString(),
            "inv_1",
            "invoice.paid",
            "evt-2",
            "{}");

    ArgumentCaptor<OutboxEvent> captor = ArgumentCaptor.forClass(OutboxEvent.class);
    verify(outbox).save(captor.capture());
    assertEquals(null, captor.getValue().getCorrelationId());
    assertEquals("evt-2", captor.getValue().getEventId());
  }
}
