package com.centledger.model;

/** Subscription lifecycle. Mirrors Stripe's states, plus local dunning states. */
public enum SubscriptionStatus {
  TRIALING,
  ACTIVE,
  PAST_DUE,
  UNPAID,
  CANCELED,
  INCOMPLETE,
  INCOMPLETE_EXPIRED,
  /** Local-only: payment failed and dunning is in progress. */
  DUNNING
}
