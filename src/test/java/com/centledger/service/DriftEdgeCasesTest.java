package com.centledger.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

import com.centledger.model.Subscription;
import com.centledger.model.SubscriptionStatus;
import com.centledger.repository.Repositories.SubscriptionRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

/** Drift-detection edges: null/empty snapshots, unknown Stripe states, unlinked subs. */
@ExtendWith(MockitoExtension.class)
class DriftEdgeCasesTest {
  @Mock SubscriptionRepository subscriptions;

  private DriftDetectionService service() {
    return new DriftDetectionService(subscriptions);
  }

  private Subscription sub(String stripeId, SubscriptionStatus status) {
    Subscription s = new Subscription(UUID.randomUUID(), UUID.randomUUID(), null);
    s.setStatus(status);
    s.setStripeSubscriptionId(stripeId);
    return s;
  }

  @Test
  void nullSnapshotReportsEveryLinkedSubscriptionMissing() {
    when(subscriptions.findAll()).thenReturn(List.of(sub("sub_1", SubscriptionStatus.ACTIVE)));
    List<DriftDetectionService.Drift> drifts = service().detect(null);
    assertThat(drifts).hasSize(1);
    assertThat(drifts.get(0).detail()).contains("missing in Stripe");
  }

  @Test
  void emptySnapshotReportsEveryLinkedSubscriptionMissing() {
    when(subscriptions.findAll())
        .thenReturn(
            List.of(
                sub("sub_1", SubscriptionStatus.ACTIVE),
                sub("sub_2", SubscriptionStatus.CANCELED)));
    assertThat(service().detect(Map.of())).hasSize(2);
  }

  @Test
  void unlinkedSubscriptionIsSkipped() {
    Subscription unlinked = new Subscription(UUID.randomUUID(), UUID.randomUUID(), null);
    unlinked.setStatus(SubscriptionStatus.ACTIVE);
    when(subscriptions.findAll()).thenReturn(List.of(unlinked));
    assertThat(service().detect(Map.of())).isEmpty();
  }

  @Test
  void unknownStripeStatusIsReportedAsDriftNotAnError() {
    when(subscriptions.findAll()).thenReturn(List.of(sub("sub_1", SubscriptionStatus.ACTIVE)));
    List<DriftDetectionService.Drift> drifts = service().detect(Map.of("sub_1", "paused"));
    assertThat(drifts).hasSize(1);
    assertThat(drifts.get(0).stripeStatus()).isEqualTo("paused");
  }

  @Test
  void stripeStatusComparisonIsCaseInsensitive() {
    when(subscriptions.findAll()).thenReturn(List.of(sub("sub_1", SubscriptionStatus.ACTIVE)));
    assertThat(service().detect(Map.of("sub_1", "ACTIVE"))).isEmpty();
  }

  @Test
  void dunningNormalisesToPastDueSoNoFalseDrift() {
    when(subscriptions.findAll()).thenReturn(List.of(sub("sub_1", SubscriptionStatus.DUNNING)));
    assertThat(service().detect(Map.of("sub_1", "past_due"))).isEmpty();
  }

  @Test
  void noSubscriptionsMeansNoDrift() {
    when(subscriptions.findAll()).thenReturn(List.of());
    assertThat(service().detect(Map.of("sub_1", "active"))).isEmpty();
  }
}
