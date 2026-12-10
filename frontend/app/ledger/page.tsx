"use client";

import { useCallback } from "react";
import DataTable from "@/components/DataTable";
import { ErrorState, Loading, RefreshButton } from "@/components/State";
import { api } from "@/lib/api";
import { formatCents } from "@/lib/types";
import { useApi } from "@/lib/useApi";

/**
 * Double-entry ledger: append-only entries with a SHA-256 hash chain.
 * The chain verification result comes from the API; entries are listed
 * oldest-first, matching the API's ordering.
 */
export default function LedgerPage() {
  const fetchAll = useCallback(async () => {
    const [entries, chain] = await Promise.all([api.ledgerEntries(), api.verifyChain()]);
    return { entries, chain };
  }, []);
  const { data, error, loading, refresh } = useApi(fetchAll, []);

  return (
    <div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">Ledger</h1>
          <p className="mt-1 text-sm text-slate-400">
            Append-only double-entry postings. A correction is a new reversing entry — entries are
            never edited or deleted.
          </p>
        </div>
        <RefreshButton onClick={refresh} />
      </div>
      {loading ? <Loading label="Loading ledger entries…" /> : null}
      {error ? <ErrorState error={error} onRetry={refresh} /> : null}
      {data ? (
        <div
          className={`mt-6 rounded-lg border p-4 text-sm ${data.chain.valid ? "border-emerald-800/60 bg-emerald-950/50 text-emerald-200" : "border-red-800/60 bg-red-950/50 text-red-200"}`}
        >
          <p className="font-semibold">
            Hash chain:{" "}
            {data.chain.valid ? "valid" : "INVALID — investigate before posting anything"}
          </p>
          <p className="mt-1">
            {data.entries.length} entries for this tenant. Each entry links to the previous
            entry&rsquo;s hash.
          </p>
        </div>
      ) : null}
      {!loading && !error && data ? (
        <DataTable
          rows={data.entries}
          emptyMessage="No ledger entries for this tenant yet."
          columns={[
            { header: "Posted", render: (e) => e.postedAt.replace("T", " ").slice(0, 19) },
            {
              header: "Posting",
              render: (e) => <span className="font-mono text-xs">{e.postingId.slice(0, 8)}…</span>,
            },
            {
              header: "Account",
              render: (e) => <span className="font-mono text-xs">{e.accountId.slice(0, 8)}…</span>,
            },
            {
              header: "Debit",
              render: (e) => (e.debitCents ? formatCents(e.debitCents, e.currency) : "—"),
            },
            {
              header: "Credit",
              render: (e) => (e.creditCents ? formatCents(e.creditCents, e.currency) : "—"),
            },
            { header: "Memo", render: (e) => e.memo || "—", wrap: true },
            {
              header: "Hash",
              render: (e) => (
                <span className="font-mono text-xs" title={e.entryHash}>
                  {e.entryHash.slice(0, 12)}…
                </span>
              ),
            },
          ]}
        />
      ) : null}
    </div>
  );
}
