/**
 * Gemini Function Calling Declarations for FuturePlus Institutional AI Trader.
 * 27 Quantitative Analysis Tools exposed to Gemini.
 */

export interface GeminiFunctionDeclaration {
    name: string;
    description: string;
    parameters: {
        type: string;
        properties: Record<string, {
            type: string;
            description: string;
            enum?: readonly string[];
            items?: { type: string };
        }>;
        required?: string[];
    };
}

export const GEMINI_TOOL_DECLARATIONS: GeminiFunctionDeclaration[] = [
    {
        name: "get_live_market_data",
        description: "Retrieves live Binance USD-M Futures ticker, mark price, funding rate, spread, and 24h volume for the symbol.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol, e.g. BTCUSDT" }
            },
            required: ["symbol"]
        }
    },
    {
        name: "get_multi_timeframe_candles",
        description: "Fetches closed OHLCV candle series across 15m, 1h, 4h, and 1d timeframes with timestamp synchronization.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol, e.g. BTCUSDT" },
                timeframes: {
                    type: "array",
                    items: { type: "string" },
                    description: "Requested timeframes: 15m, 1h, 4h, 1d"
                }
            },
            required: ["symbol"]
        }
    },
    {
        name: "analyze_market_structure",
        description: "Evaluates internal and external market structure, detecting BOS (Break of Structure), CHoCH (Change of Character), higher highs, higher lows, lower highs, and lower lows on closed candles.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe: 15m, 1h, 4h, or 1d", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "identify_swing_highs_lows",
        description: "Identifies major and minor swing pivot points (highs and lows) using multi-bar fractals.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe to inspect", enum: ["15m", "1h", "4h", "1d"] },
                pivotBars: { type: "string", description: "Lookback bars for swing pivot confirmation (default 3)" }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "find_support_resistance",
        description: "Computes major and dynamic support and resistance zones, reaction counts, freshness, and distance from current market price.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_fibonacci_levels",
        description: "Calculates Fibonacci retracements (0.382, 0.5, 0.618, 0.65 Golden Pocket, 0.786) and extensions (1.272, 1.618, 2.618) anchored from confirmed swing extremes.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_elliott_wave",
        description: "Performs full Elliott Wave mathematical pattern recognition for impulse waves (1-2-3-4-5) and corrective waves (A-B-C, flat, triangle), checking strict rule compliance and degree consistency.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_elliott_wave_alternative_count",
        description: "Evaluates competing alternative Elliott Wave counts and assigns relative structural probabilities and invalidation thresholds.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "detect_liquidity_pools",
        description: "Detects Buy-Side Liquidity (BSL) and Sell-Side Liquidity (SSL) resting above/below equal highs (EQH), equal lows (EQL), previous day high/low (PDH/PDL), and session extremes.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "detect_liquidity_sweeps",
        description: "Detects stop-runs and sweeps where price wicks beyond a liquidity pool and confirms a close back inside (reclaim).",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_smart_money",
        description: "Evaluates Smart Money Concepts (SMC) including premium vs discount zones, displacement, dealing ranges, and institutional order confluence.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "identify_order_blocks",
        description: "Detects unmitigated bullish and bearish institutional order blocks (OB) with impulse displacement validation.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "identify_fair_value_gaps",
        description: "Detects active 3-bar Fair Value Gaps (FVG) / Imbalances (BISI and SIBI), tracking mitigation status and 50% midpoint CE.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_candlestick_patterns",
        description: "Scans for institutional candlestick price action: Pin bars, hammer, shooting star, bullish/bearish engulfing, tweezers, and multi-bar morning/evening stars.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_chart_patterns",
        description: "Detects classic chart structures: Head & Shoulders, Inverted H&S, Double Top/Bottom, Ascending/Descending Triangles, and Wedges.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_price_action",
        description: "Analyzes composite price action dynamics: bar-by-bar progression, momentum candles, breakout retests, and structural trend transitions.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_market_regime",
        description: "Classifies market regime into Trending (Bullish/Bearish), Ranging, High Volatility Compression, Expansion, or Choppy using ADX, ATR, and Bollinger Bands.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_momentum_volume",
        description: "Computes RSI(14), MACD(12,26,9), volume anomalies, volume-moving-average ratio, and regular/hidden momentum divergences.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_open_interest",
        description: "Analyzes Binance Futures Open Interest, OI percentage delta, Long/Short positioning ratio, and Price-OI regime classification.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" }
            },
            required: ["symbol"]
        }
    },
    {
        name: "analyze_order_flow",
        description: "Evaluates resting order book depth (bid/ask imbalance, depth USD) and aggressive trade execution delta ratio when available.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" }
            },
            required: ["symbol"]
        }
    },
    {
        name: "analyze_vwap",
        description: "Calculates session Volume Weighted Average Price (VWAP), 1-sigma and 2-sigma deviation bands, distance %, and mean-reversion pull.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "detect_failed_breakouts",
        description: "Detects Bull Traps (failed resistance breakouts) and Bear Traps (failed support breakdowns) with wick pierce and return confirmation.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_trend_reversal",
        description: "Evaluates 7-state trend lifecycle, exhaustion signs, overextension ATR distance, and reversal warning vs confirmation status.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                timeframe: { type: "string", description: "Timeframe", enum: ["15m", "1h", "4h", "1d"] }
            },
            required: ["symbol", "timeframe"]
        }
    },
    {
        name: "analyze_smart_entry_timing",
        description: "Audits entry timing quality: Early, Optimal, Late, or Overextended, evaluating pullbacks to key zones and proximity to opposing liquidity.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                direction: { type: "string", description: "Proposed trade direction", enum: ["LONG", "SHORT"] }
            },
            required: ["symbol", "direction"]
        }
    },
    {
        name: "calculate_structural_risk",
        description: "Calculates structural stop-loss level, distance from entry in price and ATR, target space to major obstacles, and net reward-to-risk ratio.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                direction: { type: "string", description: "Proposed direction", enum: ["LONG", "SHORT"] },
                entryPrice: { type: "string", description: "Planned entry price" },
                proposedSl: { type: "string", description: "Proposed structural stop loss" },
                proposedTp1: { type: "string", description: "Proposed take profit 1" }
            },
            required: ["symbol", "direction", "entryPrice", "proposedSl", "proposedTp1"]
        }
    },
    {
        name: "analyze_market_scenarios",
        description: "Generates multi-timeframe scenario comparison: comparing bullish continuation/reversal vs bearish breakdown/reversal with confluence scoring.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" }
            },
            required: ["symbol"]
        }
    },
    {
        name: "validate_forecast_invalidation",
        description: "Checks whether an active forecast scenario or entry setup has been structurally invalidated by price action or closed candles.",
        parameters: {
            type: "object",
            properties: {
                symbol: { type: "string", description: "Trading symbol" },
                direction: { type: "string", description: "Forecast direction", enum: ["LONG", "SHORT"] },
                invalidationLevel: { type: "string", description: "Invalidation price level" }
            },
            required: ["symbol", "direction", "invalidationLevel"]
        }
    }
];
