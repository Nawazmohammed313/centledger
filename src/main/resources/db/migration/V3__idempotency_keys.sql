-- centledger V3 — DB-backed idempotency records (ADR-0013).
--
-- The webhook claim in webhook_events (V1) records THAT an event was
-- seen; this table records WHAT WAS ANSWERED, so a duplicate delivery
-- replays the saved response instead of re-executing the handler.
-- One row per (scope, key); the unique constraint is the guard, and
-- rows are retained (expires_at NULL for the webhook scope) as the
-- audit trail of what Stripe was told.
--
-- RLS is deliberately NOT enabled here: the webhook handler looks a
-- key up before any tenant is established (the tenant is only known
-- after the payload is inspected), exactly like webhook_events. The
-- table holds ids and small JSON response bodies — no card data.

CREATE TABLE IF NOT EXISTS idempotency_keys (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  scope TEXT NOT NULL,
  idempotency_key TEXT NOT NULL,
  tenant_id UUID REFERENCES tenants(id),
  request_hash TEXT,
  response_status INT NOT NULL,
  response_body TEXT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  expires_at TIMESTAMPTZ,
  UNIQUE (scope, idempotency_key)
);
CREATE INDEX IF NOT EXISTS idx_idempotency_keys_scope_key
  ON idempotency_keys (scope, idempotency_key);
-- Expiry cleanup, for scopes that set expires_at (webhook rows do not).
CREATE INDEX IF NOT EXISTS idx_idempotency_keys_expires_at
  ON idempotency_keys (expires_at) WHERE expires_at IS NOT NULL;
