package com.centledger.web;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** Request DTOs for the API. Validation happens here, before any service call. */
public final class ApiDtos {
  private ApiDtos() {}

  public record CreateSubscriptionRequest(@NotBlank String planCode) {}

  public record ChangePlanRequest(@NotBlank String newPlanCode) {}

  public record CancelRequest(boolean immediately) {}

  public record RecordUsageRequest(
      @NotNull UUID subscriptionId,
      @NotBlank String metric,
      @Min(0) long quantity,
      @NotBlank String idempotencyKey) {}

  public record PostLedgerRequest(
      @NotNull UUID debitAccountId,
      @NotNull UUID creditAccountId,
      @Min(1) long amountCents,
      String memo,
      String idempotencyKey) {}

  public record ErrorResponse(String error, String detail) {}
}
