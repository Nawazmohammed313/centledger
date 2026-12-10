"use client";

import { useCallback, useState } from "react";
import DataTable from "@/components/DataTable";
import { ErrorState, Loading, RefreshButton } from "@/components/State";
import StatusBadge from "@/components/StatusBadge";
import { canWrite } from "@/lib/auth";
import { api } from "@/lib/api";
import { SEEDED_PLANS, type DunningAttempt } from "@/lib/types";
import { useApi } from "@/lib/useApi";

export default function SubscriptionsPage() {
  const { data, error, loading, refresh } = useApi(useCallback(() => api.subscriptions(), []));
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [dunning, setDunning] = useState<DunningAttempt[]>([]);
  const [dunningError, setDunningError] = useState<string | null>(null);
  const [dunningLoading, setDunningLoading] = useState(false);
  const [planCode, setPlanCode] = useState("growth");
  const [actionMsg, setActionMsg] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const writable = canWrite();

  async function showDunning(id: string) {
    setSelectedId(id);
    setDunningError(null);
    setDunningLoading(true);
    try {
      setDunning(await api.dunning(id));
    } catch (err) {
      setDunningError(err instanceof Error ? err.message : String(err));
    } finally {
      setDunningLoading(false);
    }
  }

  async function create() {
    setActionMsg(null);
    setActionError(null);
    setBusyId("new");
    try {
      const sub = await api.createSubscription(planCode);
      setActionMsg(`Created subscription ${sub.id} on plan “${planCode}” (status ${sub.status}).`);
      refresh();
    } catch (err) {
      setActionError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusyId(null);
    }
  }

  async function cancel(id: string) {
    setActionMsg(null);
    setActionError(null);
    setBusyId(id);
    try {
      const sub = await api.cancelSubscription(id, false);
      setActionMsg(`Subscription ${sub.id} will cancel at period end (status ${sub.status}).`);
      refresh();
    } catch (err) {
      setActionError(err instanceof Error ? err.message : String(err));
    } finally {
      setBusyId(null);
    }
  }

  return (
    <div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">Subscriptions</h1>
          <p className="mt-1 text-sm text-slate-400">
            Trials, dunning, and plan changes for this tenant. Writes need the TENANT_ADMIN or
            BILLING_OPS role.
          </p>
        </div>
        <RefreshButton onClick={refresh} />
      </div>
      {!writable ? (
        <p className="mt-4 rounded-lg border border-amber-800/60 bg-amber-950/50 p-3 text-sm text-amber-200">
          Your token has no TENANT_ADMIN / BILLING_OPS role, so create / cancel buttons are hidden.
          Reads still work. The API enforces this too — the UI hiding a button is not the security
          boundary.
        </p>
      ) : null}
      {loading ? <Loading label="Loading subscriptions…" /> : null}
      {error ? <ErrorState error={error} onRetry={refresh} /> : null}
      {!loading && !error ? (
        <DataTable
          rows={data ?? []}
          emptyMessage="No subscriptions for this tenant yet."
          columns={[
            {
              header: "ID",
              render: (s) => <span className="font-mono text-xs">{s.id.slice(0, 8)}…</span>,
            },
            {
              header: "Plan",
              render: (s) => <span className="font-mono text-xs">{s.planId.slice(0, 8)}…</span>,
            },
            { header: "Status", render: (s) => <StatusBadge status={s.status} /> },
            {
              header: "Trial ends",
              render: (s) => (s.trialEndsAt ? s.trialEndsAt.slice(0, 10) : "—"),
            },
            {
              header: "Period end",
              render: (s) => (s.currentPeriodEnd ? s.currentPeriodEnd.slice(0, 10) : "—"),
            },
            {
              header: "Stripe",
              render: (s) =>
                s.stripeSubscriptionId ? (
                  <span className="font-mono text-xs">{s.stripeSubscriptionId}</span>
                ) : (
                  "—"
                ),
            },
            {
              header: "Actions",
              render: (s) => (
                <span className="flex flex-wrap gap-2">
                  <button
                    onClick={() => showDunning(s.id)}
                    className="rounded-md border border-slate-600 bg-slate-800 px-2 py-0.5 text-xs hover:bg-slate-700/60"
                  >
                    Dunning
                  </button>
                  {writable ? (
                    <button
                      onClick={() => cancel(s.id)}
                      disabled={busyId === s.id}
                      className="rounded-md border border-red-800/60 bg-slate-800 px-2 py-0.5 text-xs text-red-300 hover:bg-red-900/40 disabled:opacity-50"
                    >
                      Cancel at period end
                    </button>
                  ) : null}
                </span>
              ),
            },
          ]}
        />
      ) : null}
      {selectedId ? (
        <div className="mt-6 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <h2 className="font-semibold">
            Dunning history — <span className="font-mono text-xs">{selectedId}</span>
          </h2>
          {dunningLoading ? <p className="mt-2 text-sm text-slate-400">Loading…</p> : null}
          {dunningError ? (
            <p role="alert" className="mt-2 text-sm text-red-300">
              {dunningError}
            </p>
          ) : null}
          {!dunningLoading && !dunningError ? (
            <DataTable
              rows={dunning}
              emptyMessage="No dunning attempts for this subscription — no failed payments recorded."
              columns={[
                { header: "#", render: (d) => String(d.attemptNumber) },
                { header: "Outcome", render: (d) => <StatusBadge status={d.outcome} /> },
                {
                  header: "Next retry",
                  render: (d) =>
                    d.nextRetryAt ? d.nextRetryAt.replace("T", " ").slice(0, 19) : "—",
                },
                { header: "Failure reason", render: (d) => d.failureReason ?? "—", wrap: true },
              ]}
            />
          ) : null}
        </div>
      ) : null}
      {writable ? (
        <form
          className="mt-6 rounded-lg border border-slate-700/60 bg-slate-800 p-4"
          onSubmit={(e) => {
            e.preventDefault();
            create();
          }}
        >
          <h2 className="font-semibold">Create a subscription</h2>
          <p className="mt-1 text-xs text-slate-500">
            Plans are seeded catalogue data (starter / growth / scale). There is no plans list
            endpoint in v0.1, so the plan list below comes from the migration seed, not the API.
          </p>
          <div className="mt-3 flex flex-wrap gap-3">
            <select
              value={planCode}
              onChange={(e) => setPlanCode(e.target.value)}
              aria-label="Plan code"
              className="rounded-md border border-slate-600 px-3 py-1.5 text-sm"
            >
              {SEEDED_PLANS.map((p) => (
                <option key={p.code} value={p.code}>
                  {p.name} — {p.priceCents / 100}{" "}
                  {p.billingInterval === "MONTH" ? "/ month" : "/ year"} ({p.trialDays}-day trial)
                </option>
              ))}
            </select>
            <button
              type="submit"
              disabled={busyId === "new"}
              className="rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700 disabled:opacity-50"
            >
              {busyId === "new" ? "Creating…" : "Create"}
            </button>
          </div>
          {actionMsg ? (
            <p role="status" className="mt-3 text-sm text-emerald-300">
              {actionMsg}
            </p>
          ) : null}
          {actionError ? (
            <p role="alert" className="mt-3 text-sm text-red-300">
              {actionError}
            </p>
          ) : null}
        </form>
      ) : null}
    </div>
  );
}
