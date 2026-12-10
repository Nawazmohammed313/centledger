"use client";

import { useCallback, useMemo, useState } from "react";
import BarChart from "@/components/BarChart";
import DataTable from "@/components/DataTable";
import { ErrorState, Loading, RefreshButton } from "@/components/State";
import StatusBadge from "@/components/StatusBadge";
import { api } from "@/lib/api";
import { countBy, formatCents } from "@/lib/types";
import { useApi } from "@/lib/useApi";

export default function InvoicesPage() {
  const [status, setStatus] = useState("ALL");
  const { data, error, loading, refresh } = useApi(useCallback(() => api.invoices(), []));
  const filtered = useMemo(
    () => (data ?? []).filter((i) => status === "ALL" || i.status === status),
    [data, status],
  );
  const openBalance = useMemo(
    () =>
      (data ?? [])
        .filter((i) => i.status === "OPEN")
        .reduce((s, i) => s + (i.amountCents - i.amountPaidCents), 0),
    [data],
  );

  return (
    <div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">Invoices</h1>
          <p className="mt-1 text-sm text-slate-400">
            {data
              ? `Open balance: ${formatCents(openBalance)} across ${filtered.length} shown invoice(s).`
              : null}
          </p>
        </div>
        <RefreshButton onClick={refresh} />
      </div>
      <div className="mt-4">
        <select
          value={status}
          onChange={(e) => setStatus(e.target.value)}
          aria-label="Filter by status"
          className="rounded-md border border-slate-600 px-3 py-1.5 text-sm"
        >
          {["ALL", "DRAFT", "OPEN", "PAID", "VOID", "UNCOLLECTIBLE"].map((s) => (
            <option key={s} value={s}>
              {s === "ALL" ? "All statuses" : s}
            </option>
          ))}
        </select>
      </div>
      {loading ? <Loading label="Loading invoices…" /> : null}
      {error ? <ErrorState error={error} onRetry={refresh} /> : null}
      {!loading && !error && data ? (
        <div className="mt-4 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <BarChart title="Invoices by status" data={countBy(data, (i) => i.status)} />
        </div>
      ) : null}
      {!loading && !error ? (
        <DataTable
          rows={filtered}
          emptyMessage={
            data?.length === 0
              ? "No invoices for this tenant yet."
              : "No invoices with this status."
          }
          columns={[
            {
              header: "Number",
              render: (i) => <span className="font-mono text-xs">{i.number}</span>,
            },
            { header: "Amount", render: (i) => formatCents(i.amountCents, i.currency) },
            { header: "Paid", render: (i) => formatCents(i.amountPaidCents, i.currency) },
            {
              header: "Due",
              render: (i) => formatCents(i.amountCents - i.amountPaidCents, i.currency),
            },
            { header: "Status", render: (i) => <StatusBadge status={i.status} /> },
            {
              header: "Stripe",
              render: (i) =>
                i.stripeInvoiceId ? (
                  <span className="font-mono text-xs">{i.stripeInvoiceId}</span>
                ) : (
                  "—"
                ),
            },
            { header: "Due at", render: (i) => (i.dueAt ? i.dueAt.slice(0, 10) : "—") },
          ]}
        />
      ) : null}
    </div>
  );
}
