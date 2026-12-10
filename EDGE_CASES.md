# CentLedger — edge cases handled

Every row below is implemented in code and covered by a named test in
this repo. "Behaviour" is what the system does; "Test" is the test that
pins it. Nothing in this file is aspirational: if it is not in code and
in a test, it is listed under **Known gaps** instead.

Verification status (Dec 2026): the Java tests were written in a build
VM without Java/Maven/Docker, so they are **not yet run** — `mvn test`
must be run in CI / a dev machine before treating them as green. The
Python invoice-parser tests **were run**: 21 passed (6 pre-existing +
15 new), `pytest tests/` in `invoice-parser/`.

Inspiration credit: the SaaS billing model follows Gopal Sabhadiya's
publicly described SaaS billing work (multi-tenant ledger, Stripe
webhooks, dunning, invoice parsing).

## Stripe webhooks

| Edge case | Behaviour | Test |
|---|---|---|
| Duplicate webhook delivery (same Stripe event id) | Claimed by primary key; second delivery returns `DUPLICATE_SKIPPED` and does nothing | `WebhookIdempotencyTest.duplicateEventIdIsNeverProcessedTwice` |
| Same invoice paid twice (duplicate `invoice.payment_succeeded`) | Handler checks status `PAID` first — second application is a no-op | `WebhookIdempotencyTest.paidInvoiceIsNotAppliedTwice` |
| Partial payment (`amount_paid` < invoice amount) | Amount recorded, status stays OPEN; invoice is **not** marked PAID on a partial | `StripeWebhookEdgeCasesTest.partialPaymentIsRecordedButNotMarkedPaid` |
| Full payment / overpayment | Marked PAID (overpayment settles the invoice; the excess is a refund decision, not an OPEN invoice) | `StripeWebhookEdgeCasesTest.fullPaymentIsMarkedPaid`, `...overpaymentIsMarkedPaid` |
| Zero-amount invoice | `$0 paid` is fully paid | `StripeWebhookEdgeCasesTest.zeroAmountInvoiceIsPaidWithZeroPaid` |
| Payment in the wrong currency | Not applied at all — a EUR payment never settles a USD invoice; left for drift review | `StripeWebhookEdgeCasesTest.currencyMismatchIsNotApplied` |
| Missing Stripe currency field | Applied (falls back to the local currency) | `StripeWebhookEdgeCasesTest.missingStripeCurrencyFallsBackToApplying` |
| Out-of-order delivery | Event older than last applied write minus a 5s grace is ignored as stale | `StripeWebhookEdgeCasesTest.staleEventIsOlderThanLastWriteMinusGrace` |
| Stale boundary (4s old) | Inside the grace — processed | same test as above |
| Event with no `created` timestamp | Never treated as stale — processed, not dropped | `StripeWebhookEdgeCasesTest.nullCreatedOrUpdatedAtIsNeverStale` |
| Unknown Stripe subscription status | `mapStripeStatus` throws — the webhook row goes `FAILED` for the DLQ runbook instead of guessing `PAST_DUE` (the old default would have put a healthy subscription into dunning on a future Stripe status) | `StripeWebhookEdgeCasesTest.unknownStripeStatusThrowsInsteadOfGuessingPastDue` |
| All known Stripe statuses | Mapped (trialing/active/past_due/unpaid/canceled/incomplete/incomplete_expired) | `StripeWebhookEdgeCasesTest.allKnownStripeStatusesMap` |
| `invoice.payment_failed` for a canceled subscription | No dunning — a failure for a pre-cancellation invoice must not resurrect it | `StripeWebhookService.handleInvoiceFailed` guard; `DunningEdgeCasesTest.failureForCanceledSubscriptionIsRejected` |
| Invoice not yet synced locally | Handler returns; the drift report catches it | pre-existing `StripeWebhookService` behaviour |
| Unknown event type | Recorded, not failed | pre-existing `StripeWebhookService.dispatch` |

## Dunning (failed payment → retry → success)

| Edge case | Behaviour | Test |
|---|---|---|
| Retry schedule | +1 day, +3 days, +7 days, then UNPAID | `DunningServiceTest.scheduleIsOneThreeSevenDaysThenExhausted` |
| Three failures then UNPAID; recovery restores ACTIVE | As scheduled | `DunningServiceTest.threeFailuresThenUnpaidAndRecoveryRestoresActive` |
| Same invoice failing twice (two distinct Stripe events) | Consumes **one** dunning attempt — the second failure returns the existing attempt | `DunningEdgeCasesTest.sameInvoiceFailingTwiceConsumesOneAttempt` |
| Different invoices failing | Separate attempts | `DunningEdgeCasesTest.differentInvoicesConsumeSeparateAttempts` |
| Failure for a canceled subscription | Rejected (`IllegalStateException`), no attempt written | `DunningEdgeCasesTest.failureForCanceledSubscriptionIsRejected` |
| Recovery is idempotent | A duplicate `payment_succeeded` after recovery is a no-op, not a second `RECOVERED` row | `DunningEdgeCasesTest.recoveryIsIdempotent` |
| Payment for a canceled subscription | Rejected — recovery never resurrects a CANCELED subscription | `DunningEdgeCasesTest.recoveryOfCanceledSubscriptionIsRejected` |
| Recovery after exhaustion (UNPAID) | Still restores ACTIVE | `DunningEdgeCasesTest.recoveryAfterExhaustionStillRestoresActive` |

## Ledger

| Edge case | Behaviour | Test |
|---|---|---|
| Balanced posting only | Unbalanced rejected, nothing written | `LedgerBalanceTest.unbalancedPostingIsRejectedAndWritesNothing` |
| Balances reconcile to the cent (100 postings) | Exact | `LedgerBalanceTest.manyPostingsReconcileToTheCent` |
| Replay of an idempotency key | Returns the original postingId, writes nothing new | `LedgerBalanceTest.replayingIdempotencyKeyWritesNothingNew` |
| Tampered hash chain | `verifyChain` returns false | `LedgerBalanceTest.hashChainVerifiesAndDetectsTampering` |
| Negative leg / both-sides leg / zero leg | Rejected in `Leg` (a negative leg is not a reversal; a leg must move money on exactly one side) | `LedgerEdgeCasesTest.legRejectsNegativeAmounts`, `...legRejectsBothSidesAndZeroLeg` |
| Zero-amount posting | Rejected | `LedgerEdgeCasesTest.zeroAmountPostingIsRejected` |
| Multi-currency posting (EUR) | Currency is an explicit parameter, part of the hashed bytes, and stored on the entry — `verifyChain` passes for EUR | `LedgerEdgeCasesTest.eurPostingVerifiesChain` |
| Invalid currency code | Rejected (must be a 3-letter ISO code, uppercase) | `LedgerEdgeCasesTest.invalidCurrencyIsRejected` |
| Refund / credit | `postReversal` swaps every leg in the original currency; balances net to zero, chain still verifies | `LedgerEdgeCasesTest.reversalNetsBalancesToZeroAndChainStillVerifies` |
| Reversal of an unknown posting | Rejected | `LedgerEdgeCasesTest.reversalOfUnknownPostingThrows` |
| Empty tenant | Chain verifies (vacuously true); balance is 0 | `LedgerEdgeCasesTest.emptyTenantChainVerifiesAndBalanceIsZero` |

## Subscriptions, proration, drift

| Edge case | Behaviour | Test |
|---|---|---|
| Half-period upgrade / downgrade | $15 credit / $30 charge / $15 net on $30→$60 at half period | `ProrationServiceTest.halfPeriodUpgrade`, `...downgradeProducesNegativeNetDue` |
| Change on period start | Full-period difference (credit old, charge new) | `ProrationEdgeCasesTest.changeAtPeriodStartChargesFullDifference` |
| Change on period end | Rejected (nothing remains to prorate; silently returning 0 would hide a caller that meant "next period") | `ProrationEdgeCasesTest.changeAtPeriodEndIsRejected` |
| Leap February 2028 (29 days) | Credit 1552 / charge 3103 / net 1551 | `ProrationEdgeCasesTest.leapFebruary2028Uses29Days` |
| DST-spanning period (Mar–Apr 2026, America/New_York) | Proration uses elapsed seconds (2,674,800s, not 31×86,400s): net 1551, where a naive day-count would give 1548 | `ProrationEdgeCasesTest.dstSpanningPeriodUsesElapsedSecondsNotWallClockDays` |
| Negative plan price | Rejected | `ProrationEdgeCasesTest.negativePriceIsRejected` |
| Money parsing | Exact, no floats; `1.234` and `abc` rejected | `ProrationServiceTest.moneyParsingIsExact` |
| Cancellation credit | Unused remainder only; full refund at period start; period-end cancellation rejected here (use `cancelAtPeriodEnd`) | `ProrationEdgeCasesTest.cancelCreditMidPeriodRefundsUnusedRemainder`, `...cancelCreditAtPeriodEndIsRejected` |
| Trial boundary | `isInTrial` is false exactly at `trialEndsAt` | `ProrationEdgeCasesTest.trialEndsExactlyAtTrialEndInstant` |
| Plan change in trial | Free (plan switches, nothing owed) | `SubscriptionServiceEdgeCasesTest.changePlanInTrialIsFree` |
| Plan change on a CANCELED subscription | Rejected | `SubscriptionServiceEdgeCasesTest.changePlanOnCanceledSubscriptionIsRejected` |
| Plan change with no billing period | Rejected (`IllegalStateException`, not an NPE) | `SubscriptionServiceEdgeCasesTest.changePlanWithoutBillingPeriodIsRejected` |
| Cancel twice | Idempotent no-op, still CANCELED | `SubscriptionServiceEdgeCasesTest.cancelTwiceIsIdempotent` |
| Cancel at period end | Stays ACTIVE with the flag set | `SubscriptionServiceEdgeCasesTest.cancelAtPeriodEndKeepsSubscriptionActive` |
| Drift: null Stripe snapshot | Treated as empty — every linked subscription is reported missing | `DriftEdgeCasesTest.nullSnapshotReportsEveryLinkedSubscriptionMissing` |
| Drift: empty snapshot | Every linked subscription reported missing | `DriftEdgeCasesTest.emptySnapshotReportsEveryLinkedSubscriptionMissing` |
| Drift: unlinked subscription (no Stripe id) | Skipped — nothing to compare | `DriftEdgeCasesTest.unlinkedSubscriptionIsSkipped` |
| Drift: unknown Stripe status string | Reported as drift, not an error | `DriftEdgeCasesTest.unknownStripeStatusIsReportedAsDriftNotAnError` |
| Drift: DUNNING vs `past_due` | No false drift (DUNNING normalises to `past_due`) | `DriftEdgeCasesTest.dunningNormalisesToPastDueSoNoFalseDrift`, `WebhookIdempotencyTest.driftNormalisationMapsDunningToPastDue` |
| Drift: case-insensitive comparison | `ACTIVE` vs `active` is not drift | `DriftEdgeCasesTest.stripeStatusComparisonIsCaseInsensitive` |

## Usage metering

| Edge case | Behaviour | Test |
|---|---|---|
| Duplicate delivery (same idempotency key, same tenant) | Stored once; second `record` returns false | `UsageMeteringEdgeCasesTest.duplicateKeySameTenantIsIgnored` |
| Same key, different tenant | Independent — the key is scoped by tenant | `UsageMeteringEdgeCasesTest.sameKeyDifferentTenantIsIndependent` |
| Null / blank idempotency key | Rejected (a retry could never be deduped; the DB column is NOT NULL, so this used to fail at flush time) | `UsageMeteringEdgeCasesTest.nullOrBlankIdempotencyKeyIsRejected` |
| Blank metric / negative quantity | Rejected | `UsageMeteringEdgeCasesTest.blankMetricIsRejected`, `...negativeQuantityIsRejected` |
| Zero quantity | Accepted | `UsageMeteringEdgeCasesTest.zeroQuantityIsAccepted` |
| Total for an unknown subscription | 0 | `UsageMeteringEdgeCasesTest.totalForUnknownSubscriptionIsZero` |
| Metered-charge overflow | `ArithmeticException`, never a wrapped total | `UsageMeteringEdgeCasesTest.meteredChargeOverflowThrows` |

## Invoice parser (Python — tests run, 21 passed)

| Edge case | Behaviour | Test |
|---|---|---|
| Empty document / empty CSV / header-only CSV | `empty_document` exception / no rows (never a crash or a guessed invoice) | `test_parse_empty_document`, `test_empty_csv_returns_no_rows`, `test_header_only_csv_returns_no_rows` |
| Missing amount / vendor / number / date | Named exception per missing field, `is_complete` false | `test_parse_text_missing_amount_is_an_exception_not_a_guess`, `test_parse_csv_rows_and_bad_rows` |
| Invalid calendar date (`2026-13-45`) | `invalid_invoice_date` — a regex match is not a date | `test_invalid_calendar_date_is_an_exception` |
| US date format (`01/15/2026`) | Parses | `test_us_date_format_parses` |
| Negative total / credit note (`Total: -$29.00`) | `amount_cents` -2900, complete — a minus outside the amount group is honoured; `-29.50` is -2950, not -2850 | `test_negative_total_is_a_credit_not_a_missing_amount`, `test_negative_amount_cents_arithmetic` |
| Malformed CSV rows (too few columns, bad amount, empty row) | One exception-carrying row each, never dropped, never a crash | `test_malformed_rows_become_exceptions_not_crashes` |
| UTF-8 BOM in CSV | Stripped — otherwise the first header is corrupted and every row loses its invoice number | `test_bom_csv_parses` |
| Lowercase currency in CSV | Normalised to uppercase | `test_csv_lowercase_currency_is_normalised` |
| Huge file | `iter_parse_csv` streams row by row (5,000-row file yields lazily); the whole file is never held as parsed objects | `test_iter_parse_csv_streams_row_by_row` |
| Amount mismatch (incl. 1¢) | `amount_mismatch` with both amounts named, never auto-posted | `test_exact_match_and_amount_mismatch`, `test_one_cent_mismatch_is_an_exception` |
| Currency mismatch | Named `currency_mismatch`, not misreported as an amount mismatch | `test_currency_mismatch_is_named_not_amount_mismatch` |
| Missing ledger entry | `no_ledger_entry_for_invoice_number` | `test_no_ledger_entry_is_an_exception` |
| Duplicate invoice number in a batch | First matches; second is `duplicate_invoice_number: ledger entry already matched` — one ledger entry is never settled twice | `test_duplicate_invoice_number_matches_ledger_entry_once` |

## Failure modes & runbook

What happens, what is logged, where it goes, how to replay safely:

1. **Webhook signature failure** — 400, nothing stored, nothing
   processed. Stripe retries; a genuinely bad signature is a
   configuration problem (wrong endpoint secret), not a replay issue.
2. **Webhook handler failure** — row stays `FAILED` with the error
   message; see `docs/runbooks/dlq-replay.md` ("Replay a failed
   webhook"). Replay from the stored Stripe event id — never by
   re-charging the customer. A duplicate delivery of the same event id
   is `DUPLICATE_SKIPPED`.
3. **Out-of-order webhook** — stale event recorded and skipped (5s
   grace). The newer state already applied wins; no manual action.
   If the *newer* event never arrives, drift detection reports it.
4. **Drift** — detection is a report, never a silent overwrite.
   Resolve manually or via a Stripe re-sync; see
   `DriftDetectionService`.
5. **Dunning exhausted (UNPAID)** — the subscription is UNPAID after
   +1/+3/+7 days. A later successful payment still recovers it to
   ACTIVE (`recordRecovery` works from UNPAID too). A payment for a
   CANCELED subscription is rejected, not resurrected.
6. **Invoice-parser exception** — the row/document carries named
   exceptions and goes to human review; a near-match is never
   auto-posted. Fix the source data and re-run; do not hand-edit a
   matched ledger entry.
7. **Double-charge reported** — see `docs/runbooks/dlq-replay.md`
   ("If a customer was double-charged"): check `webhook_events` for
   duplicate deliveries, then the ledger by idempotency key. Remedy
   with `postReversal`, never by deleting entries.
8. **Ledger tampering / chain failure** — `verifyChain` false means
   stop and investigate; do not post further entries on a broken chain
   until the gap is explained (a gap means an edit, insertion, or
   deletion happened outside the service).

## Known gaps (honest, not hidden)

- **Transactional outbox is roadmap, not built** (ADR-0005): the
  dual-write window between the local write and the Kafka publish is
  named in the ADR and is not closed in this release. The webhook
  claim-then-dispatch order and the ledger idempotency keys limit the
  blast radius, but they do not remove the window.
- **Unknown Stripe status fails the webhook** (by design — see table
  above). If Stripe adds a status, the first delivery of it goes
  `FAILED` until the mapping is extended; the DLQ runbook covers it.
- **Parser `match_all` with `posting_id=None`:** entries without a
  posting id cannot be consumption-tracked, so a duplicate invoice
  number could match the same entry twice. Callers must supply posting
  ids for batch matching.
- **Dunning dedup is per-invoice, not per-attempt:** two failures for
  the same invoice consume one attempt; failures for *different*
  invoices (e.g. two months' invoices failing together) consume
  separate attempts, which can exhaust dunning faster than a
  per-subscription view would suggest.

## Verification

```bash
mvn test                                   # Java: needs Java 21 + Maven + network for deps
cd invoice-parser && pytest tests/ -v      # Python: 21 passed, Dec 2026
```

Java tests were written in a VM without Java/Maven/Docker and have not
been run yet. Do not claim a green Java build until `mvn test` has
actually passed.
