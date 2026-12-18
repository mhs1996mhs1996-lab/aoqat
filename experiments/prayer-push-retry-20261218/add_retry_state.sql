-- Only server-side web push bookkeeping. Existing columns, records and ACLs remain unchanged.
ALTER TABLE public.push_subscriptions
  ADD COLUMN web_dispatch_attempt_date date,
  ADD COLUMN web_dispatch_attempt_count smallint NOT NULL DEFAULT 0,
  ADD COLUMN web_dispatch_attempt_at timestamptz,
  ADD CONSTRAINT push_subscription_web_dispatch_attempt_check CHECK (
    (web_dispatch_attempt_date IS NULL AND web_dispatch_attempt_at IS NULL AND web_dispatch_attempt_count = 0)
    OR (web_dispatch_attempt_date IS NOT NULL AND web_dispatch_attempt_at IS NOT NULL AND web_dispatch_attempt_count BETWEEN 1 AND 4)
  );
