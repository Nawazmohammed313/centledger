package com.centledger.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.centledger.config.TenantFilter;
import com.centledger.model.Invoice;
import com.centledger.repository.InvoiceRepository;
import com.centledger.resilience.ParserUnavailableException;
import com.centledger.security.AuditLogService;
import com.centledger.security.SecurityConfig;
import com.centledger.service.InvoiceParserClient;
import com.centledger.service.InvoiceParserClient.MatchResponseDto;
import com.centledger.service.InvoiceParserClient.ParsedInvoiceDto;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Parser endpoints through the real HTTP layer: unauthenticated requests are denied, a READ_ONLY
 * token cannot parse, a BILLING_OPS token can — match is scoped to the JWT tenant's invoices, and a
 * down parser is a 503, never a 500. Written in a VM without Java/Maven — run {@code mvn test}
 * before claiming a green build.
 */
@WebMvcTest(InvoiceParserController.class)
@Import({SecurityConfig.class, TenantFilter.class})
class InvoiceParserControllerTest {

  @Autowired MockMvc mockMvc;

  @MockBean JwtDecoder jwtDecoder;
  // SecurityConfig also defines a JwtEncoder bean, which needs DemoKeyService, and a
  // filterChain that needs AuditLogService; the slice has none of those, so mock them —
  // nothing under test encodes a token or audits.
  @MockBean JwtEncoder jwtEncoder;
  @MockBean AuditLogService auditLog;
  @MockBean InvoiceParserClient parser;
  @MockBean InvoiceRepository invoices;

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
  void unauthenticatedParseIsDenied() throws Exception {
    mockMvc
        .perform(
            post("/api/v1/invoices/parser/parse/text")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Invoice INV-1 $49.99\"}"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void readOnlyRoleCannotParse() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("READ_ONLY")));
    mockMvc
        .perform(
            post("/api/v1/invoices/parser/parse/text")
                .header("Authorization", "Bearer test-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Invoice INV-1 $49.99\"}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void billingOpsCanParse() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("BILLING_OPS")));
    when(parser.parseText("Invoice INV-1 $49.99"))
        .thenReturn(
            new ParsedInvoiceDto("INV-1", "Acme", 4999L, "USD", "2026-12-01", null, List.of()));
    mockMvc
        .perform(
            post("/api/v1/invoices/parser/parse/text")
                .header("Authorization", "Bearer test-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Invoice INV-1 $49.99\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.invoice_number").value("INV-1"))
        .andExpect(jsonPath("$.amount_cents").value(4999));
  }

  @Test
  void matchIsScopedToTheClaimTenant() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("BILLING_OPS")));
    Invoice invoice = new Invoice(TENANT_A, null, "INV-1", 4999);
    when(invoices.findAllByTenantId(TENANT_A)).thenReturn(List.of(invoice));
    ParsedInvoiceDto parsed =
        new ParsedInvoiceDto("INV-1", "Acme", 4999L, "USD", "2026-12-01", null, List.of());
    when(parser.match(eq(List.of(parsed)), any()))
        .thenReturn(new MatchResponseDto(List.of(), 1, 0));

    mockMvc
        .perform(
            post("/api/v1/invoices/parser/match")
                .header("Authorization", "Bearer test-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content(
                    "{\"invoices\":[{\"invoice_number\":\"INV-1\",\"vendor\":\"Acme\","
                        + "\"amount_cents\":4999,\"currency\":\"USD\",\"invoice_date\":\"2026-12-01\","
                        + "\"subscription_id\":null,\"exceptions\":[]}]}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.matched").value(1));

    // The tenant id is never taken from the request: the repository is
    // asked for exactly the claim tenant, so no URL can leak another
    // tenant's invoices into the match.
    verify(invoices).findAllByTenantId(TENANT_A);
    verify(parser).match(eq(List.of(parsed)), any());
  }

  @Test
  void parserDownIsServiceUnavailable() throws Exception {
    decoderReturns(jwtWith(TENANT_A, List.of("BILLING_OPS")));
    when(parser.parseText(any()))
        .thenThrow(new ParserUnavailableException("invoice-parser unavailable after 3 attempt(s)"));
    mockMvc
        .perform(
            post("/api/v1/invoices/parser/parse/text")
                .header("Authorization", "Bearer test-token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"text\":\"Invoice INV-1 $49.99\"}"))
        .andExpect(status().isServiceUnavailable())
        .andExpect(jsonPath("$.error").value("parser_unavailable"));
  }
}
