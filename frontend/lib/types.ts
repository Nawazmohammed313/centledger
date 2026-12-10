export interface Subscription {
  id: string;
  tenantId: string;
  planId: string;
  status:
    | "TRIALING"
    | "ACTIVE"
    | "PAST_DUE"
    | "UNPAID"
    | "CANCELED"
    | "INCOMPLETE"
    | "INCOMPLETE_EXPIRED"
    | "DUNNING";
  stripeSubscriptionId: string | null;
  currentPeriodStart: string | null;
  currentPeriodEnd: string | null;
  trialEndsAt: string | null;
  cancelAtPeriodEnd: boolean;
  createdAt: string;
  updatedAt: string;
}

export interface Invoice {
  id: string;
  tenantId: string;
  subscriptionId: string | null;
  number: string;
  amountCents: number;
  amountPaidCents: number;
  currency: string;
  status: "DRAFT" | "OPEN" | "PAID" | "VOID" | "UNCOLLECTIBLE";
  stripeInvoiceId: string | null;
  dueAt: string | null;
  createdAt: string;
}

export interface LedgerEntry {
  id: string;
  tenantId: string;
  postingId: string;
  accountId: string;
  debitCents: number;
  creditCents: number;
  currency: string;
  memo: string;
  previousHash: string;
  entryHash: string;
  idempotencyKey: string | null;
  postedAt: string;
}

export type DunningOutcome = "RETRY_SCHEDULED" | "RETRIED" | "RECOVERED" | "EXHAUSTED" | "CANCELED";

export interface DunningAttempt {
  id: string;
  tenantId: string;
  subscriptionId: string;
  invoiceId: string | null;
  attemptNumber: number;
  outcome: DunningOutcome;
  nextRetryAt: string | null;
  failureReason: string | null;
  createdAt: string;
}

/**
 * Catalogue plans seeded by V1__init.sql. There is NO plans list
 * endpoint in v0.1, so the UI cannot fetch plans — it names the seeded
 * codes and lets the user type a code. Do not present these as live API data.
 */
export const SEEDED_PLANS = [
  { code: "starter", name: "Starter", priceCents: 2900, billingInterval: "MONTH", trialDays: 14 },
  { code: "growth", name: "Growth", priceCents: 9900, billingInterval: "MONTH", trialDays: 14 },
  { code: "scale", name: "Scale", priceCents: 29900, billingInterval: "MONTH", trialDays: 0 },
];

/** Seeded demo tenants (scripts/seed.sql). Shown as reference only — the tenant comes from the JWT. */
export const SEEDED_TENANTS = [
  { id: "11111111-1111-1111-1111-111111111111", slug: "acme-demo", name: "Acme Demo Co" },
  { id: "22222222-2222-2222-2222-222222222222", slug: "globex-demo", name: "Globex Demo Ltd" },
];

export interface ParsedInvoice {
  invoice_number: string | null;
  vendor: string | null;
  amount_cents: number | null;
  currency: string;
  invoice_date: string | null;
  subscription_id: string | null;
  exceptions: string[];
}

export interface MatchResult {
  invoice: ParsedInvoice;
  matched: boolean;
  matched_posting_id: string | null;
  reason: string;
}

/** Format integer cents as dollars, e.g. 4999 -> "$49.99". */
export function formatCents(cents: number, currency = "USD"): string {
  return new Intl.NumberFormat("en-US", { style: "currency", currency }).format(cents / 100);
}

export function countBy<T>(rows: T[], key: (row: T) => string): { label: string; value: number }[] {
  const counts = new Map<string, number>();
  for (const row of rows) counts.set(key(row), (counts.get(key(row)) ?? 0) + 1);
  return Array.from(counts.entries())
    .map(([label, value]) => ({ label, value }))
    .sort((a, b) => b.value - a.value);
}
