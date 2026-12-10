package com.centledger.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/**
 * Roles, least privilege by default.
 *
 * <p>Hierarchy (each role includes the permissions of the ones below it — enforced by the
 * {@code @PreAuthorize} expressions on the controllers, which list every role allowed, never by a
 * hierarchy bean that could silently widen access):
 *
 * <ul>
 *   <li>{@code OWNER} — everything, including destructive actions (void invoice).
 *   <li>{@code ADMIN} — all writes except Owner-only destructive ones.
 *   <li>{@code MEMBER} — reads plus operational writes (ingest usage events, run reconciliation).
 *   <li>{@code READ_ONLY} — reads only; any write is 403.
 * </ul>
 *
 * A token with no recognised role can authenticate but is authorised for nothing: deny by default.
 *
 * <p><b>Legacy aliases (centledger only).</b> This project shipped before the canonical role names
 * with {@code TENANT_ADMIN} and {@code BILLING_OPS} in its tokens and {@code @PreAuthorize}
 * expressions. Both names are still honoured so existing tokens and tests keep working: {@code
 * TENANT_ADMIN} maps to OWNER <em>and</em> to {@code ROLE_TENANT_ADMIN}; {@code BILLING_OPS} maps
 * to ADMIN <em>and</em> to {@code ROLE_BILLING_OPS}. New tokens should carry the canonical names;
 * the controller expressions list both.
 */
public final class Roles {
  public static final String OWNER = "OWNER";
  public static final String ADMIN = "ADMIN";
  public static final String MEMBER = "MEMBER";
  public static final String READ_ONLY = "READ_ONLY";

  /** Legacy role names, still honoured (mapped to OWNER / ADMIN). */
  public static final String TENANT_ADMIN = "TENANT_ADMIN";

  public static final String BILLING_OPS = "BILLING_OPS";

  /** Every role the demo login and invitations accept. */
  public static final List<String> ALL = List.of(OWNER, ADMIN, MEMBER, READ_ONLY);

  private Roles() {}

  public static boolean isKnown(String role) {
    return role != null
        && (ALL.contains(role) || TENANT_ADMIN.equals(role) || BILLING_OPS.equals(role));
  }

  /**
   * Maps the JWT {@code roles} claim to Spring Security authorities. Unknown entries are dropped
   * (never trusted blindly); a token with no known roles gets no authorities and therefore passes
   * no {@code @PreAuthorize} check. Legacy names grant both the canonical authority and their own,
   * so old and new expressions both match.
   */
  public static List<GrantedAuthority> authoritiesFor(Collection<String> roles) {
    if (roles == null) {
      return List.of();
    }
    LinkedHashSet<GrantedAuthority> authorities = new LinkedHashSet<>();
    for (String role : roles) {
      if (role == null) {
        continue;
      }
      switch (role) {
        case TENANT_ADMIN -> {
          authorities.add(new SimpleGrantedAuthority("ROLE_" + OWNER));
          authorities.add(new SimpleGrantedAuthority("ROLE_" + TENANT_ADMIN));
        }
        case BILLING_OPS -> {
          authorities.add(new SimpleGrantedAuthority("ROLE_" + ADMIN));
          authorities.add(new SimpleGrantedAuthority("ROLE_" + BILLING_OPS));
        }
        default -> {
          if (isKnown(role)) {
            authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
          }
        }
      }
    }
    return new ArrayList<>(authorities);
  }

  /** Canonicalises a role for storage: legacy names become OWNER / ADMIN. */
  public static String canonical(String role) {
    return switch (role) {
      case TENANT_ADMIN -> OWNER;
      case BILLING_OPS -> ADMIN;
      default -> role;
    };
  }
}
