-- centledger V1 — schema + row-level security.
-- All money is integer cents (BIGINT). No floating-point money columns.
-- Every tenant-scoped table carries tenant_id; RLS policies require the
-- session variable app.current_tenant to match, and the app role cannot
-- bypass RLS (see docs/adr/0001-multi-tenancy-rls.md).

CREATE EXTENSION IF NOT EXISTS pgcrypto;

CREATE TABLE tenants (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  slug TEXT NOT NULL UNIQUE,
  name TEXT NOT NULL,
  stripe_customer_id TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE plans (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  code TEXT NOT NULL UNIQUE,
  name TEXT NOT NULL,
  price_cents BIGINT NOT NULL CHECK (price_cents >= 0),
  currency TEXT NOT NULL DEFAULT 'USD',
  billing_interval TEXT NOT NULL DEFAULT 'MONTH',
  trial_days INT NOT NULL DEFAULT 0,
  stripe_price_id TEXT
);

CREATE TABLE subscriptions (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL REFERENCES tenants(id),
  plan_id UUID NOT NULL REFERENCES plans(id),
  status TEXT NOT NULL DEFAULT 'TRIALING',
  stripe_subscription_id TEXT UNIQUE,
  current_period_start TIMESTAMPTZ,
  current_period_end TIMESTAMPTZ,
  trial_ends_at TIMESTAMPTZ,
  cancel_at_period_end BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_subscriptions_tenant ON subscriptions(tenant_id);

CREATE TABLE ledger_accounts (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL REFERENCES tenants(id),
  code TEXT NOT NULL,
  name TEXT NOT NULL,
  type TEXT NOT NULL,
  currency TEXT NOT NULL DEFAULT 'USD',
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, code)
);

CREATE TABLE ledger_entries (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL REFERENCES tenants(id),
  posting_id UUID NOT NULL,
  account_id UUID NOT NULL REFERENCES ledger_accounts(id),
  debit_cents BIGINT NOT NULL CHECK (debit_cents >= 0),
  credit_cents BIGINT NOT NULL CHECK (credit_cents >= 0),
  currency TEXT NOT NULL DEFAULT 'USD',
  memo TEXT NOT NULL DEFAULT '',
  previous_hash TEXT NOT NULL,
  entry_hash TEXT NOT NULL UNIQUE,
  idempotency_key TEXT,
  posted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CHECK (debit_cents = 0 OR credit_cents = 0)
);
CREATE INDEX idx_ledger_entries_tenant_posted ON ledger_entries(tenant_id, posted_at);
CREATE INDEX idx_ledger_entries_posting ON ledger_entries(posting_id);
CREATE UNIQUE INDEX idx_ledger_entries_tenant_idem
  ON ledger_entries(tenant_id, idempotency_key) WHERE idempotency_key IS NOT NULL;

CREATE TABLE invoices (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL REFERENCES tenants(id),
  subscription_id UUID REFERENCES subscriptions(id),
  number TEXT NOT NULL,
  amount_cents BIGINT NOT NULL CHECK (amount_cents >= 0),
  amount_paid_cents BIGINT NOT NULL DEFAULT 0 CHECK (amount_paid_cents >= 0),
  currency TEXT NOT NULL DEFAULT 'USD',
  status TEXT NOT NULL DEFAULT 'DRAFT',
  stripe_invoice_id TEXT UNIQUE,
  due_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_invoices_tenant ON invoices(tenant_id);

CREATE TABLE webhook_events (
  id TEXT PRIMARY KEY,
  tenant_id UUID REFERENCES tenants(id),
  event_type TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'RECEIVED',
  stripe_created BIGINT,
  error_message TEXT,
  received_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  processed_at TIMESTAMPTZ
);

CREATE TABLE usage_records (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL REFERENCES tenants(id),
  subscription_id UUID NOT NULL REFERENCES subscriptions(id),
  metric TEXT NOT NULL,
  quantity BIGINT NOT NULL CHECK (quantity >= 0),
  idempotency_key TEXT NOT NULL,
  recorded_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (tenant_id, idempotency_key)
);
CREATE INDEX idx_usage_tenant_sub ON usage_records(tenant_id, subscription_id);

CREATE TABLE dunning_attempts (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  tenant_id UUID NOT NULL REFERENCES tenants(id),
  subscription_id UUID NOT NULL REFERENCES subscriptions(id),
  invoice_id UUID REFERENCES invoices(id),
  attempt_number INT NOT NULL,
  outcome TEXT NOT NULL,
  next_retry_at TIMESTAMPTZ,
  failure_reason TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_dunning_sub ON dunning_attempts(subscription_id);

-- Row-level security: the app sets app.current_tenant per transaction
-- (SET LOCAL) from the JWT tenant claim. Rows for other tenants are
-- invisible, even if application code forgets a tenant filter.
ALTER TABLE subscriptions ENABLE ROW LEVEL SECURITY;
ALTER TABLE ledger_accounts ENABLE ROW LEVEL SECURITY;
ALTER TABLE ledger_entries ENABLE ROW LEVEL SECURITY;
ALTER TABLE invoices ENABLE ROW LEVEL SECURITY;
ALTER TABLE usage_records ENABLE ROW LEVEL SECURITY;
ALTER TABLE dunning_attempts ENABLE ROW LEVEL SECURITY;

CREATE POLICY tenant_isolation ON subscriptions
  USING (tenant_id::text = current_setting('app.current_tenant', true));
CREATE POLICY tenant_isolation ON ledger_accounts
  USING (tenant_id::text = current_setting('app.current_tenant', true));
CREATE POLICY tenant_isolation ON ledger_entries
  USING (tenant_id::text = current_setting('app.current_tenant', true));
CREATE POLICY tenant_isolation ON invoices
  USING (tenant_id::text = current_setting('app.current_tenant', true));
CREATE POLICY tenant_isolation ON usage_records
  USING (tenant_id::text = current_setting('app.current_tenant', true));
CREATE POLICY tenant_isolation ON dunning_attempts
  USING (tenant_id::text = current_setting('app.current_tenant', true));

-- Seed catalogue plans (synthetic; prices in cents).
INSERT INTO plans (code, name, price_cents, billing_interval, trial_days) VALUES
  ('starter', 'Starter', 2900, 'MONTH', 14),
  ('growth',  'Growth',  9900, 'MONTH', 14),
  ('scale',   'Scale',  29900, 'MONTH', 0);
