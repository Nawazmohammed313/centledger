package com.centledger.web;

import com.centledger.config.TenantContext;
import com.centledger.model.LedgerEntry;
import com.centledger.platform.CursorPage;
import com.centledger.platform.LedgerBalanceCache;
import com.centledger.repository.LedgerEntryRepository;
import com.centledger.service.LedgerService;
import com.centledger.service.LedgerTemplates;
import com.centledger.web.ApiDtos.PostLedgerRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/ledger")
@Tag(name = "Ledger")
@SecurityRequirement(name = "bearerAuth")
public class LedgerController {

  private final LedgerService ledger;
  private final LedgerEntryRepository entries;
  private final LedgerBalanceCache balanceCache;

  public LedgerController(
      LedgerService ledger, LedgerEntryRepository entries, LedgerBalanceCache balanceCache) {
    this.ledger = ledger;
    this.entries = entries;
    this.balanceCache = balanceCache;
  }

  /** Post a balanced two-leg entry. Returns the posting id. */
  @Operation(
      summary = "Post a balanced two-leg entry",
      description =
          "TENANT_ADMIN or BILLING_OPS only. One debit leg and one credit "
              + "leg for the same amountCents; an unbalanced posting is a 400 and "
              + "nothing is written. The posting goes through the "
              + "two_leg_posting double-entry template (ADR-0011), which is "
              + "verified to sum to zero before anything is written, and the "
              + "posting plus its outbox event commit in one transaction "
              + "(ADR-0012). The idempotencyKey in the body makes replays "
              + "safe: the same key returns the original postingId instead of "
              + "posting twice. Returns the posting id.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "Posting written: {\"postingId\": \"<uuid>\"}"),
    @ApiResponse(responseCode = "400", description = "Validation failed, or unbalanced posting"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks TENANT_ADMIN or BILLING_OPS"),
    @ApiResponse(responseCode = "409", description = "Idempotency conflict")
  })
  @PostMapping("/postings")
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public Map<String, UUID> post(@Valid @RequestBody PostLedgerRequest req) {
    UUID tenantId = TenantContext.require();
    UUID postingId =
        ledger.postWithTemplate(
            tenantId,
            LedgerTemplates.TWO_LEG_POSTING.name(),
            Map.of("amount", req.amountCents()),
            Map.of("debitAccount", req.debitAccountId(), "creditAccount", req.creditAccountId()),
            req.memo(),
            req.idempotencyKey());
    // Eager invalidation: a posting must be visible on the next balance read.
    balanceCache.invalidate(tenantId, req.debitAccountId());
    balanceCache.invalidate(tenantId, req.creditAccountId());
    return Map.of("postingId", postingId);
  }

  @Operation(
      summary = "Balance of one account, in cents",
      description =
          "Tenant-scoped. Served from a read-through cache (30 s TTL, "
              + "Redis failure falls back to Postgres); a posting invalidates "
              + "the affected accounts immediately.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Balance in cents: {\"balanceCents\": <long>}"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping("/accounts/{accountId}/balance")
  public Map<String, Long> balance(@PathVariable UUID accountId) {
    UUID tenantId = TenantContext.require();
    // Read-through cache (ADR-0007): 30 s TTL, Redis failure falls back to Postgres.
    long balance =
        balanceCache
            .get(tenantId, accountId)
            .orElseGet(
                () -> {
                  long computed = ledger.balanceCents(tenantId, accountId);
                  balanceCache.put(tenantId, accountId, computed);
                  return computed;
                });
    return Map.of("balanceCents", balance);
  }

  @Operation(
      summary = "List ledger entries (oldest first)",
      description =
          "Tenant-scoped. Optionally filtered to one account. Bounded: "
              + "limit is capped at 100.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Ledger entries, oldest first",
        content = @Content(schema = @Schema(implementation = LedgerEntry.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping("/entries")
  public List<LedgerEntry> entries(
      @Parameter(description = "Only entries for this account") @RequestParam(required = false)
          UUID accountId,
      @Parameter(description = "Maximum rows returned (1-100)", example = "100")
          @RequestParam(defaultValue = "100")
          int limit) {
    UUID tenantId = TenantContext.require();
    // Bounded: the ledger is append-only and grows without bound.
    int capped = Math.max(1, Math.min(limit, 100));
    if (accountId != null) {
      return entries.findAllByTenantIdAndAccountIdOrderByPostedAtAsc(tenantId, accountId).stream()
          .limit(capped)
          .toList();
    }
    return entries.findAllByTenantIdOrderByPostedAtAsc(tenantId).stream().limit(capped).toList();
  }

  /**
   * Cursor-paginated ledger entries (ADR-0007): the scalable audit-trail read path. A missing
   * cursor starts at the beginning; a malformed cursor is a 400. The nil UUID is the start-of-table
   * id.
   */
  @Operation(
      summary = "List ledger entries, cursor-paginated",
      description =
          "The scalable audit-trail read path: an opaque cursor (pass back "
              + "nextCursor verbatim) instead of an offset. A malformed cursor is a 400.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Page of ledger entries with nextCursor"),
    @ApiResponse(responseCode = "400", description = "Malformed cursor"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping("/entries/page")
  public CursorPage.Page<LedgerEntry> entriesPage(
      @Parameter(description = "Page size (capped at 100)", example = "50")
          @RequestParam(defaultValue = "50")
          int limit,
      @Parameter(
              description =
                  "Opaque cursor from a previous page's nextCursor; omit for the first page")
          @RequestParam(required = false)
          String cursor) {
    int pageSize = CursorPage.limit(limit, 50, 100);
    CursorPage.Cursor position = CursorPage.resolve(cursor);
    List<LedgerEntry> fetched =
        entries.findPageAfter(
            TenantContext.require(),
            position.timestamp(),
            UUID.fromString(position.id()),
            org.springframework.data.domain.PageRequest.of(0, pageSize + 1));
    return CursorPage.of(
        fetched, pageSize, e -> new CursorPage.Cursor(e.getPostedAt(), e.getId().toString()));
  }

  @Operation(
      summary = "Verify the ledger hash chain for this tenant",
      description =
          "Recomputes every entry hash from genesis. Returns {\"valid\": false} "
              + "(still 200) when any entry has been tampered with.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "{\"valid\": true} when the chain is intact, false otherwise"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping("/verify-chain")
  public Map<String, Boolean> verifyChain() {
    return Map.of("valid", ledger.verifyChain(TenantContext.require()));
  }
}
