package com.centledger.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Populates TenantContext from the JWT's `tenant_id` claim. Requests without a tenant claim (e.g.
 * the Stripe webhook) simply have no tenant — services that need one fail loudly via
 * TenantContext.require().
 *
 * <p>One exception: an <em>authenticated</em> JWT with no {@code tenant_id} claim calling {@code
 * /api/v1/**} is rejected here with 403. A token without a tenant cannot act on any tenant, and
 * letting it through would only fail later with a 409 from {@code TenantContext.require()} — a 403
 * is the honest answer (authenticated, but authorised for nothing) and it keeps the cross-tenant
 * contract uniform: wrong tenant is 403, a resource belonging to another tenant is 404
 * (indistinguishable from not-found, no existence leak).
 */
@Component
public class TenantFilter extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    try {
      Authentication auth = SecurityContextHolder.getContext().getAuthentication();
      if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
        String tenantId = jwt.getClaimAsString("tenant_id");
        if (tenantId != null) {
          TenantContext.set(UUID.fromString(tenantId));
        } else if (request.getRequestURI() != null
            && request.getRequestURI().startsWith("/api/v1/")) {
          response.setStatus(HttpServletResponse.SC_FORBIDDEN);
          response.setContentType("application/json");
          response
              .getWriter()
              .write("{\"error\":\"forbidden\",\"message\":\"This token carries no tenant.\"}");
          return;
        }
      }
      chain.doFilter(request, response);
    } finally {
      TenantContext.clear();
    }
  }
}
