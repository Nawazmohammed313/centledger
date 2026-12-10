package com.centledger.web;

import com.centledger.config.TenantContext;
import com.centledger.model.Subscription;
import com.centledger.platform.CursorPage;
import com.centledger.repository.Repositories.SubscriptionRepository;
import com.centledger.service.ProrationService;
import com.centledger.service.SubscriptionService;
import com.centledger.web.ApiDtos.CancelRequest;
import com.centledger.web.ApiDtos.ChangePlanRequest;
import com.centledger.web.ApiDtos.CreateSubscriptionRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.List;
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
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/subscriptions")
@Tag(name = "Subscriptions")
@SecurityRequirement(name = "bearerAuth")
public class SubscriptionController {

  private final SubscriptionService service;
  private final SubscriptionRepository repository;
  private final ProrationService proration;

  public SubscriptionController(
      SubscriptionService service, SubscriptionRepository repository, ProrationService proration) {
    this.service = service;
    this.repository = repository;
    this.proration = proration;
  }

  @Operation(
      summary = "List the tenant's subscriptions",
      description =
          "Tenant-scoped: only subscriptions whose tenantId matches the "
              + "JWT's tenant_id claim are returned.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Subscriptions for this tenant"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping
  public List<Subscription> list(
      @Parameter(description = "Maximum rows returned (1-100)", example = "100")
          @RequestParam(defaultValue = "100")
          int limit) {
    // Bounded: the old unbounded list could return the whole tenant table.
    int capped = Math.max(1, Math.min(limit, 100));
    return repository.findAllByTenantId(
        TenantContext.require(), org.springframework.data.domain.PageRequest.of(0, capped));
  }

  /** Cursor-paginated subscriptions (ADR-0007). Stable under concurrent inserts. */
  @Operation(
      summary = "List subscriptions, cursor-paginated",
      description =
          "The scalable read path for large tenants: an opaque cursor "
              + "(pass back nextCursor verbatim) instead of an offset. A malformed "
              + "cursor is a 400.")
  @ApiResponses({
    @ApiResponse(responseCode = "200", description = "Page of subscriptions with nextCursor"),
    @ApiResponse(responseCode = "400", description = "Malformed cursor"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token")
  })
  @GetMapping("/page")
  public CursorPage.Page<Subscription> page(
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
    java.util.List<Subscription> fetched =
        repository.findPageAfter(
            TenantContext.require(),
            position.timestamp(),
            UUID.fromString(position.id()),
            org.springframework.data.domain.PageRequest.of(0, pageSize + 1));
    return CursorPage.of(
        fetched, pageSize, s -> new CursorPage.Cursor(s.getCreatedAt(), s.getId().toString()));
  }

  @Operation(
      summary = "Get one subscription",
      description =
          "404 when the id is unknown — including when it belongs to "
              + "another tenant, by design (no cross-tenant existence leak).")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "The subscription",
        content = @Content(schema = @Schema(implementation = Subscription.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "404", description = "No subscription with this id in this tenant")
  })
  @GetMapping("/{id}")
  public Subscription get(@PathVariable UUID id) {
    return repository
        .findByIdAndTenantId(id, TenantContext.require())
        .orElseThrow(
            () -> new ResponseStatusException(HttpStatus.NOT_FOUND, "subscription not found"));
  }

  @Operation(
      summary = "Create a subscription",
      description =
          "TENANT_ADMIN or BILLING_OPS only. Starts in TRIALING when the "
              + "plan has a trial, otherwise ACTIVE. The tenant comes from the "
              + "JWT claim, never from the body.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "Subscription created",
        content = @Content(schema = @Schema(implementation = Subscription.class))),
    @ApiResponse(
        responseCode = "400",
        description = "Validation failed (blank planCode, unknown plan)"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks TENANT_ADMIN or BILLING_OPS")
  })
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public Subscription create(@Valid @RequestBody CreateSubscriptionRequest req) {
    return service.create(TenantContext.require(), req.planCode(), Instant.now());
  }

  @Operation(
      summary = "Change plan, with proration",
      description =
          "TENANT_ADMIN or BILLING_OPS only. Returns the cent-exact "
              + "proration: credit for the unused old plan, charge for the new "
              + "plan, net due. Money objects are {cents, currency}.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Proration (creditForUnusedOldPlan, chargeForNewPlan, netDue)",
        content = @Content(schema = @Schema(implementation = ProrationService.Proration.class))),
    @ApiResponse(
        responseCode = "400",
        description = "Validation failed (blank newPlanCode, unknown plan)"),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks TENANT_ADMIN or BILLING_OPS"),
    @ApiResponse(responseCode = "404", description = "No subscription with this id in this tenant"),
    @ApiResponse(
        responseCode = "409",
        description = "Illegal state transition (e.g. plan change on a CANCELED subscription)")
  })
  @PostMapping("/{id}/change-plan")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public ProrationService.Proration changePlan(
      @PathVariable UUID id, @Valid @RequestBody ChangePlanRequest req) {
    return service.changePlan(TenantContext.require(), id, req.newPlanCode(), Instant.now());
  }

  @Operation(
      summary = "Cancel a subscription",
      description =
          "TENANT_ADMIN or BILLING_OPS only. immediately=false (default) "
              + "schedules cancellation at period end; immediately=true cancels now.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "200",
        description = "Updated subscription",
        content = @Content(schema = @Schema(implementation = Subscription.class))),
    @ApiResponse(responseCode = "401", description = "Missing or invalid Bearer token"),
    @ApiResponse(responseCode = "403", description = "Caller lacks TENANT_ADMIN or BILLING_OPS"),
    @ApiResponse(responseCode = "404", description = "No subscription with this id in this tenant"),
    @ApiResponse(responseCode = "409", description = "Illegal state transition (already CANCELED)")
  })
  @PostMapping("/{id}/cancel")
  @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'TENANT_ADMIN', 'BILLING_OPS')")
  public Subscription cancel(@PathVariable UUID id, @RequestBody CancelRequest req) {
    return service.cancel(TenantContext.require(), id, req != null && req.immediately());
  }
}
