-- centledger V2 — transactional outbox + hot-path indexes (ADR-0005, ADR-0007).
-- The outbox closes the dual-write window ADR-0005 documented: event rows
-- are written in the same transaction as the business change and relayed
-- to Kafka by OutboxRelay. RLS is deliberately NOT enabled on
-- outbox_events: the relay reads across tenants by design, and the table
-- holds ids and amounts only — no card data, same as the Kafka payloads.
-- Index map (query each serves): docs/scalability.md.

CREATE TABLE IF NOT EXISTS outbox_events (
  id UUID PRIMARY KEY,
  tenant_id UUID NOT NULL,
  topic TEXT NOT NULL,
  event_id TEXT NOT NULL UNIQUE,
  partition_key TEXT NOT NULL,
  aggregate_id TEXT NOT NULL,
  event_type TEXT NOT NULL,
  payload TEXT NOT NULL,
  correlation_id TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  published_at TIMESTAMPTZ,
  attempts INT NOT NULL DEFAULT 0,
  last_error TEXT
);
-- The relay's claim query: unpublished rows, oldest first.
CREATE INDEX IF NOT EXISTS idx_outbox_unpublished
  ON outbox_events (created_at) WHERE published_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_outbox_tenant_created
  ON outbox_events (tenant_id, created_at);

-- Failed-webhook triage (DLQ runbook: newest failures first).
CREATE INDEX IF NOT EXISTS idx_webhook_events_status_received
  ON webhook_events (status, received_at);

-- Tenant subscription lists by status (dashboard + list endpoints).
CREATE INDEX IF NOT EXISTS idx_subscriptions_tenant_status
  ON subscriptions (tenant_id, status);
CREATE INDEX IF NOT EXISTS idx_subscriptions_tenant_created
  ON subscriptions (tenant_id, created_at, id);

-- Ledger audit trail: keyset pagination is (posted_at, id) per tenant.
CREATE INDEX IF NOT EXISTS idx_ledger_entries_tenant_posted_id
  ON ledger_entries (tenant_id, posted_at, id);

-- Invoice lists by status, newest first.
CREATE INDEX IF NOT EXISTS idx_invoices_tenant_status_created
  ON invoices (tenant_id, status, created_at);

-- Usage totals per subscription + metric.
CREATE INDEX IF NOT EXISTS idx_usage_tenant_sub_metric
  ON usage_records (tenant_id, subscription_id, metric);

-- Dunning: next retry due, per subscription.
CREATE INDEX IF NOT EXISTS idx_dunning_sub_next_retry
  ON dunning_attempts (subscription_id, next_retry_at);
