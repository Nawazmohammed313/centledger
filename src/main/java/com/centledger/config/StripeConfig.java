package com.centledger.config;

import com.stripe.Stripe;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;

/**
 * Stripe configuration. Test mode only: a live secret key is rejected at startup so a misconfigured
 * environment can never take real money.
 */
@Configuration
public class StripeConfig {

  @Value("${stripe.secret-key:}")
  private String secretKey;

  @PostConstruct
  void init() {
    if (secretKey == null || secretKey.isBlank()) {
      return; // local dev without Stripe: webhook endpoints reject unsigned calls
    }
    if (!secretKey.startsWith("sk_test_")) {
      throw new IllegalStateException(
          "centledger runs in Stripe TEST MODE ONLY — refusing a non-test secret key");
    }
    Stripe.apiKey = secretKey;
  }
}
