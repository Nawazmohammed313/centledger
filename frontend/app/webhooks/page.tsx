"use client";

/**
 * Stripe webhooks. There is NO webhook-events list endpoint in the
 * v0.1 Java API, so this page cannot show a live table of deliveries
 * — and it does not fake one. It documents the real contract (test
 * mode only, signature-verified, idempotent by Stripe event id) and
 * the shape of a stored WebhookEvent, so a reviewer can see what the
 * backend records and where to look (StripeWebhookService, ADR-0003).
 * The actionable surfaces are /parser (review queue) and /ledger.
 */
export default function WebhooksPage() {
  return (
    <div>
      <h1 className="text-2xl font-bold">Stripe webhooks</h1>
      <p className="mt-1 text-sm text-slate-400">
        Test mode only. Deliveries are signature-verified and idempotent — the Stripe event id is
        the primary key.
      </p>
      <div className="mt-6 grid gap-4 lg:grid-cols-2">
        <div className="min-w-0 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <h2 className="font-semibold">How it works</h2>
          <ul className="mt-2 list-disc space-y-1 pl-5 text-sm text-slate-300">
            <li>
              Endpoint: <code>POST /api/v1/webhooks/stripe</code> (public by necessity — auth is the
              Stripe signature).
            </li>
            <li>
              Signature is verified in <code>StripeWebhookService</code> before any payload is
              trusted; a failed signature returns 400.
            </li>
            <li>
              The event id is claimed before dispatch, so a duplicate delivery is acknowledged
              without re-processing (always 200, including duplicates — Stripe retries any non-2xx).
            </li>
            <li>
              Processing states: RECEIVED → PROCESSED, or DUPLICATE_SKIPPED / FAILED with an error
              message.
            </li>
            <li>
              Only test-mode keys are accepted (<code>StripeConfig</code> enforces this); live keys
              are rejected.
            </li>
          </ul>
        </div>
        <div className="min-w-0 rounded-lg border border-slate-700/60 bg-slate-800 p-4">
          <h2 className="font-semibold">What a stored webhook event contains</h2>
          <div className="overflow-x-auto">
            <table className="mt-2 w-full text-left text-sm">
              <tbody>
                {[
                  ["id", "Stripe event id, e.g. evt_test_… — the idempotency key"],
                  ["tenant_id", "Tenant the event belongs to (null until resolved)"],
                  ["event_type", "e.g. invoice.paid, customer.subscription.updated"],
                  ["status", "RECEIVED / PROCESSED / DUPLICATE_SKIPPED / FAILED"],
                  ["stripe_created", "Stripe's creation timestamp for the event"],
                  ["error_message", "Set when processing failed"],
                  ["received_at / processed_at", "Local timestamps"],
                ].map(([k, v]) => (
                  <tr key={k} className="border-b last:border-0">
                    <td className="py-1.5 pr-3 font-mono text-xs">{k}</td>
                    <td className="py-1.5 text-slate-300">{v}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
      </div>
      <p className="mt-4 rounded-lg border border-amber-800/60 bg-amber-950/50 p-4 text-sm text-amber-200">
        Honest gap: there is no <code>GET /api/v1/webhooks</code> endpoint in v0.1, so this page
        shows no delivery table. Adding a tenant-scoped list endpoint is a roadmap item; until then,
        verify deliveries via the Stripe test-mode dashboard / CLI and the API logs, and use the{" "}
        <a href="/parser" className="underline">
          invoice-parser review queue
        </a>{" "}
        for exception handling.
      </p>
    </div>
  );
}
