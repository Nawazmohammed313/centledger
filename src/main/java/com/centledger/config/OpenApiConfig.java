package com.centledger.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI metadata. The live spec is served at {@code /v3/api-docs} and the UI at {@code
 * /swagger-ui.html} (both permitAll in SecurityConfig; they describe the surface, the endpoints
 * themselves still need a JWT). The hand-maintained contract in {@code docs/openapi.yaml} is the
 * reviewed copy — keep the two in agreement when endpoints change.
 *
 * <p>Auth model: a Bearer JWT whose {@code tenant_id} claim selects the tenant and whose {@code
 * roles} claim carries TENANT_ADMIN, BILLING_OPS or READ_ONLY (see the {@code bearerAuth} scheme
 * below and the {@code @SecurityRequirement} annotations on the controllers). The Stripe webhook is
 * the one exception: it is public and authenticated by the Stripe-Signature header instead. The
 * FastAPI invoice-parser has its own docs at {@code /docs} (Swagger UI) and {@code /openapi.json}
 * on port 8000.
 */
@Configuration
public class OpenApiConfig {

  @Bean
  OpenAPI centledgerOpenApi() {
    return new OpenAPI()
        .info(
            new Info()
                .title("centledger API")
                .version("0.1.0")
                .description(
                    "Multi-tenant SaaS billing ledger: subscriptions, proration, "
                        + "dunning, usage metering, double-entry hash-chained ledger, "
                        + "and Stripe webhooks (test mode). Money is integer cents; "
                        + "every tenant-scoped call requires a JWT carrying tenant_id.")
                .license(
                    new License()
                        .name(
                            "Proprietary — Copyright (c) 2026 Mohammed Nawaz. All Rights"
                                + " Reserved.")))
        .servers(List.of(new Server().url("http://localhost:8080").description("Local dev")))
        .tags(
            List.of(
                new Tag().name("Subscriptions").description("Subscription lifecycle and proration"),
                new Tag().name("Ledger").description("Double-entry postings, balances, hash chain"),
                new Tag()
                    .name("Usage & Billing")
                    .description("Usage metering, invoices, dunning, drift reporting"),
                new Tag()
                    .name("Invoice Parser")
                    .description(
                        "Server-side invoice parsing and matching (via the FastAPI parser)"),
                new Tag().name("Webhooks").description("Stripe webhook receiver"),
                new Tag()
                    .name("Auth (demo)")
                    .description("Demo issuer, sessions, invitations, MFA, audit")))
        .components(
            new Components()
                .addSecuritySchemes(
                    "bearerAuth",
                    new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")
                        .description(
                            "Bearer JWT. Tenant comes from the token's tenant_id claim; "
                                + "roles come from its roles claim (TENANT_ADMIN, BILLING_OPS, "
                                + "READ_ONLY).")));
  }
}
