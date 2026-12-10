"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { clearToken, getClaims, getTenantId, getRoles, isExpired } from "@/lib/auth";
import { SEEDED_TENANTS } from "@/lib/types";

/**
 * Tenant switcher. The tenant is NOT chosen from a server list — there
 * is no tenants list endpoint, and the API derives the tenant from the
 * JWT's `tenant_id` claim. So this bar shows the tenant (and roles)
 * decoded from the current token, links to /login to sign in with a
 * token for another tenant, and offers sign-out. The seeded tenant
 * names are shown as reference so a reviewer can tell which demo
 * tenant a token id belongs to.
 */
export default function TenantSwitcher() {
  const [tenantId, setTenantId] = useState<string | null>(null);
  const [roles, setRoles] = useState<string[]>([]);
  const [expired, setExpired] = useState(false);

  useEffect(() => {
    setTenantId(getTenantId());
    setRoles(getRoles());
    setExpired(isExpired());
  }, []);

  const tenant = SEEDED_TENANTS.find((t) => t.id === tenantId);

  return (
    <div className="border-b border-indigo-800/60 bg-indigo-950/50">
      <div className="mx-auto flex max-w-6xl flex-wrap items-center gap-2 px-4 py-2 text-xs">
        {tenantId ? (
          <>
            <span className="font-medium text-indigo-100">
              Tenant: {tenant ? `${tenant.name} (${tenant.slug})` : tenantId}
            </span>
            <span className="text-indigo-300">
              Roles: {roles.length > 0 ? roles.join(", ") : "none in token"}
            </span>
            {expired ? (
              <span className="font-medium text-red-300">Token expired — sign in again.</span>
            ) : null}
            <Link
              href="/login"
              className="rounded-md border border-indigo-700 bg-slate-800 px-2 py-1 hover:bg-indigo-900/50"
            >
              Switch tenant (sign in with another token)
            </Link>
            <button
              onClick={() => {
                clearToken();
                window.location.href = "/login";
              }}
              className="rounded-md border border-indigo-700 bg-slate-800 px-2 py-1 hover:bg-indigo-900/50"
            >
              Sign out
            </button>
          </>
        ) : (
          <>
            <span className="text-indigo-100">
              Not signed in — the API needs a JWT with a tenant_id claim.
            </span>
            <Link
              href="/login"
              className="rounded-md bg-indigo-600 px-2 py-1 font-medium text-white hover:bg-indigo-700"
            >
              Sign in
            </Link>
          </>
        )}
        <span className="text-indigo-400">
          Claims are decoded client-side from your token; the token never leaves this browser except
          as a Bearer header to the API.
        </span>
      </div>
    </div>
  );
}

export function useTenantClaims() {
  return getClaims();
}
