import { clearTokens, getRefreshToken, getToken, refreshTokens } from "./auth";
import type {
  DunningAttempt,
  Invoice,
  LedgerEntry,
  MatchResult,
  ParsedInvoice,
  Subscription,
} from "./types";

const BASE = process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080";
const PARSER_BASE = process.env.NEXT_PUBLIC_PARSER_BASE_URL ?? "http://localhost:8000";

export class ApiError extends Error {
  status: number;
  constructor(path: string, status: number) {
    super(
      status === 401
        ? `API ${path} needs a valid JWT (HTTP 401). Sign in on /login with a token whose tenant_id claim matches the tenant you want to view.`
        : status === 403
          ? `API ${path} forbade this action (HTTP 403). Writes need the Owner/Admin (TENANT_ADMIN/BILLING_OPS) role, and the token's tenant must match.`
          : `API ${path} failed: HTTP ${status}`,
    );
    this.status = status;
  }
}

async function request<T>(base: string, path: string, init?: RequestInit, auth = true): Promise<T> {
  const doFetch = async () => {
    const headers: Record<string, string> = { "Content-Type": "application/json" };
    if (auth) {
      const token = getToken();
      if (token) headers["Authorization"] = `Bearer ${token}`;
    }
    return fetch(`${base}${path}`, {
      ...init,
      headers: { ...headers, ...(init?.headers as Record<string, string> | undefined) },
      cache: "no-store",
    });
  };
  let res = await doFetch();
  // Expired access token (Java API only — the parser has no auth):
  // rotate the refresh token once and retry. If that fails, the
  // session is over — clear it and go to /login.
  if (auth && res.status === 401 && getRefreshToken()) {
    const refreshed = await refreshTokens();
    if (refreshed) {
      res = await doFetch();
    }
  }
  if (auth && res.status === 401 && typeof window !== "undefined") {
    clearTokens();
    if (!window.location.pathname.startsWith("/login")) {
      window.location.href = "/login";
    }
  }
  if (!res.ok) throw new ApiError(path, res.status);
  if (res.status === 204) return undefined as T;
  const text = await res.text();
  return text ? (JSON.parse(text) as T) : (undefined as T);
}

const apiReq = <T>(path: string, init?: RequestInit) => request<T>(BASE, path, init, true);
const parserReq = <T>(path: string, init?: RequestInit) =>
  request<T>(PARSER_BASE, path, init, false);

export const api = {
  subscriptions: () => apiReq<Subscription[]>("/api/v1/subscriptions"),
  createSubscription: (planCode: string) =>
    apiReq<Subscription>("/api/v1/subscriptions", {
      method: "POST",
      body: JSON.stringify({ planCode }),
    }),
  changePlan: (id: string, newPlanCode: string) =>
    apiReq<{ creditForUnusedOldPlan?: unknown; chargeForNewPlan?: unknown; netDue?: unknown }>(
      `/api/v1/subscriptions/${id}/change-plan`,
      { method: "POST", body: JSON.stringify({ newPlanCode }) },
    ),
  cancelSubscription: (id: string, immediately: boolean) =>
    apiReq<Subscription>(`/api/v1/subscriptions/${id}/cancel`, {
      method: "POST",
      body: JSON.stringify({ immediately }),
    }),
  invoices: () => apiReq<Invoice[]>("/api/v1/invoices"),
  ledgerEntries: () => apiReq<LedgerEntry[]>("/api/v1/ledger/entries"),
  verifyChain: () => apiReq<{ valid: boolean }>("/api/v1/ledger/verify-chain"),
  dunning: (subscriptionId: string) =>
    apiReq<DunningAttempt[]>(`/api/v1/subscriptions/${subscriptionId}/dunning`),
  usageTotal: (subscriptionId: string, metric: string) =>
    apiReq<{ total: number }>(
      `/api/v1/usage/${subscriptionId}/${encodeURIComponent(metric)}/total`,
    ),
  recordUsage: (subscriptionId: string, metric: string, quantity: number, idempotencyKey: string) =>
    apiReq<{ stored: boolean; total: number }>("/api/v1/usage", {
      method: "POST",
      body: JSON.stringify({ subscriptionId, metric, quantity, idempotencyKey }),
    }),
  /** Invoice parser (FastAPI, :8000). It has no auth — it parses what it is sent and stores nothing. */
  parserHealth: () => parserReq<{ status: string; service: string }>("/health"),
  parseText: (text: string) =>
    parserReq<ParsedInvoice>("/parse/text", { method: "POST", body: JSON.stringify({ text }) }),
  parseCsv: (csv: string) =>
    parserReq<ParsedInvoice[]>("/parse/csv", { method: "POST", body: JSON.stringify({ csv }) }),
  matchParsed: (
    invoices: ParsedInvoice[],
    ledgerEntries: {
      invoice_number: string;
      amount_cents: number;
      currency?: string;
      posting_id?: string;
    }[],
  ) =>
    parserReq<{ results: MatchResult[]; matched: number; exceptions: number }>("/match", {
      method: "POST",
      body: JSON.stringify({ invoices, ledger_entries: ledgerEntries }),
    }),
};
export { BASE as apiBaseUrl, PARSER_BASE as parserBaseUrl };
