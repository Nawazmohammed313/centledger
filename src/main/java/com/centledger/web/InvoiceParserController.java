package com.centledger.web;

import com.centledger.config.TenantContext;
import com.centledger.model.Invoice;
import com.centledger.repository.Repositories.InvoiceRepository;
import com.centledger.service.InvoiceParserClient;
import com.centledger.service.InvoiceParserClient.LedgerEntryRefDto;
import com.centledger.service.InvoiceParserClient.MatchResponseDto;
import com.centledger.service.InvoiceParserClient.ParsedInvoiceDto;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import java.util.UUID;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Server-side invoice parsing and matching (ADR-0008).
 *
 * <p>The dashboard already calls the parser directly for its review queue, but it cannot match
 * against the real ledger — it has no database access. These endpoints close that gap: the API
 * reads the caller's own ledger refs and sends them to the parser's {@code /match}, which returns
 * exact matches and exceptions.
 *
 * <p>Operator tools, not billing writes: parse/match never change billing state, never auto-post a
 * match, and never block billing — when the parser is down they return 503 ({@code
 * ParserUnavailableException}, mapped by {@code GlobalExceptionHandler}). Tenant scoping: {@code
 * /match} builds refs only from the JWT tenant's invoices ({@code TenantContext.require()}), so one
 * tenant's invoices can never be matched against another's. The parser itself is tenant-agnostic
 * and stores nothing (ADR-0004).
 */
@RestController
@RequestMapping("/api/v1/invoices/parser")
@Tag(name = "Invoice Parser")
@SecurityRequirement(name = "bearerAuth")
public class InvoiceParserController {

  public record ParseTextRequest(@NotBlank String text) {}

  public record ParseCsvRequest(@NotBlank String csv) {}

  public record MatchInvoicesRequest(@NotNull @NotEmpty List<ParsedInvoiceDto> invoices) {}

  private final InvoiceParserClient parser;
  private final InvoiceRepository invoices;

  public InvoiceParserController(InvoiceParserClient parser, InvoiceRepository invoices) {
    this.parser = parser;
    this.invoices = invoices;
  }

  @Operation(
      summary = "Parse invoice plain text (server-side)",
      description =
          "TENANT_ADMIN or BILLING_OPS only. Parses the text with the "
              + "FastAPI invoice-parser and returns fields + exceptions. Never "
              + "changes billing state. Returns 503 when the parser is down.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Parsed invoice (fields + exceptions)",
        content = @Content(schema = @Schema(implementation = ParsedInvoiceDto.class))),
    @ApiResponse(responseCode = "400", description = "Validation failed (blank text)"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks TENANT_ADMIN or BILLING_OPS"),
    @ApiResponse(responseCode = "503", description = "Invoice parser unavailable")
  })
  @PostMapping("/parse/text")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public ParsedInvoiceDto parseText(@Valid @RequestBody ParseTextRequest req) {
    return parser.parseText(req.text());
  }

  @Operation(
      summary = "Parse invoice CSV (server-side)",
      description =
          "TENANT_ADMIN or BILLING_OPS only. One result per CSV row. "
              + "Never changes billing state. Returns 503 when the parser is down.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "One parsed invoice per row",
        content = @Content(schema = @Schema(implementation = ParsedInvoiceDto.class))),
    @ApiResponse(responseCode = "400", description = "Validation failed (blank csv)"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks TENANT_ADMIN or BILLING_OPS"),
    @ApiResponse(responseCode = "503", description = "Invoice parser unavailable")
  })
  @PostMapping("/parse/csv")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public List<ParsedInvoiceDto> parseCsv(@Valid @RequestBody ParseCsvRequest req) {
    return parser.parseCsv(req.csv());
  }

  @Operation(
      summary = "Match parsed invoices against this tenant's ledger",
      description =
          "TENANT_ADMIN or BILLING_OPS only. Builds ledger refs only "
              + "from the JWT tenant's invoices, so one tenant's invoices can "
              + "never be matched against another's. Matching is exact only "
              + "(invoice number + amount in cents + currency); anything else "
              + "is an exception for human review — a near-match is never "
              + "auto-posted. Never changes billing state. Returns 503 when the "
              + "parser is down.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Match results + matched/exceptions counts",
        content = @Content(schema = @Schema(implementation = MatchResponseDto.class))),
    @ApiResponse(responseCode = "400", description = "Validation failed (empty invoices list)"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks TENANT_ADMIN or BILLING_OPS"),
    @ApiResponse(responseCode = "503", description = "Invoice parser unavailable")
  })
  @PostMapping("/match")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public MatchResponseDto match(@Valid @RequestBody MatchInvoicesRequest req) {
    UUID tenantId = TenantContext.require();
    List<LedgerEntryRefDto> refs =
        invoices.findAllByTenantId(tenantId).stream().map(this::toRef).toList();
    return parser.match(req.invoices(), refs);
  }

  private LedgerEntryRefDto toRef(Invoice invoice) {
    // posting_id is the centledger invoice id in this wiring: the
    // matcher's matched_posting_id names the invoice a human
    // should review, not a ledger posting.
    return new LedgerEntryRefDto(
        invoice.getNumber(),
        invoice.getAmountCents(),
        invoice.getCurrency(),
        invoice.getId().toString());
  }
}
