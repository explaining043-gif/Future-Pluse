-- Fix ambiguous column reference "retry_count" inside claim_scanner_batch PL/pgSQL function
-- caused by RETURNS TABLE (..., retry_count INTEGER) colliding with unqualified scanner_batches.retry_count
CREATE OR REPLACE FUNCTION public.claim_scanner_batch(
    p_worker_id TEXT,
    p_lease_seconds INTEGER DEFAULT 90
)
RETURNS TABLE (
    batch_id UUID,
    cycle_id UUID,
    symbols TEXT[],
    retry_count INTEGER
)
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
    v_batch_id UUID;
    v_cycle_id UUID;
    v_symbols TEXT[];
    v_retry_count INTEGER;
BEGIN
    SELECT sb.batch_id, sb.cycle_id, sb.symbols, sb.retry_count
    INTO v_batch_id, v_cycle_id, v_symbols, v_retry_count
    FROM public.scanner_batches sb
    WHERE (sb.status = 'QUEUED' OR (sb.status = 'CLAIMED' AND sb.locked_until < timezone('utc'::text, now())))
      AND sb.retry_count < sb.max_retries
    ORDER BY sb.created_at ASC
    FOR UPDATE SKIP LOCKED
    LIMIT 1;

    IF v_batch_id IS NOT NULL THEN
        UPDATE public.scanner_batches sb
        SET status = 'CLAIMED',
            worker_id = p_worker_id,
            locked_until = timezone('utc'::text, now()) + (p_lease_seconds || ' seconds')::INTERVAL,
            retry_count = v_retry_count + 1,
            updated_at = timezone('utc'::text, now())
        WHERE sb.batch_id = v_batch_id;

        RETURN QUERY SELECT v_batch_id, v_cycle_id, v_symbols, v_retry_count;
    END IF;

    -- Also mark expired un-retryable batches as FAILED
    UPDATE public.scanner_batches sb
    SET status = 'FAILED',
        error_message = 'Max retries exceeded or lease abandoned',
        updated_at = timezone('utc'::text, now())
    WHERE sb.status = 'CLAIMED'
      AND sb.locked_until < timezone('utc'::text, now())
      AND sb.retry_count >= sb.max_retries;
END;
$$;

REVOKE EXECUTE ON FUNCTION public.claim_scanner_batch(TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.claim_scanner_batch(TEXT, INTEGER) TO service_role;
