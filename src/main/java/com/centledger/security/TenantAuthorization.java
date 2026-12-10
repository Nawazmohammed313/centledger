package com.centledger.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Tenant / identity helpers for {@code @PreAuthorize} expressions and controllers. The tenant
 * always comes from the JWT's {@code tenant_id} claim — never from a request parameter, header or
 * body — so a caller cannot ask for another tenant's data by changing the URL. {@link
 * #isTenant(String)} is the resource-ownership check used where an endpoint takes a tenant in the
 * path.
 */
@Component("tenantAuthorization")
public class TenantAuthorization {

  public Jwt currentJwt() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.getPrincipal() instanceof Jwt jwt ? jwt : null;
  }

  public String currentUsername() {
    Jwt jwt = currentJwt();
    return jwt == null ? null : jwt.getSubject();
  }

  public String currentTenantId() {
    Jwt jwt = currentJwt();
    return jwt == null ? null : jwt.getClaimAsString("tenant_id");
  }

  /** True when the caller's token belongs to the given tenant. */
  public boolean isTenant(String tenantId) {
    String current = currentTenantId();
    return tenantId != null && tenantId.equals(current);
  }
}
