package com.centledger.service;

import com.centledger.model.Subscription;
import com.centledger.model.SubscriptionStatus;
import com.centledger.repository.SubscriptionRepository;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * Subscription-state drift detection: compare the local subscription state with what Stripe reports
 * (fetched by the caller / reconciler) and list every mismatch. Drift is expected — webhooks can be
 * delayed or lost — so detection is a scheduled report, not an exception. Resolution is manual or
 * via a Stripe re-sync; never silent overwrite.
 */
@Service
public class DriftDetectionService {

  public record Drift(
      String stripeSubscriptionId,
      SubscriptionStatus localStatus,
      String stripeStatus,
      String detail) {}

  private final SubscriptionRepository subscriptions;

  public DriftDetectionService(SubscriptionRepository subscriptions) {
    this.subscriptions = subscriptions;
  }

  /**
   * @param stripeStates map of Stripe subscription id -> Stripe status string; a null map is
   *     treated as an empty snapshot (every linked local subscription is then reported missing in
   *     Stripe).
   * @return one Drift entry per local subscription whose Stripe state differs or is missing from
   *     Stripe entirely.
   */
  public List<Drift> detect(Map<String, String> stripeStates) {
    Map<String, String> snapshot = stripeStates == null ? Map.of() : stripeStates;
    List<Drift> drifts = new ArrayList<>();
    for (Subscription sub : subscriptions.findAll()) {
      String stripeId = sub.getStripeSubscriptionId();
      if (stripeId == null) {
        continue; // not yet linked to Stripe; nothing to compare
      }
      String stripeStatus = snapshot.get(stripeId);
      if (stripeStatus == null) {
        drifts.add(
            new Drift(
                stripeId, sub.getStatus(), null, "present locally, missing in Stripe snapshot"));
        continue;
      }
      String local = normalise(sub.getStatus());
      if (!local.equalsIgnoreCase(stripeStatus)) {
        drifts.add(
            new Drift(
                stripeId,
                sub.getStatus(),
                stripeStatus,
                "local=" + local + " stripe=" + stripeStatus));
      }
    }
    return drifts;
  }

  /** DUNNING is a local-only state; Stripe sees it as past_due. */
  static String normalise(SubscriptionStatus status) {
    return switch (status) {
      case DUNNING -> "past_due";
      case TRIALING -> "trialing";
      case ACTIVE -> "active";
      case PAST_DUE -> "past_due";
      case UNPAID -> "unpaid";
      case CANCELED -> "canceled";
      case INCOMPLETE -> "incomplete";
      case INCOMPLETE_EXPIRED -> "incomplete_expired";
    };
  }
}
