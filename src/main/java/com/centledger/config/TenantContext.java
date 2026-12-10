package com.centledger.config;

import java.util.UUID;

/**
 * Per-request tenant, carried in a ThreadLocal and populated by TenantFilter from the JWT claim.
 * Cleared after every request. Services never guess a tenant: a missing tenant is an error.
 */
public final class TenantContext {

  private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

  private TenantContext() {}

  public static void set(UUID tenantId) {
    CURRENT.set(tenantId);
  }

  public static UUID require() {
    UUID id = CURRENT.get();
    if (id == null) {
      throw new IllegalStateException("no tenant in context — request is not tenant-scoped");
    }
    return id;
  }

  public static void clear() {
    CURRENT.remove();
  }
}
