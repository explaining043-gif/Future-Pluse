-- Ensure anon and authenticated cannot invoke internal worker RPCs directly
REVOKE EXECUTE ON FUNCTION public.claim_scanner_batch(TEXT, INTEGER) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.claim_scanner_batch(TEXT, INTEGER) TO service_role;

REVOKE EXECUTE ON FUNCTION public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.complete_scanner_batch(UUID, INTEGER, INTEGER, TEXT) TO service_role;
