"use client";

import { useCallback } from "react";
import BarChart from "@/components/BarChart";
import { EmptyState, ErrorState, Loading, RefreshButton } from "@/components/State";
import StatCard from "@/components/StatCard";
import { getTenantId } from "@/lib/auth";
import { api } from "@/lib/api";
import { countBy, formatCents } from "@/lib/types";
import { useApi } from "@/lib/useApi";

/**
 * Tenant overview. All reads are tenant-scoped by the JWT's tenant_id
 * claim — the API returns only this tenant's rows (Postgres RLS backs
 * that up). A 401 here means "sign in on /login", not "no data".
 */
export default function DashboardPage() {
  const fetchAll = useCallback(async () => {
    const [subscriptions, invoices, entries, chain] = await Promise.all([
      api.subscriptions(),
      api.invoices(),
      api.ledgerEntries(),
      api.verifyChain(),
    ]);
    return { subscriptions, invoices, entries, chain };
  }, []);
  const { data, error, loading, refresh } = useApi(fetchAll, [], 60_000);
  const tenantId = typeof window === "undefined" ? null : getTenantId();

  if (!tenantId && !loading) {
    return (
      <div>
        <h1 className="text-2xl font-bold">Billing overview</h1>
        <p className="mt-4 rounded-lg border border-indigo-800/60 bg-indigo-950/50 p-4 text-sm text-indigo-200">
          Sign in first — the API needs a JWT with a <code>tenant_id</code> claim before it returns
          any tenant data.{" "}
          <a href="/login" className="underline">
            Go to sign-in
          </a>
          .
        </p>
      </div>
    );
  }
  if (loading && !data) return <Loading label="Loading tenant overview…" />;
  if (error && !data) return <ErrorState error={error} onRetry={refresh} />;
  if (!data) return <EmptyState message="No data returned by the API." />;

  const { subscriptions, invoices, entries, chain } = data;
  const openTotal = invoices
    .filter((i) => i.status === "OPEN")
    .reduce((s, i) => s + (i.amountCents - i.amountPaidCents), 0);
  const trials = subscriptions.filter((s) => s.status === "TRIALING").length;
  const dunning = subscriptions.filter(
    (s) => s.status === "DUNNING" || s.status === "PAST_DUE",
  ).length;

  return (
    <div>
      {/* Gradient hero, following the Creative Edition direction (dark
          premium dashboard). Provisional: the centledger creative
          export (page 03 of the Figma file) is still pending — see
          docs/designs/README.md — so this hero follows the edition's
          direction rather than copying a Figma frame. */}
      <div className="hero-gradient -mx-4 -mt-6 rounded-b-2xl px-4 py-8 sm:px-6">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <p className="text-xs font-semibold uppercase tracking-widest text-white/70">
              CentLedger · Multi-tenant SaaS billing
            </p>
            <h1 className="mt-2 text-2xl font-bold text-white sm:text-3xl">Billing overview</h1>
            <p className="mt-2 text-sm text-white/80">
              Synthetic demo data for this tenant only. Stripe test mode only.
            </p>
          </div>
          <div className="flex items-center gap-3">
            <span className="rounded-full bg-slate-950/60 px-3 py-1 text-xs font-semibold text-emerald-300">
              ● Demo data
            </span>
            <RefreshButton onClick={refresh} />
          </div>
        </div>
      </div>
      {error ? (
        <p className="mt-3 text-sm text-amber-300">
          Showing last good data — refresh failed: {error.message}
        </p>
      ) : null}
      <div className="mt-6 grid grid-cols-1 gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <StatCard
          label="Subscriptions"
          value={String(subscriptions.length)}
          hint={`${trials} trialing`}
          accent="bg-indigo-400"
        />
        <StatCard
          label="Open invoice balance"
          value={formatCents(openTotal)}
          hint={`${invoices.filter((i) => i.status === "OPEN").length} open invoice(s)`}
          accent="bg-teal-400"
        />
        <StatCard
          label="In dunning / past due"
          value={String(dunning)}
          hint="See Subscriptions → dunning history"
          accent="bg-amber-400"
        />
        <StatCard
          label="Ledger hash chain"
          value={chain.valid ? "Valid" : "INVALID"}
          hint={`${entries.length} entries loaded`}
          accent="bg-emerald-400"
        />
      </div>
      <div className="mt-6 grid gap-4 lg:grid-cols-2">
        <div className="min-w-0 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <BarChart
            title="Subscriptions by status"
            data={countBy(subscriptions, (s) => s.status)}
          />
        </div>
        <div className="min-w-0 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <BarChart title="Invoices by status" data={countBy(invoices, (i) => i.status)} />
        </div>
      </div>
    </div>
  );
}
