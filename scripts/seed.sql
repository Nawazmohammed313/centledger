-- centledger seed — SYNTHETIC demo data only. No real customers.
-- Run: psql "$DATABASE_URL" -f scripts/seed.sql
-- RLS note: seed as a superuser / table owner so RLS policies do not
-- block the insert; the app role is still RLS-bound at runtime.

BEGIN;

INSERT INTO tenants (id, slug, name, stripe_customer_id) VALUES
  ('11111111-1111-1111-1111-111111111111', 'acme-demo', 'Acme Demo Co', 'cus_test_acme'),
  ('22222222-2222-2222-2222-222222222222', 'globex-demo', 'Globex Demo Ltd', 'cus_test_globex')
ON CONFLICT (slug) DO NOTHING;

-- Chart of accounts per tenant.
INSERT INTO ledger_accounts (tenant_id, code, name, type) VALUES
  ('11111111-1111-1111-1111-111111111111', 'CASH', 'Cash', 'ASSET'),
  ('11111111-1111-1111-1111-111111111111', 'ACCOUNTS_RECEIVABLE', 'Accounts Receivable', 'ASSET'),
  ('11111111-1111-1111-1111-111111111111', 'REVENUE', 'Subscription Revenue', 'REVENUE'),
  ('11111111-1111-1111-1111-111111111111', 'REFUNDS', 'Refunds', 'EXPENSE'),
  ('22222222-2222-2222-2222-222222222222', 'CASH', 'Cash', 'ASSET'),
  ('22222222-2222-2222-2222-222222222222', 'REVENUE', 'Subscription Revenue', 'REVENUE')
ON CONFLICT (tenant_id, code) DO NOTHING;

-- One synthetic subscription per tenant (plans are seeded by V1).
INSERT INTO subscriptions (tenant_id, plan_id, status, stripe_subscription_id,
  current_period_start, current_period_end, trial_ends_at)
SELECT '11111111-1111-1111-1111-111111111111', id, 'ACTIVE', 'sub_test_acme_001',
  now(), now() + interval '30 days', NULL
FROM plans WHERE code = 'growth'
ON CONFLICT DO NOTHING;

INSERT INTO subscriptions (tenant_id, plan_id, status, stripe_subscription_id,
  current_period_start, current_period_end, trial_ends_at)
SELECT '22222222-2222-2222-2222-222222222222', id, 'TRIALING', 'sub_test_globex_001',
  now(), now() + interval '30 days', now() + interval '14 days'
FROM plans WHERE code = 'starter'
ON CONFLICT DO NOTHING;

COMMIT;
