package com.centledger.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.centledger.model.WebhookEvent;
import com.centledger.repository.Repositories.InvoiceRepository;
import com.centledger.repository.Repositories.SubscriptionRepository;
import com.centledger.repository.Repositories.WebhookEventRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

/**
 * Stripe webhook signature verification, offline: the HMAC is computed here exactly as Stripe
 * computes it, so the test exercises the real verification path in {@link StripeWebhookService}
 * with no network and no live keys. A forged or tampered payload must be rejected before anything
 * is parsed or stored; a valid signature is processed once; a replayed event id is skipped.
 *
 * <p>The webhook secret below is a fake test value, not a credential.
 */
class StripeWebhookSignatureTest {

  private static final String WEBHOOK_SECRET = "whsec_test_0123456789abcdef0123456789abcdef";

  private static final String PAYLOAD =
      """
{"id":"evt_test_sig_001","type":"invoice.payment_succeeded","created":1700000000,\
"data":{"object":{"id":"in_test_sig_001","amount_paid":9900,"subscription":"sub_test_001"}}}""";

  private StripeWebhookService service(WebhookEventRepository webhookEvents) {
    return new StripeWebhookService(
        webhookEvents,
        mock(SubscriptionRepository.class),
        mock(InvoiceRepository.class),
        mock(DunningService.class),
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
  void invalidSignatureIsRejectedBeforeAnythingIsStored() {
    WebhookEventRepository webhookEvents = mock(WebhookEventRepository.class);
    assertThrows(
        IllegalArgumentException.class,
        () -> service(webhookEvents).handle(PAYLOAD, "t=1700000000,v1=deadbeef"));
    verify(webhookEvents, never()).save(any(WebhookEvent.class));
  }

  @Test
  void tamperedPayloadFailsItsSignature() throws Exception {
    WebhookEventRepository webhookEvents = mock(WebhookEventRepository.class);
    // Signed for the original payload, then one digit changed: the
    // signature no longer matches the body.
    String header = signedHeader(PAYLOAD, WEBHOOK_SECRET);
    String tampered = PAYLOAD.replace("9900", "9999");
    assertThrows(
        IllegalArgumentException.class, () -> service(webhookEvents).handle(tampered, header));
    verify(webhookEvents, never()).save(any(WebhookEvent.class));
  }

  @Test
  void validSignatureIsProcessedOnce() throws Exception {
    WebhookEventRepository webhookEvents = mock(WebhookEventRepository.class);
    when(webhookEvents.existsById("evt_test_sig_001")).thenReturn(false);
    String header = signedHeader(PAYLOAD, WEBHOOK_SECRET);
    StripeWebhookService.Outcome outcome = service(webhookEvents).handle(PAYLOAD, header);
    assertEquals(StripeWebhookService.Outcome.PROCESSED, outcome);
    verify(webhookEvents).save(any(WebhookEvent.class));
  }

  @Test
  void replayedEventIdIsSkippedEvenWithAValidSignature() throws Exception {
    WebhookEventRepository webhookEvents = mock(WebhookEventRepository.class);
    when(webhookEvents.existsById("evt_test_sig_001")).thenReturn(true);
    String header = signedHeader(PAYLOAD, WEBHOOK_SECRET);
    StripeWebhookService.Outcome outcome = service(webhookEvents).handle(PAYLOAD, header);
    assertEquals(StripeWebhookService.Outcome.DUPLICATE_SKIPPED, outcome);
    // No new row, no handler run: the replay is a no-op.
    verify(webhookEvents, never()).save(any(WebhookEvent.class));
  }

  @Test
  void signatureWithTheWrongSecretIsRejected() throws Exception {
    WebhookEventRepository webhookEvents = mock(WebhookEventRepository.class);
    String header = signedHeader(PAYLOAD, "whsec_test_a_totally_different_secret");
    assertThrows(
        IllegalArgumentException.class, () -> service(webhookEvents).handle(PAYLOAD, header));
    verify(webhookEvents, never()).save(any(WebhookEvent.class));
  }
}
