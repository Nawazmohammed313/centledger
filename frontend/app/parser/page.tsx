"use client";

import { useCallback, useState } from "react";
import DataTable from "@/components/DataTable";
import { ErrorState } from "@/components/State";
import StatusBadge from "@/components/StatusBadge";
import { api } from "@/lib/api";
import { formatCents, type MatchResult, type ParsedInvoice } from "@/lib/types";
import { useApi } from "@/lib/useApi";

interface ReviewItem {
  id: string;
  key: string;
  invoice: ParsedInvoice;
  decision: "PENDING" | "ACCEPTED" | "REJECTED";
  matched: boolean;
  reason: string;
}

const SAMPLE_TEXT = `Invoice No: INV-2026-0142
Vendor: Acme Demo Co
Date: 2026-12-09
Total: $99.00
Subscription ID: sub_test_acme_001`;

/**
 * Invoice-parsing review queue (FastAPI parser, :8000). The parser
 * holds no data and stores nothing: it parses what it is sent and
 * returns fields + exceptions. Anything it cannot parse with
 * confidence becomes an exception for human review instead of a
 * guessed value — that is the queue on this page.
 *
 * Review decisions (Accept / Reject) are kept in this tab only: there
 * is no parser review endpoint in v0.1, so a decision here does not
 * post anything to the ledger. Matching runs POST /match against
 * ledger refs derived from this tenant's ledger entries.
 */
export default function ParserPage() {
  const [text, setText] = useState(SAMPLE_TEXT);
  const [csv, setCsv] = useState("");
  const [queue, setQueue] = useState<ReviewItem[]>([]);
  const [parseError, setParseError] = useState<string | null>(null);
  const [parsing, setParsing] = useState(false);
  const [matching, setMatching] = useState(false);
  const { data: health, error: healthError } = useApi(useCallback(() => api.parserHealth(), []));

  function addToQueue(
    results: ParsedInvoice[],
    matchMap: Map<string, { matched: boolean; reason: string }> = new Map(),
  ) {
    setQueue((q) => [
      ...q,
      ...results.map((invoice, i) => {
        const key = `${invoice.invoice_number ?? "no-number"}-${Date.now()}-${i}`;
        const m = matchMap.get(invoice.invoice_number ?? "");
        return {
          id: key,
          key,
          invoice,
          decision: "PENDING" as const,
          matched: m?.matched ?? false,
          reason: m?.reason ?? "Not matched yet — run Match against ledger.",
        };
      }),
    ]);
  }

  async function parseText() {
    setParseError(null);
    setParsing(true);
    try {
      addToQueue([await api.parseText(text)]);
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    } finally {
      setParsing(false);
    }
  }

  async function parseCsv() {
    setParseError(null);
    setParsing(true);
    try {
      addToQueue(await api.parseCsv(csv));
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    } finally {
      setParsing(false);
    }
  }

  async function matchAll() {
    setParseError(null);
    setMatching(true);
    try {
      const entries = await api.ledgerEntries();
      const refs = entries
        .filter((e) => e.creditCents > 0)
        .map((e) => ({
          invoice_number: e.memo || e.postingId,
          amount_cents: e.creditCents,
          currency: e.currency,
          posting_id: e.postingId,
        }));
      const pending = queue.filter((q) => q.decision === "PENDING");
      if (pending.length === 0) {
        setParseError("Nothing pending to match — parse an invoice first.");
        return;
      }
      const res = await api.matchParsed(
        pending.map((q) => q.invoice),
        refs,
      );
      const byNumber = new Map<string, MatchResult>();
      for (const r of res.results) {
        if (r.invoice.invoice_number) byNumber.set(r.invoice.invoice_number, r);
      }
      setQueue((q) =>
        q.map((item) => {
          const m = item.invoice.invoice_number
            ? byNumber.get(item.invoice.invoice_number)
            : undefined;
          if (!m || item.decision !== "PENDING") return item;
          return {
            ...item,
            matched: m.matched,
            reason:
              m.reason ||
              (m.matched
                ? `Matched posting ${m.matched_posting_id ?? ""}`
                : "No ledger entry matched."),
          };
        }),
      );
    } catch (err) {
      setParseError(err instanceof Error ? err.message : String(err));
    } finally {
      setMatching(false);
    }
  }

  const pendingCount = queue.filter((q) => q.decision === "PENDING").length;

  return (
    <div>
      <h1 className="text-2xl font-bold">Invoice parser — review queue</h1>
      <p className="mt-1 text-sm text-slate-400">
        Parse synthetic invoice text or CSV with the FastAPI parser, then review anything it
        flagged. Parser status:{" "}
        {health ? (
          <span className="text-emerald-300">ok ({health.service})</span>
        ) : healthError ? (
          <span className="text-red-300">
            unreachable — start the invoice-parser service (port 8000)
          </span>
        ) : (
          "checking…"
        )}
      </p>
      {healthError ? <ErrorState error={healthError} /> : null}
      <div className="mt-4 grid gap-4 lg:grid-cols-2">
        <div className="min-w-0 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <h2 className="font-semibold">Parse invoice text</h2>
          <textarea
            value={text}
            onChange={(e) => setText(e.target.value)}
            rows={7}
            spellCheck={false}
            className="mt-2 w-full rounded-md border border-slate-600 px-3 py-1.5 font-mono text-xs"
          />
          <button
            onClick={parseText}
            disabled={parsing}
            className="mt-2 rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700 disabled:opacity-50"
          >
            {parsing ? "Parsing…" : "Parse text"}
          </button>
        </div>
        <div className="min-w-0 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <h2 className="font-semibold">Parse invoice CSV</h2>
          <p className="mt-1 text-xs text-slate-500">
            One invoice per row. Use the sample CSV in
            invoice-parser/sample-data/synthetic-invoices.csv.
          </p>
          <textarea
            value={csv}
            onChange={(e) => setCsv(e.target.value)}
            rows={7}
            spellCheck={false}
            placeholder="invoice_number,vendor,amount_cents,currency,invoice_date,subscription_id"
            className="mt-2 w-full rounded-md border border-slate-600 px-3 py-1.5 font-mono text-xs"
          />
          <button
            onClick={parseCsv}
            disabled={parsing || csv.trim() === ""}
            className="mt-2 rounded-md bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-indigo-700 disabled:opacity-50"
          >
            {parsing ? "Parsing…" : "Parse CSV"}
          </button>
        </div>
      </div>
      {parseError ? (
        <p
          role="alert"
          className="mt-4 rounded-lg border border-red-800/60 bg-red-950/50 p-4 text-sm text-red-200"
        >
          {parseError}
        </p>
      ) : null}
      <div className="mt-6 flex flex-wrap items-center justify-between gap-3">
        <h2 className="text-lg font-semibold">
          Review queue ({pendingCount} pending of {queue.length})
        </h2>
        <button
          onClick={matchAll}
          disabled={matching || pendingCount === 0}
          className="rounded-md bg-blue-600 px-3 py-1.5 text-sm font-medium text-white hover:bg-blue-700 disabled:opacity-50"
        >
          {matching ? "Matching…" : "Match pending against ledger"}
        </button>
      </div>
      <p className="mt-1 text-xs text-slate-500">
        Matching compares invoice number + amount against this tenant&rsquo;s ledger credit entries.
        Accept / Reject decisions are stored in this tab only — there is no review endpoint in v0.1.
      </p>
      <DataTable
        rows={queue}
        emptyMessage="Queue is empty — parse an invoice above to start a review."
        columns={[
          {
            header: "Invoice",
            render: (q) => (
              <span className="font-mono text-xs">{q.invoice.invoice_number ?? "—"}</span>
            ),
          },
          { header: "Vendor", render: (q) => q.invoice.vendor ?? "—" },
          {
            header: "Amount",
            render: (q) =>
              q.invoice.amount_cents == null
                ? "—"
                : formatCents(q.invoice.amount_cents, q.invoice.currency),
          },
          { header: "Date", render: (q) => q.invoice.invoice_date ?? "—" },
          {
            header: "Exceptions",
            render: (q) =>
              q.invoice.exceptions.length === 0 ? (
                <span className="text-emerald-300">none</span>
              ) : (
                <span className="text-red-300">{q.invoice.exceptions.join(", ")}</span>
              ),
            wrap: true,
          },
          {
            header: "Match",
            render: (q) =>
              q.matched ? (
                <StatusBadge status="PROCESSED" />
              ) : (
                <span className="text-xs text-slate-400">{q.reason}</span>
              ),
            wrap: true,
          },
          {
            header: "Decision",
            render: (q) =>
              q.decision === "PENDING" ? (
                <span className="flex flex-wrap gap-2">
                  <button
                    onClick={() =>
                      setQueue((prev) =>
                        prev.map((i) => (i.key === q.key ? { ...i, decision: "ACCEPTED" } : i)),
                      )
                    }
                    className="rounded-md bg-green-600 px-2 py-0.5 text-xs text-white hover:bg-green-700"
                  >
                    Accept
                  </button>
                  <button
                    onClick={() =>
                      setQueue((prev) =>
                        prev.map((i) => (i.key === q.key ? { ...i, decision: "REJECTED" } : i)),
                      )
                    }
                    className="rounded-md bg-red-600 px-2 py-0.5 text-xs text-white hover:bg-red-700"
                  >
                    Reject
                  </button>
                </span>
              ) : (
                <StatusBadge status={q.decision === "ACCEPTED" ? "PROCESSED" : "FAILED"} />
              ),
          },
        ]}
      />
    </div>
  );
}
