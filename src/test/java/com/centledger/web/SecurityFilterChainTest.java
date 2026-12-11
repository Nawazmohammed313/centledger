package com.centledger.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.centledger.config.TenantFilter;
import com.centledger.model.Subscription;
import com.centledger.repository.SubscriptionRepository;
import com.centledger.security.AuditLogService;
import com.centledger.security.DemoKeyService;
import com.centledger.security.SecurityConfig;
import com.centledger.service.ProrationService;
import com.centledger.service.SubscriptionService;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Pageable;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Security filter chain, tested through the real HTTP layer: unauthenticated requests are denied, a
 * READ_ONLY token cannot write, a BILLING_OPS token can — and every tenant-scoped read is driven by
 * the JWT's {@code tenant_id} claim, never by a request parameter, so a caller cannot ask for
 * another tenant's data by changing the URL.
 *
 * <p>The {@link JwtDecoder} is mocked: the test issues no real tokens and contacts no identity
 * provider. The decoder returns the JWT the test builds, and the request then travels the
 * production filter chain — signature verification is the provider's job, role mapping and tenant
 * extraction are this codebase's, and that is what is tested.
 */
@WebMvcTest(SubscriptionController.class)
@Import({SecurityConfig.class, TenantFilter.class, DemoKeyService.class})
class SecurityFilterChainTest {

  @Autowired MockMvc mockMvc;

  @MockBean JwtDecoder jwtDecoder;
  @MockBean AuditLogService audit;
  @MockBean SubscriptionService service;
  @MockBean SubscriptionRepository repository;
  @MockBean ProrationService proration;

  private static final UUID TENANT_A = UUID.fromString("11111111-1111-1111-1111-111111111111");

  private Jwt jwtWith(UUID tenantId, List<String> roles) {
    Jwt.Builder builder =
        Jwt.withTokenValue("test-token")
            .header("alg", "none")
            .issuedAt(Instant.now().minus(1, ChronoUnit.MINUTES))
            .expiresAt(Instant.now().plus(1, ChronoUnit.HOURS))
            .claim("roles", roles);
    if (tenantId != null) {
      builder.claim("tenant_id", tenantId.toString());
    }
    return builder.build();
  }

  private void decoderReturns(Jwt jwt) {
    when(jwtDecoder.decode(any())).thenReturn(jwt);
  }

  @Test
  void unauthenticatedListIsDenied() throws Exception {
    mockMvc.perform(get("/api/v1/subscriptions")).andExpect(status().isUnauthorized());
  }

  @Test
  void unauthenticatedWriteIsDenied() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/subscriptions")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"planCode\":\"starter\"}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void readOnlyRoleCannotWrite() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("READ_ONLY")));
    mockMvc
        .perform(
            post("/api/v1/subscriptions")
                .header("Authorization", "Bearer test-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"planCode\":\"starter\"}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void billingOpsCanWriteAndTenantComesFromTheClaim() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("BILLING_OPS")));
    Subscription created = new Subscription(TENANT_A, UUID.randomUUID(), null);
    when(service.create(eq(TENANT_A), eq("starter"), any(Instant.class))).thenReturn(created);

    mockMvc
        .perform(
            post("/api/v1/subscriptions")
                .header("Authorization", "Bearer test-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"planCode\":\"starter\"}"))
        .andExpect(status().isCreated());

    verify(service).create(eq(TENANT_A), eq("starter"), any(Instant.class));
  }

  @Test
  void listIsScopedToTheClaimTenant() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("READ_ONLY")));
    Subscription sub = new Subscription(TENANT_A, UUID.randomUUID(), null);
    // The controller lists through the paged overload, not the unpaged one.
    when(repository.findAllByTenantId(eq(TENANT_A), any(Pageable.class))).thenReturn(List.of(sub));

    mockMvc
        .perform(get("/api/v1/subscriptions").header("Authorization", "Bearer test-token"))
        .andExpect(status().isOk());

    // The tenant id is never taken from the request: the repository is
    // asked for exactly the claim tenant, so no URL can leak another
    // tenant's subscriptions.
    verify(repository).findAllByTenantId(eq(TENANT_A), any(Pageable.class));
  }

  @Test
  void tokenWithoutTenantClaimCannotReachTenantEndpoints() throws Exception {
    decoderReturns(jwtWith(null, List.of("READ_ONLY")));
    // Authenticated, but no tenant in the claim: a token without a
    // tenant is authorised for nothing, so the TenantFilter answers
    // 403 (was 409 from the service layer before ADR-0010's filter
    // change — the 403 is the honest answer and keeps the
    // cross-tenant contract uniform).
    mockMvc
        .perform(get("/api/v1/subscriptions").header("Authorization", "Bearer test-token"))
        .andExpect(status().isForbidden());
  }

  @Test
  void expiredOrInvalidTokenIs401() throws Exception {
    // A real decoder throws BadJwtException for an expired or badly-signed token, and the
    // provider turns that into a 401; a plain JwtException is instead wrapped in
    // AuthenticationServiceException and escapes the filter, so the stub must throw what a
    // real decoder throws.
    // Consecutive stubbing, not two when() calls: re-stubbing with when() would invoke
    // decode() once more, and the first stub throws, so the second when() itself would
    // throw BadJwtException in the test method instead of in the request.
    when(jwtDecoder.decode(any()))
        .thenThrow(new BadJwtException("expired"))
        .thenThrow(new BadJwtException("bad signature"));
    mockMvc
        .perform(get("/api/v1/subscriptions").header("Authorization", "Bearer test-token"))
        .andExpect(status().isUnauthorized());
    mockMvc
        .perform(get("/api/v1/subscriptions").header("Authorization", "Bearer test-token"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void canonicalOwnerRoleCanWrite() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("OWNER")));
    Subscription created = new Subscription(TENANT_A, UUID.randomUUID(), null);
    when(service.create(eq(TENANT_A), eq("starter"), any(Instant.class))).thenReturn(created);

    mockMvc
        .perform(
            post("/api/v1/subscriptions")
                .header("Authorization", "Bearer test-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"planCode\":\"starter\"}"))
        .andExpect(status().isCreated());
  }

  @Test
  void wrongTenantSubscriptionIdIs404Not403() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("READ_ONLY")));
    UUID otherTenantSub = UUID.randomUUID();
    when(repository.findByIdAndTenantId(otherTenantSub, TENANT_A))
        .thenReturn(java.util.Optional.empty());

    // The id belongs to another tenant (the repository is scoped to
    // the claim tenant, so it finds nothing): 404, indistinguishable
    // from not-found — no existence leak.
    mockMvc
        .perform(
            get("/api/v1/subscriptions/" + otherTenantSub)
                .header("Authorization", "Bearer test-token"))
        .andExpect(status().isNotFound());
  }
}
