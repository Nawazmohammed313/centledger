package com.centledger.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.centledger.config.TenantFilter;
import com.centledger.platform.LedgerBalanceCache;
import com.centledger.repository.DunningAttemptRepository;
import com.centledger.repository.InvoiceRepository;
import com.centledger.repository.LedgerEntryRepository;
import com.centledger.service.DriftDetectionService;
import com.centledger.service.LedgerService;
import com.centledger.service.UsageMeteringService;
import com.centledger.web.LedgerController;
import com.centledger.web.UsageAndBillingController;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Endpoint × role matrix for the two write-heavy controllers: ledger postings and usage/drift.
 * Covers the previously unguarded {@code POST /api/v1/billing/drift} (now OWNER/ADMIN only), the
 * canonical OWNER role alongside the legacy BILLING_OPS / TENANT_ADMIN names, and the READ_ONLY /
 * MEMBER denials.
 */
@WebMvcTest({LedgerController.class, UsageAndBillingController.class})
@Import({SecurityConfig.class, TenantFilter.class, DemoKeyService.class})
class AuthMatrixTest {

  @Autowired private MockMvc mvc;

  @MockBean private JwtDecoder jwtDecoder;
  @MockBean private AuditLogService audit;
  @MockBean private LedgerService ledgerService;
  @MockBean private LedgerEntryRepository ledgerEntries;
  @MockBean private LedgerBalanceCache balanceCache;
  @MockBean private UsageMeteringService usageService;
  @MockBean private InvoiceRepository invoices;
  @MockBean private DunningAttemptRepository dunningAttempts;
  @MockBean private DriftDetectionService driftService;

  private static final UUID TENANT_A = UUID.fromString("11111111-1111-1111-1111-111111111111");
  private static final UUID ACCOUNT_1 = UUID.randomUUID();
  private static final UUID ACCOUNT_2 = UUID.randomUUID();

  private Jwt jwtFor(List<String> roles) {
    return Jwt.withTokenValue("token")
        .header("alg", "RS256")
        .issuedAt(Instant.now().minusSeconds(60))
        .expiresAt(Instant.now().plusSeconds(900))
        .subject("demo-user")
        .claim("tenant_id", TENANT_A.toString())
        .claim("roles", roles)
        .build();
  }

  private void as(List<String> roles) {
    when(jwtDecoder.decode("token")).thenReturn(jwtFor(roles));
  }

  private String postingJson() {
    return "{\"debitAccountId\":\""
        + ACCOUNT_1
        + "\",\"creditAccountId\":\""
        + ACCOUNT_2
        + "\",\"amountCents\":1000,\"memo\":\"test\",\"idempotencyKey\":\"key-1\"}";
  }

  private String usageJson() {
    return "{\"subscriptionId\":\""
        + UUID.randomUUID()
        + "\",\"metric\":\"api_calls\","
        + "\"quantity\":10,\"idempotencyKey\":\"usage-1\"}";
  }

  @Test
  void unauthenticatedWritesAre401() throws Exception {
    mvc.perform(
            post("/api/v1/ledger/postings")
                .contentType(MediaType.APPLICATION_JSON)
                .content(postingJson()))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/v1/billing/drift").contentType(MediaType.APPLICATION_JSON).content("{}"))
        .andExpect(status().isUnauthorized());
    mvc.perform(post("/api/v1/usage").contentType(MediaType.APPLICATION_JSON).content(usageJson()))
        .andExpect(status().isUnauthorized());
    mvc.perform(get("/api/v1/ledger/verify-chain")).andExpect(status().isUnauthorized());
  }

  @Test
  void expiredTokenIs401() throws Exception {
    // A real decoder throws BadJwtException for an expired token, and the provider turns
    // that into a 401; a plain JwtException is instead wrapped in AuthenticationServiceException
    // and escapes the filter, so the stub must throw what a real decoder throws.
    when(jwtDecoder.decode("token")).thenThrow(new BadJwtException("expired"));
    mvc.perform(
            post("/api/v1/billing/drift")
                .header("Authorization", "Bearer token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void readOnlyAndMemberCannotWrite() throws Exception {
    for (List<String> roles : List.of(List.of("READ_ONLY"), List.of("MEMBER"))) {
      as(roles);
      mvc.perform(
              post("/api/v1/ledger/postings")
                  .header("Authorization", "Bearer token")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(postingJson()))
          .andExpect(status().isForbidden());
      mvc.perform(
              post("/api/v1/billing/drift")
                  .header("Authorization", "Bearer token")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{}"))
          .andExpect(status().isForbidden());
      mvc.perform(
              post("/api/v1/usage")
                  .header("Authorization", "Bearer token")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(usageJson()))
          .andExpect(status().isForbidden());
    }
  }

  @Test
  void billingOpsAndOwnerCanWrite() throws Exception {
    // The controller posts through the two_leg_posting template (ADR-0011), not the raw
    // post() — the stub must match the call the controller actually makes.
    when(ledgerService.postWithTemplate(
            eq(TENANT_A), eq("two_leg_posting"), any(), any(), any(), eq("key-1")))
        .thenReturn(UUID.randomUUID());
    when(driftService.detect(any())).thenReturn(List.of());
    when(usageService.record(eq(TENANT_A), any(), eq("api_calls"), anyLong(), eq("usage-1")))
        .thenReturn(true);
    when(usageService.total(eq(TENANT_A), any(), eq("api_calls"))).thenReturn(10L);

    for (List<String> roles :
        List.of(
            List.of("BILLING_OPS"), List.of("OWNER"), List.of("TENANT_ADMIN"), List.of("ADMIN"))) {
      as(roles);
      mvc.perform(
              post("/api/v1/ledger/postings")
                  .header("Authorization", "Bearer token")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content(postingJson()))
          .andExpect(status().isCreated());
      mvc.perform(
              post("/api/v1/billing/drift")
                  .header("Authorization", "Bearer token")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{}"))
          .andExpect(status().isOk());
    }
  }

  @Test
  void readOnlyCanReadLedger() throws Exception {
    as(List.of("READ_ONLY"));
    when(balanceCache.get(eq(TENANT_A), eq(ACCOUNT_1))).thenReturn(Optional.of(5000L));
    mvc.perform(
            get("/api/v1/ledger/accounts/" + ACCOUNT_1 + "/balance")
                .header("Authorization", "Bearer token"))
        .andExpect(status().isOk());
    when(ledgerService.verifyChain(TENANT_A)).thenReturn(true);
    mvc.perform(get("/api/v1/ledger/verify-chain").header("Authorization", "Bearer token"))
        .andExpect(status().isOk());
  }
}
