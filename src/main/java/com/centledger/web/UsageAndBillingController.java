package com.centledger.web;

import com.centledger.config.TenantContext;
import com.centledger.model.DunningAttempt;
import com.centledger.model.Invoice;
import com.centledger.repository.Repositories.DunningAttemptRepository;
import com.centledger.repository.Repositories.InvoiceRepository;
import com.centledger.service.DriftDetectionService;
import com.centledger.service.UsageMeteringService;
import com.centledger.web.ApiDtos.RecordUsageRequest;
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

/** Usage metering, invoices, dunning history and drift reporting. */
@RestController
@RequestMapping("/api/v1")
@Tag(name = "Usage & Billing")
@SecurityRequirement(name = "bearerAuth")
public class UsageAndBillingController {

  private final UsageMeteringService usage;
  private final InvoiceRepository invoices;
  private final DunningAttemptRepository dunningAttempts;
  private final DriftDetectionService drift;

  public UsageAndBillingController(
      UsageMeteringService usage,
      InvoiceRepository invoices,
      DunningAttemptRepository dunningAttempts,
      DriftDetectionService drift) {
    this.usage = usage;
    this.invoices = invoices;
    this.dunningAttempts = dunningAttempts;
    this.drift = drift;
  }

  @Operation(
      summary = "Record metered usage",
      description =
          "TENANT_ADMIN or BILLING_OPS only. The idempotencyKey in the "
              + "body makes replays safe: the same key stores the usage once and "
              + "returns stored=false on replay. Returns whether the event was "
              + "stored and the running total for the subscription + metric.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "Usage recorded (or replayed): {\"stored\": <bool>, \"total\": <long>}"),
    @ApiResponse(
        responseCode = "400",
        description =
            "Validation failed (missing subscriptionId/metric, negative quantity, blank"
                + " idempotencyKey)"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks TENANT_ADMIN or BILLING_OPS"),
    @ApiResponse(responseCode = "404", description = "No subscription with this id in this tenant")
  })
  @PostMapping("/usage")
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public Map<String, Object> recordUsage(@Valid @RequestBody RecordUsageRequest req) {
    boolean stored =
        usage.record(
            TenantContext.require(),
            req.subscriptionId(),
            req.metric(),
            req.quantity(),
            req.idempotencyKey());
    return Map.of(
        "stored",
        stored,
        "total",
        usage.total(TenantContext.require(), req.subscriptionId(), req.metric()));
  }

  @Operation(
      summary = "Total usage for a subscription + metric",
      description = "Tenant-scoped running total (0 when nothing recorded).")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Total: {\"total\": <long>}"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping("/usage/{subscriptionId}/{metric}/total")
  public Map<String, Long> usageTotal(
      @PathVariable UUID subscriptionId, @PathVariable String metric) {
    return Map.of("total", usage.total(TenantContext.require(), subscriptionId, metric));
  }

  @Operation(
      summary = "List the tenant's invoices",
      description = "Tenant-scoped. Bounded: limit is capped at 100.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Invoices for this tenant",
        content = @Content(schema = @Schema(implementation = Invoice.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping("/invoices")
  public List<Invoice> invoices(
      @Parameter(description = "Maximum rows returned (1-100)", example = "100")
          @RequestParam(defaultValue = "100")
          int limit) {
    // Bounded: the old unbounded list could return the whole tenant table.
    int capped = Math.max(1, Math.min(limit, 100));
    return invoices.findAllByTenantId(
        TenantContext.require(), org.springframework.data.domain.PageRequest.of(0, capped));
  }

  @Operation(
      summary = "Dunning history for a subscription",
      description = "Tenant-scoped. Attempts are ordered by attempt number, oldest first.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Dunning attempts for the subscription",
        content = @Content(schema = @Schema(implementation = DunningAttempt.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping("/subscriptions/{id}/dunning")
  public List<DunningAttempt> dunning(@PathVariable UUID id) {
    return dunningAttempts.findAllByTenantIdAndSubscriptionIdOrderByAttemptNumberAsc(
        TenantContext.require(), id);
  }

  /**
   * Drift report. The Stripe snapshot is supplied by the caller (the reconciler job); in production
   * it is fetched from Stripe's API. An empty snapshot means "no Stripe data supplied", not "no
   * drift".
   */
  @Operation(
      summary = "Detect drift between the local ledger and a Stripe snapshot",
      description =
          "Supply a map of Stripe subscription id to Stripe status; the "
              + "response lists subscriptions whose local status disagrees. An "
              + "empty snapshot means \"no Stripe data supplied\", not \"no drift\".")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Drift entries (empty when nothing disagrees)",
        content = @Content(schema = @Schema(implementation = DriftDetectionService.Drift.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @PostMapping("/billing/drift")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public List<DriftDetectionService.Drift> drift(@RequestBody Map<String, String> stripeStates) {
    return drift.detect(stripeStates == null ? Map.of() : stripeStates);
  }
}
