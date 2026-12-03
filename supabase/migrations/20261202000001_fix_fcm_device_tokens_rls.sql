-- Fix FCM Device Tokens RLS and permissions for FuturesPulse Android app clients and Edge Functions
CREATE TABLE IF NOT EXISTS public.fcm_device_tokens (
    device_id TEXT PRIMARY KEY,
    user_id UUID,
    fcm_token TEXT NOT NULL,
    platform TEXT NOT NULL DEFAULT 'android',
    app_id TEXT,
    app_version TEXT,
    notifications_enabled BOOLEAN NOT NULL DEFAULT true,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now()),
    created_at TIMESTAMPTZ NOT NULL DEFAULT timezone('utc'::text, now())
);

ALTER TABLE public.fcm_device_tokens ENABLE ROW LEVEL SECURITY;

DO $$ BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_policies WHERE policyname = 'Allow public device token upsert and select') THEN
        CREATE POLICY "Allow public device token upsert and select"
            ON public.fcm_device_tokens
            FOR ALL
            USING (true)
            WITH CHECK (true);
    END IF;
END $$;
