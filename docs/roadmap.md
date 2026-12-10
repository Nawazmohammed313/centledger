# Roadmap (centledger)

## Next: the queued ledger-agent (not built here)

A fourth project, **ledger-agent**, is queued after ledgerflow,
meterflow, and centledger are live: an AI agent for billing
operations (natural-language ledger queries, anomaly detection, a
reconciliation assistant with human review, RAG, tool-calling, audit
trail). It is **not built in this repo**. The events it will consume
from centledger are:

- `centledger.subscription-events.v1` (subscription lifecycle) and
  `centledger.ledger-postings.v1` (balanced postings) via the
  transactional outbox — the agent reads from Kafka, it never writes
  to the ledger directly.
- `centledger.invoice-events.v1` for invoice state questions.
- The drift report (`POST /api/v1/billing/drift`) for anomaly
  detection input: a subscription whose local state disagrees with
  Stripe is exactly the kind of thing the agent should surface.

Every event carries `eventId` (dedup) and `correlationId`; the agent
must deduplicate on `eventId` like any other consumer, and any action
it proposes that moves money goes through human review.

The same standards apply to it as to the first three projects
(clean code, feature-branch → PR → main, no hiring-manager framing
in docs, real-world authn/authz, security, edge cases, scalable /
reliable / observable / event-driven, no backdating, All Rights
Reserved). Deployment is local-only, like the first three:
docker-compose + Kubernetes manifests in `k8s/`; no cloud
deployment, no container-registry push, no live demo URL.

## After that (this service)

- HPA on outbox lag (Prometheus adapter for custom metrics).
- First Kafka consumer (with a lag metric + alert) for the
  subscription/ledger event fan-out.
- Read replicas for the ledger audit-trail reads.
- A real Alertmanager + notification routing for the alert rules.
