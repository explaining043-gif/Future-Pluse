-- FuturePlus: Enable Write Access and Seed Top Binance Perpetual Symbols
-- Run this in your new Supabase Project SQL Editor (uxmnryqyfawlqskwsqxo)

-- 1. Enable Insert/Update permissions for scanner symbols, trading signals, and cycles
DROP POLICY IF EXISTS "public_write_symbols" ON public.scanner_symbols;
CREATE POLICY "public_write_symbols" ON public.scanner_symbols 
FOR ALL TO anon, authenticated USING (true) WITH CHECK (true);

DROP POLICY IF EXISTS "public_write_signals" ON public.trading_signals;
CREATE POLICY "public_write_signals" ON public.trading_signals 
FOR ALL TO anon, authenticated USING (true) WITH CHECK (true);

DROP POLICY IF EXISTS "public_write_cycles" ON public.scanner_cycles;
CREATE POLICY "public_write_cycles" ON public.scanner_cycles 
FOR ALL TO anon, authenticated USING (true) WITH CHECK (true);

DROP POLICY IF EXISTS "public_write_batches" ON public.scanner_batches;
CREATE POLICY "public_write_batches" ON public.scanner_batches 
FOR ALL TO anon, authenticated USING (true) WITH CHECK (true);

DROP POLICY IF EXISTS "public_write_logs" ON public.scanner_execution_logs;
CREATE POLICY "public_write_logs" ON public.scanner_execution_logs 
FOR ALL TO anon, authenticated USING (true) WITH CHECK (true);

-- 2. Seed top Binance USDⓈ-M perpetual pairs so the app immediately shows active market data
INSERT INTO public.scanner_symbols (symbol, base_asset, quote_asset, quote_volume_24h, mark_price, overall_status, unified_decision, unified_score)
VALUES
    ('BTCUSDT', 'BTC', 'USDT', 25000000000, 46200.0, 'IDLE', 'WAIT', 65.0),
    ('ETHUSDT', 'ETH', 'USDT', 12000000000, 1485.0, 'IDLE', 'WAIT', 60.0),
    ('SOLUSDT', 'SOL', 'USDT', 4500000000, 58.0, 'IDLE', 'WAIT', 55.0),
    ('BNBUSDT', 'BNB', 'USDT', 1800000000, 445.0, 'IDLE', 'WAIT', 58.0),
    ('XRPUSDT', 'XRP', 'USDT', 1500000000, 0.775, 'IDLE', 'WAIT', 64.0),
    ('DOGEUSDT', 'DOGE', 'USDT', 1200000000, 0.145, 'IDLE', 'WAIT', 50.0),
    ('ADAUSDT', 'ADA', 'USDT', 850000000, 0.420, 'IDLE', 'WAIT', 52.0),
    ('AVAXUSDT', 'AVAX', 'USDT', 750000000, 24.5, 'IDLE', 'WAIT', 53.0),
    ('LINKUSDT', 'LINK', 'USDT', 650000000, 13.8, 'IDLE', 'WAIT', 57.0),
    ('SUIUSDT', 'SUI', 'USDT', 950000000, 1.85, 'IDLE', 'WAIT', 62.0),
    ('NEARUSDT', 'NEAR', 'USDT', 550000000, 3.75, 'IDLE', 'WAIT', 51.0),
    ('APTUSDT', 'APT', 'USDT', 480000000, 6.20, 'IDLE', 'WAIT', 49.0)
ON CONFLICT (symbol) DO UPDATE SET
    mark_price = EXCLUDED.mark_price,
    quote_volume_24h = EXCLUDED.quote_volume_24h,
    updated_at = now();

-- 3. Seed an initial scanner cycle to verify live scanner state
INSERT INTO public.scanner_cycles (cycle_id, status, total_symbols, universe_count, completed_symbols, engine_version, trigger_source)
VALUES ('00000000-0000-0000-0000-000000000001', 'COMPLETED', 12, 12, 12, 'v2.5', 'initial_setup')
ON CONFLICT (cycle_id) DO NOTHING;
