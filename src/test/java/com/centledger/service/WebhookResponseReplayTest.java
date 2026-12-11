package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.centledger.repository.IdempotencyKeyRepository;
import com.centledger.repository.InvoiceRepository;
import com.centledger.repository.SubscriptionRepository;
import com.centledger.repository.WebhookEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;

/**
 * Webhook response replay (ADR-0013): the first delivery of a Stripe event records its response in
 * the idempotency table; a duplicate delivery returns DUPLICATE_SKIPPED and the saved response
 * body, without re-running the handler or writing a second row anywhere.
 *
 * <p>The webhook secret below is a fake test value, not a credential.
 */
@DataJpaTest
@Import({DunningService.class, IdempotencyStore.class})
class WebhookResponseReplayTest {

  private static final String WEBHOOK_SECRET = "whsec_test_0123456789abcdef0123456789abcdef";

  private static final String PAYLOAD =
      """
{"id":"evt_test_replay_001","type":"invoice.payment_succeeded","created":1700000000,\
"data":{"object":{"id":"in_test_replay_001","amount_paid":9900,"subscription":"sub_test_001"}}}""";

  @Autowired WebhookEventRepository webhookEvents;
  @Autowired SubscriptionRepository subscriptions;
  @Autowired InvoiceRepository invoices;
  @Autowired IdempotencyKeyRepository keys;
  @Autowired DunningService dunning;
  @Autowired IdempotencyStore idempotency;

  private StripeWebhookService service() {
    return new StripeWebhookService(
        webhookEvents,
        subscriptions,
        invoices,
        dunning,
        idempotency,
        new ObjectMapper(),
        WEBHOOK_SECRET);
  }

  /** Stripe's scheme: v1 = HMAC-SHA256(secret, "<epoch_seconds>.<payload>"). */
  private static String signedHeader(String payload, String secret) throws Exception {
    long timestamp = Instant.now().getEpochSecond();
    Mac mac = Mac.getInstance("HmacSHA256");
    mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
    byte[] sig = mac.doFinal((timestamp + "." + payload).getBytes(StandardCharsets.UTF_8));
    return "t=" + timestamp + ",v1=" + HexFormat.of().formatHex(sig);
  }

  @Test
  void duplicateDeliveryReplaysTheSavedResponse() throws Exception {
    StripeWebhookService service = service();
    String header = signedHeader(PAYLOAD, WEBHOOK_SECRET);

    assertEquals(StripeWebhookService.Outcome.PROCESSED, service.handle(PAYLOAD, header));
    assertEquals(1, webhookEvents.count());
    assertEquals(1, keys.count());
    assertEquals(
        "{\"outcome\":\"PROCESSED\"}", service.savedResponse("evt_test_replay_001").orElseThrow());

    // Stripe redelivers (fresh timestamp, same event id): skipped, same response.
    String retryHeader = signedHeader(PAYLOAD, WEBHOOK_SECRET);
    assertEquals(
        StripeWebhookService.Outcome.DUPLICATE_SKIPPED, service.handle(PAYLOAD, retryHeader));
    assertEquals(1, webhookEvents.count());
    assertEquals(1, keys.count());
    assertTrue(service.savedResponse("evt_test_replay_001").isPresent());
  }

  @Test
  void unknownEventHasNoSavedResponse() {
    assertTrue(service().savedResponse("evt_test_never_seen").isEmpty());
  }
}
