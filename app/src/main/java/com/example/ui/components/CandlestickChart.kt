package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.model.BotConfig
import com.example.model.ChartAnalysis
import com.example.model.HighAccuracyDecision
import com.example.model.OscillatorType
import com.example.model.SignalDirection
import com.example.model.WaveCountCandidate
import com.example.model.WaveDirection
import com.example.model.WavePivot
import com.example.model.WaveValidityState
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.JetBrainsMonoFamily
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.OrangeEma
import com.example.ui.theme.PillShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.VioletSignal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val DASH_SR = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
private val DASH_PLAN = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
private val DASH_CROSSHAIR = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
private val DASH_RSI = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))

private val axisTimeFormatter = ThreadLocal.withInitial {
    SimpleDateFormat("HH:mm", Locale.US)
}

private val GRID_LABEL_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 8.5.sp,
    color = TextMuted
)

private val LAST_PRICE_TAG_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 8.3.sp,
    fontWeight = FontWeight.Bold,
    color = Color(0xFF04241A)
)

private val RSI_LABEL_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 8.5.sp,
    color = TextMuted
)

private val WAVE_BADGE_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 8.5.sp,
    fontWeight = FontWeight.ExtraBold,
    color = TextPrimary
)

private val WAVE_FIB_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 7.8.sp,
    fontWeight = FontWeight.Bold,
    color = InfoCyan
)

@Immutable
private data class WavePivotRenderNode(
    val globalIndex: Int,
    val price: Double,
    val isHigh: Boolean,
    val isConfirmed: Boolean,
    val labelLayout: TextLayoutResult
)

@Immutable
private data class WaveRenderBundle(
    val candidate: WaveCountCandidate,
    val baseColor: Color,
    val pivotGlobalIndexByKey: Map<String, Int>,
    val pivotNodes: List<WavePivotRenderNode>,
    val fibTargets: List<Pair<Double, TextLayoutResult>>,
    val invLabelLayout: TextLayoutResult?
)

@Immutable
private data class ChartScaleCache(
    val minPrice: Double,
    val maxPrice: Double,
    val adjustedSpan: Double,
    val maxVolume: Double,
    val activePlanBounds: Triple<Double, Double, Double?>?,
    val macdMaxAbs: Double
)

@Composable
fun InteractiveFuturesChart(
    analysis: ChartAnalysis,
    config: BotConfig,
    visibleCount: Int,
    selectedLocalIndex: Int?,
    onSelectLocalIndex: (Int?) -> Unit,
    onCycleZoom: () -> Unit,
    selectedWaveCountId: String? = null,
    onSelectWaveCount: ((String) -> Unit)? = null,
    onToggleElliottWave: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val total = analysis.candles.size
    val sliceCount = min(visibleCount, total)
    val startIndex = (total - sliceCount).coerceAtLeast(0)
    val endIndex = startIndex + sliceCount
    val visibleCandles = remember(analysis.candles, startIndex, endIndex) {
        analysis.candles.subList(startIndex, endIndex)
    }

    val ewAnalysis = analysis.highAccuracy?.elliottWave ?: analysis.elliottWave
    val ewCounts = ewAnalysis?.overlay?.counts.orEmpty()
    val activeWaveCount = remember(ewCounts, selectedWaveCountId, ewAnalysis?.primaryCount) {
        ewCounts.firstOrNull { it.id == selectedWaveCountId } ?: ewAnalysis?.primaryCount
    }

    val candleIndexByOpenTime = remember(analysis.candles) {
        HashMap<Long, Int>(analysis.candles.size).apply {
            analysis.candles.forEachIndexed { idx, c -> put(c.openTime, idx) }
        }
    }

    val activeIdx = selectedLocalIndex?.coerceIn(0, visibleCandles.lastIndex.coerceAtLeast(0))
        ?: visibleCandles.lastIndex.coerceAtLeast(0)
    val activeCandle = visibleCandles.getOrNull(activeIdx)
    val activeGlobalIdx = startIndex + activeIdx
    val activeEma9 = analysis.indicators.ema9.getOrNull(activeGlobalIdx)
    val activeEma21 = analysis.indicators.ema21.getOrNull(activeGlobalIdx)
    val pairParts = remember(analysis.symbol) { splitPerpSymbol(analysis.symbol) }

    val scaleCache = remember(analysis, config.showBollinger, config.showTradePlan, config.showElliottWave, activeWaveCount, startIndex, sliceCount) {
        var minP = if (visibleCandles.isEmpty()) 0.0 else visibleCandles.minOf { it.low }
        var maxP = if (visibleCandles.isEmpty()) 1.0 else visibleCandles.maxOf { it.high }

        if (config.showBollinger) {
            for (g in startIndex until endIndex) {
                analysis.indicators.bbUpper.getOrNull(g)?.let { maxP = max(maxP, it) }
                analysis.indicators.bbLower.getOrNull(g)?.let { minP = min(minP, it) }
            }
        }
        if (config.showElliottWave && activeWaveCount != null) {
            activeWaveCount.pivots.forEach { p ->
                val gIdx = candleIndexByOpenTime[p.timestampMillis] ?: p.index
                if (gIdx in startIndex until endIndex) {
                    maxP = max(maxP, p.price)
                    minP = min(minP, p.price)
                }
            }
        }

        val haEval = analysis.highAccuracy
        val stdPlan = analysis.tradePlan
        val planBounds: Triple<Double, Double, Double?>? = if (haEval != null) {
            val np = haEval.netTradePlan
            if (haEval.decision != HighAccuracyDecision.NO_TRADE && np != null) {
                Triple(np.stopLoss, np.takeProfit1, if (np.supportedTakeProfitCount >= 2) np.takeProfit2 else null)
            } else null
        } else if (analysis.direction != SignalDirection.NEUTRAL && stdPlan != null) {
            Triple(stdPlan.stopLoss, stdPlan.takeProfit1, stdPlan.takeProfit2)
        } else null

        if (config.showTradePlan && planBounds != null) {
            maxP = max(maxP, max(planBounds.first, max(planBounds.second, planBounds.third ?: planBounds.second)))
            minP = min(minP, min(planBounds.first, min(planBounds.second, planBounds.third ?: planBounds.second)))
        }

        val span = (maxP - minP).coerceAtLeast(maxP * 0.002)
        minP -= span * 0.06
        maxP += span * 0.06
        val adjusted = (maxP - minP).coerceAtLeast(1e-9)
        val maxVol = if (visibleCandles.isEmpty()) 1.0 else visibleCandles.maxOf { it.volume }.coerceAtLeast(1.0)

        var macdMax = 0.0
        for (i in startIndex until endIndex) {
            analysis.indicators.macdLine.getOrNull(i)?.let { macdMax = max(macdMax, abs(it)) }
            analysis.indicators.macdSignal.getOrNull(i)?.let { macdMax = max(macdMax, abs(it)) }
            analysis.indicators.macdHist.getOrNull(i)?.let { macdMax = max(macdMax, abs(it)) }
        }
        if (macdMax <= 0.0) macdMax = 1.0

        ChartScaleCache(
            minPrice = minP,
            maxPrice = maxP,
            adjustedSpan = adjusted,
            maxVolume = maxVol,
            activePlanBounds = planBounds,
            macdMaxAbs = macdMax
        )
    }

    val textMeasurer = rememberTextMeasurer()

    val gridLayouts = remember(scaleCache.minPrice, scaleCache.maxPrice) {
        (0..3).map { step ->
            val priceAtLine = scaleCache.maxPrice - (scaleCache.adjustedSpan * (step / 3f))
            textMeasurer.measure(formatPrice(priceAtLine), style = GRID_LABEL_STYLE)
        }
    }

    val lastPriceTagLayout = remember(analysis.ticker.lastPrice) {
        val label = formatPrice(analysis.ticker.lastPrice)
        textMeasurer.measure(label, style = LAST_PRICE_TAG_STYLE)
    }

    val planTagLayouts = remember(scaleCache.activePlanBounds) {
        val bounds = scaleCache.activePlanBounds
        if (bounds == null) emptyList()
        else listOfNotNull(
            textMeasurer.measure(
                "SL ${formatPrice(bounds.first)}",
                style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, color = BearCrimson)
            ),
            textMeasurer.measure(
                "TP1 ${formatPrice(bounds.second)}",
                style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, color = BullEmerald)
            ),
            bounds.third?.let { tp2 ->
                textMeasurer.measure(
                    "TP2 ${formatPrice(tp2)}",
                    style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 8.5.sp, fontWeight = FontWeight.Bold, color = BullEmerald)
                )
            }
        )
    }

    val timeAxisLabels = remember(visibleCandles) {
        if (visibleCandles.isEmpty()) emptyList()
        else {
            val fmt = axisTimeFormatter.get()
            listOf(0, visibleCandles.size / 4, visibleCandles.size / 2, (visibleCandles.size * 3) / 4, visibleCandles.lastIndex)
                .distinct()
                .map { idx -> fmt?.format(Date(visibleCandles[idx].openTime)) ?: "" }
        }
    }

    val waveRenderBundle = remember(config.showElliottWave, activeWaveCount, candleIndexByOpenTime, total) {
        if (!config.showElliottWave || activeWaveCount == null) null
        else {
            val baseColor = when {
                activeWaveCount.validityState == WaveValidityState.INVALID -> BearCrimson
                activeWaveCount.patternType.isCorrective -> VioletSignal
                activeWaveCount.direction == WaveDirection.BULLISH -> InfoCyan
                activeWaveCount.direction == WaveDirection.BEARISH -> OrangeEma
                else -> BinanceGold
            }
            val idxMap = LinkedHashMap<String, Int>()
            val nodes = mutableListOf<WavePivotRenderNode>()
            fun pivotKey(p: WavePivot) = "${p.timestampMillis}:${p.index}"
            fun resolveGlobalIdx(p: WavePivot): Int =
                candleIndexByOpenTime[p.timestampMillis] ?: p.index.coerceIn(0, (total - 1).coerceAtLeast(0))

            val firstLeg = activeWaveCount.legs.firstOrNull()
            if (firstLeg != null) {
                val p0 = firstLeg.startPivot
                val g0 = resolveGlobalIdx(p0)
                idxMap[pivotKey(p0)] = g0
                nodes += WavePivotRenderNode(
                    globalIndex = g0,
                    price = p0.price,
                    isHigh = p0.isHigh,
                    isConfirmed = p0.isConfirmed,
                    labelLayout = textMeasurer.measure("0", style = WAVE_BADGE_STYLE)
                )
            }
            activeWaveCount.legs.forEach { leg ->
                val ps = leg.startPivot
                val pe = leg.endPivot
                idxMap.putIfAbsent(pivotKey(ps), resolveGlobalIdx(ps))
                val gEnd = resolveGlobalIdx(pe)
                idxMap[pivotKey(pe)] = gEnd
                val concise = conciseWaveLabel(leg.label)
                nodes += WavePivotRenderNode(
                    globalIndex = gEnd,
                    price = pe.price,
                    isHigh = pe.isHigh,
                    isConfirmed = !leg.isProvisional && pe.isConfirmed,
                    labelLayout = textMeasurer.measure(concise, style = WAVE_BADGE_STYLE)
                )
            }
            val fibs = activeWaveCount.fibExtensions.take(2).map { fib ->
                fib.price to textMeasurer.measure(fib.label, style = WAVE_FIB_STYLE)
            }
            val invLabel = if (activeWaveCount.invalidationLevel > 0.0) {
                textMeasurer.measure(
                    "Wave INV",
                    style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 7.8.sp, fontWeight = FontWeight.Bold, color = BearCrimson)
                )
            } else null

            WaveRenderBundle(
                candidate = activeWaveCount,
                baseColor = baseColor,
                pivotGlobalIndexByKey = idxMap,
                pivotNodes = nodes,
                fibTargets = fibs,
                invLabelLayout = invLabel
            )
        }
    }

    val sharedPath = remember { Path() }
    val fillPath = remember { Path() }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            // HTML v2 Chart Header: "BTC/USDT · 15m" on left + inline EMA/BB legend + zoom pill
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    CoinLogo(
                        symbol = analysis.symbol,
                        size = 24.dp
                    )
                    Text(
                        text = "${pairParts.first}/${pairParts.second} · ${analysis.timeframe.label}",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = TextPrimary,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (config.showEma) {
                        Text("— EMA9", style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold), color = BinanceGold)
                        Text("— 21", style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold), color = InfoCyan)
                        Text("— 50", style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold), color = VioletSignal)
                    }
                    if (config.showBollinger) {
                        Text("▨ BB", style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold), color = TextSecondary)
                    }
                    if (onToggleElliottWave != null) {
                        Surface(
                            color = if (config.showElliottWave) InfoCyan.copy(alpha = 0.16f) else TerminalSurfaceHigh,
                            shape = PillShape,
                            border = BorderStroke(1.dp, if (config.showElliottWave) InfoCyan else TerminalBorder),
                            modifier = Modifier
                                .clip(PillShape)
                                .clickable { onToggleElliottWave() }
                                .testTag("chart_wave_toggle")
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Timeline,
                                    contentDescription = "Toggle Elliott Wave overlay",
                                    tint = if (config.showElliottWave) InfoCyan else TextMuted,
                                    modifier = Modifier.size(12.dp)
                                )
                                Spacer(modifier = Modifier.width(3.dp))
                                Text(
                                    text = "Wave",
                                    style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                    color = if (config.showElliottWave) InfoCyan else TextSecondary
                                )
                            }
                        }
                    }
                    Surface(
                        color = TerminalSurfaceHigh,
                        shape = PillShape,
                        border = BorderStroke(1.dp, TerminalBorder),
                        modifier = Modifier
                            .clip(PillShape)
                            .clickable { onCycleZoom() }
                            .testTag("chart_zoom_button")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.ZoomIn,
                                contentDescription = "Cycle candle zoom",
                                tint = TextSecondary,
                                modifier = Modifier.size(12.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = "${sliceCount}c",
                                style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                        }
                    }
                }
            }

            if (config.showElliottWave && activeWaveCount != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (ewCounts.size > 1 && onSelectWaveCount != null) {
                        ewCounts.forEachIndexed { idx, cand ->
                            val isSelected = cand.id == activeWaveCount.id
                            val tag = when (cand.rank) {
                                1 -> "P"
                                2 -> "A1"
                                else -> "A${cand.rank - 1}"
                            }
                            Surface(
                                color = if (isSelected) InfoCyan.copy(alpha = 0.16f) else TerminalSurfaceHigh,
                                border = BorderStroke(1.dp, if (isSelected) InfoCyan else TerminalBorder),
                                shape = PillShape,
                                modifier = Modifier
                                    .clip(PillShape)
                                    .clickable { onSelectWaveCount(cand.id) }
                                    .testTag("chart_wave_count_pill_$idx")
                            ) {
                                Text(
                                    text = "$tag·${cand.currentWaveLabel}",
                                    style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                                    color = if (isSelected) InfoCyan else TextSecondary,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    }
                    val vColor = when (activeWaveCount.validityState) {
                        WaveValidityState.VALID -> BullEmerald
                        WaveValidityState.PROVISIONAL -> BinanceGold
                        WaveValidityState.INVALID -> BearCrimson
                        WaveValidityState.UNAVAILABLE -> TextMuted
                    }
                    Text(
                        text = "${activeWaveCount.patternType.label} • ${activeWaveCount.validityState.label} • Q:${activeWaveCount.waveScore}",
                        style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold),
                        color = vColor
                    )
                }
            }

            if (activeCandle != null && selectedLocalIndex != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(DeepNavyCanvas)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val cColor = if (activeCandle.isBullish) BullEmerald else BearCrimson
                    Text(
                        text = formatCandleTime(activeCandle.openTime),
                        style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                        color = BinanceGold
                    )
                    Text(
                        text = "O ${formatPrice(activeCandle.open)}  H ${formatPrice(activeCandle.high)}  L ${formatPrice(activeCandle.low)}  C ${formatPrice(activeCandle.close)}",
                        style = MonoCaption.copy(fontSize = 10.sp),
                        color = cColor
                    )
                    if (activeEma9 != null && activeEma21 != null) {
                        Text(
                            text = "E9 ${formatPrice(activeEma9)}",
                            style = MonoCaption.copy(fontSize = 9.5.sp),
                            color = TextSecondary
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Main Candlestick Pane: Static Canvas + Crosshair Overlay Canvas (60 FPS scrubbing)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(232.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ObsidianBg)
                    .pointerInput(visibleCandles.size) {
                        detectTapGestures(
                            onTap = { offset ->
                                if (visibleCandles.isNotEmpty()) {
                                    val chartWidth = size.width * 0.82f
                                    val step = chartWidth / visibleCandles.size.coerceAtLeast(1)
                                    val tapped = (offset.x / step).toInt().coerceIn(0, visibleCandles.lastIndex)
                                    onSelectLocalIndex(if (selectedLocalIndex == tapped) null else tapped)
                                }
                            }
                        )
                    }
                    .pointerInput(visibleCandles.size) {
                        detectHorizontalDragGestures(
                            onHorizontalDrag = { change, _ ->
                                change.consume()
                                if (visibleCandles.isNotEmpty()) {
                                    val chartWidth = size.width * 0.82f
                                    val step = chartWidth / visibleCandles.size.coerceAtLeast(1)
                                    val dragged = (change.position.x / step).toInt().coerceIn(0, visibleCandles.lastIndex)
                                    onSelectLocalIndex(dragged)
                                }
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawMainCandlestickStaticLayer(
                        analysis = analysis,
                        config = config,
                        scaleCache = scaleCache,
                        startIndex = startIndex,
                        sliceCount = sliceCount,
                        gridLayouts = gridLayouts,
                        lastPriceTagLayout = lastPriceTagLayout,
                        planTagLayouts = planTagLayouts,
                        waveRenderBundle = waveRenderBundle,
                        reusablePath = sharedPath,
                        fillPath = fillPath
                    )
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val idx = selectedLocalIndex
                    if (idx != null && idx in visibleCandles.indices) {
                        val plotWidth = size.width * 0.82f
                        val topPad = 14f
                        val bottomPad = 10f
                        val pricePaneHeight = (size.height - topPad - bottomPad) * (if (config.showVolume) 0.78f else 0.96f)
                        val stepX = plotWidth / sliceCount.coerceAtLeast(1)
                        val cx = idx * stepX + stepX / 2f
                        val ratio = ((visibleCandles[idx].close - scaleCache.minPrice) / scaleCache.adjustedSpan)
                            .toFloat()
                            .coerceIn(0f, 1f)
                        val cy = topPad + pricePaneHeight * (1f - ratio)

                        drawLine(
                            color = BinanceGold.copy(alpha = 0.85f),
                            start = Offset(cx, 0f),
                            end = Offset(cx, size.height),
                            strokeWidth = 1.5f,
                            pathEffect = DASH_CROSSHAIR
                        )
                        drawLine(
                            color = BinanceGold.copy(alpha = 0.85f),
                            start = Offset(0f, cy),
                            end = Offset(plotWidth, cy),
                            strokeWidth = 1.5f,
                            pathEffect = DASH_CROSSHAIR
                        )
                        drawCircle(color = ObsidianBg, radius = 7f, center = Offset(cx, cy))
                        drawCircle(color = BinanceGold, radius = 4.5f, center = Offset(cx, cy))
                    }
                }
            }

            if (timeAxisLabels.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth(0.84f)
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    timeAxisLabels.forEach { t ->
                        Text(
                            text = t,
                            style = MonoCaption.copy(fontSize = 9.5.sp),
                            color = TextMuted
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun OscillatorCard(
    analysis: ChartAnalysis,
    visibleCount: Int,
    oscillatorType: OscillatorType,
    selectedLocalIndex: Int?,
    onSelectOscillator: (OscillatorType) -> Unit,
    modifier: Modifier = Modifier
) {
    val total = analysis.candles.size
    val sliceCount = min(visibleCount, total)
    val startIndex = (total - sliceCount).coerceAtLeast(0)
    val endIndex = startIndex + sliceCount
    val activeIdx = selectedLocalIndex?.coerceIn(0, (sliceCount - 1).coerceAtLeast(0))
        ?: (sliceCount - 1).coerceAtLeast(0)
    val activeGlobalIdx = startIndex + activeIdx

    val activeRsi = analysis.indicators.rsi14.getOrNull(activeGlobalIdx)
    val activeMacd = analysis.indicators.macdLine.getOrNull(activeGlobalIdx)

    val macdMaxAbs = remember(analysis.indicators, startIndex, endIndex) {
        var maxV = 0.0
        for (i in startIndex until endIndex) {
            analysis.indicators.macdLine.getOrNull(i)?.let { maxV = max(maxV, abs(it)) }
            analysis.indicators.macdSignal.getOrNull(i)?.let { maxV = max(maxV, abs(it)) }
            analysis.indicators.macdHist.getOrNull(i)?.let { maxV = max(maxV, abs(it)) }
        }
        maxV.coerceAtLeast(1.0)
    }

    val textMeasurer = rememberTextMeasurer()
    val rsi70Layout = remember { textMeasurer.measure("70", style = RSI_LABEL_STYLE) }
    val rsi30Layout = remember { textMeasurer.measure("30", style = RSI_LABEL_STYLE) }
    val macd0Layout = remember { textMeasurer.measure("0", style = RSI_LABEL_STYLE) }
    val sharedPath = remember { Path() }

    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                V2SegmentedControl(
                    options = OscillatorType.entries.map { it.label },
                    selectedIndex = OscillatorType.entries.indexOf(oscillatorType).coerceAtLeast(0),
                    onSelect = { idx ->
                        OscillatorType.entries.getOrNull(idx)?.let(onSelectOscillator)
                    },
                    activeColor = BinanceGold,
                    testTagPrefix = "osc_tab",
                    modifier = Modifier.width(172.dp)
                )

                val readout = if (oscillatorType == OscillatorType.RSI) {
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = TextSecondary)) { append("RSI(14) ") }
                        withStyle(SpanStyle(color = VioletSignal, fontWeight = FontWeight.Bold)) {
                            append(activeRsi?.let { String.format(Locale.US, "%.1f", it) } ?: "--")
                        }
                    }
                } else {
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = TextSecondary)) { append("MACD ") }
                        withStyle(
                            SpanStyle(
                                color = if ((activeMacd ?: 0.0) >= 0) BullEmerald else BearCrimson,
                                fontWeight = FontWeight.Bold
                            )
                        ) {
                            append(activeMacd?.let { String.format(Locale.US, "%.2f", it) } ?: "--")
                        }
                    }
                }

                Text(
                    text = readout,
                    style = MonoCaption.copy(fontSize = 12.5.sp)
                )
            }

            Spacer(modifier = Modifier.height(10.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(78.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(ObsidianBg)
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    when (oscillatorType) {
                        OscillatorType.RSI -> drawRsiStaticPane(
                            rsiSeries = analysis.indicators.rsi14,
                            startIndex = startIndex,
                            sliceCount = sliceCount,
                            label70 = rsi70Layout,
                            label30 = rsi30Layout,
                            reusablePath = sharedPath
                        )
                        OscillatorType.MACD -> drawMacdStaticPane(
                            macdLine = analysis.indicators.macdLine,
                            signalLine = analysis.indicators.macdSignal,
                            histLine = analysis.indicators.macdHist,
                            maxAbs = macdMaxAbs,
                            startIndex = startIndex,
                            sliceCount = sliceCount,
                            zeroLabel = macd0Layout,
                            reusablePath = sharedPath
                        )
                    }
                }

                Canvas(modifier = Modifier.fillMaxSize()) {
                    val idx = selectedLocalIndex
                    if (idx != null && sliceCount > 0) {
                        val plotWidth = size.width * 0.88f
                        val stepX = plotWidth / sliceCount
                        val cx = idx * stepX + stepX / 2f
                        drawLine(
                            color = BinanceGold.copy(alpha = 0.65f),
                            start = Offset(cx, 0f),
                            end = Offset(cx, size.height),
                            strokeWidth = 1.2f
                        )
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawMainCandlestickStaticLayer(
    analysis: ChartAnalysis,
    config: BotConfig,
    scaleCache: ChartScaleCache,
    startIndex: Int,
    sliceCount: Int,
    gridLayouts: List<TextLayoutResult>,
    lastPriceTagLayout: TextLayoutResult,
    planTagLayouts: List<TextLayoutResult>,
    waveRenderBundle: WaveRenderBundle?,
    reusablePath: Path,
    fillPath: Path
) {
    val endIndex = startIndex + sliceCount
    val visible = analysis.candles.subList(startIndex, endIndex)
    if (visible.isEmpty()) return

    val plotWidth = size.width * 0.82f
    val axisX = plotWidth + 8f
    val topPad = 14f
    val bottomPad = 10f
    val pricePaneHeight = (size.height - topPad - bottomPad) * (if (config.showVolume) 0.78f else 0.96f)
    val volPaneTop = topPad + pricePaneHeight + 6f
    val volPaneHeight = (size.height - bottomPad - volPaneTop).coerceAtLeast(12f)

    fun yForPrice(p: Double): Float {
        if (!p.isFinite() || !scaleCache.adjustedSpan.isFinite() || scaleCache.adjustedSpan <= 0.0) {
            return topPad
        }
        val ratio = ((p - scaleCache.minPrice) / scaleCache.adjustedSpan).toFloat().coerceIn(0f, 1f)
        return topPad + pricePaneHeight * (1f - ratio)
    }

    // Horizontal price grid lines + Y-axis labels
    for (step in 0..3) {
        val frac = step / 3f
        val y = topPad + pricePaneHeight * frac
        drawLine(
            color = TerminalSurfaceHigh,
            start = Offset(0f, y),
            end = Offset(plotWidth, y),
            strokeWidth = 1.2f
        )
        gridLayouts.getOrNull(step)?.let { measured ->
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(axisX, (y - measured.size.height / 2f).coerceIn(2f, size.height - measured.size.height))
            )
        }
    }

    // Support / Resistance Levels
    if (config.showSupportResistance) {
        analysis.supportLevels.forEach { lvl ->
            if (lvl in scaleCache.minPrice..scaleCache.maxPrice) {
                val y = yForPrice(lvl)
                drawLine(
                    color = BullEmerald.copy(alpha = 0.42f),
                    start = Offset(0f, y),
                    end = Offset(plotWidth, y),
                    strokeWidth = 1.2f,
                    pathEffect = DASH_SR
                )
            }
        }
        analysis.resistanceLevels.forEach { lvl ->
            if (lvl in scaleCache.minPrice..scaleCache.maxPrice) {
                val y = yForPrice(lvl)
                drawLine(
                    color = BearCrimson.copy(alpha = 0.42f),
                    start = Offset(0f, y),
                    end = Offset(plotWidth, y),
                    strokeWidth = 1.2f,
                    pathEffect = DASH_SR
                )
            }
        }
    }

    // Bollinger Bands subtle shaded envelope + edges (HTML v2 style)
    if (config.showBollinger) {
        drawBollingerBandFill(
            fillPath = fillPath,
            upper = analysis.indicators.bbUpper,
            lower = analysis.indicators.bbLower,
            startIndex = startIndex,
            endIndex = endIndex,
            plotWidth = plotWidth,
            yForValue = ::yForPrice
        )
        drawIndicatorLine(reusablePath, analysis.indicators.bbUpper, startIndex, endIndex, plotWidth, InfoCyan.copy(alpha = 0.4f), 1.4f, ::yForPrice)
        drawIndicatorLine(reusablePath, analysis.indicators.bbLower, startIndex, endIndex, plotWidth, InfoCyan.copy(alpha = 0.4f), 1.4f, ::yForPrice)
    }

    // Volume bars
    if (config.showVolume) {
        val stepX = plotWidth / sliceCount
        val barWidth = (stepX * 0.65f).coerceAtLeast(2f)
        for (idx in visible.indices) {
            val candle = visible[idx]
            val cx = idx * stepX + stepX / 2f
            val h = ((candle.volume / scaleCache.maxVolume).toFloat() * volPaneHeight).coerceAtLeast(2f)
            val color = if (candle.isBullish) BullEmerald.copy(alpha = 0.35f) else BearCrimson.copy(alpha = 0.35f)
            drawRect(
                color = color,
                topLeft = Offset(cx - barWidth / 2f, volPaneTop + volPaneHeight - h),
                size = Size(barWidth, h)
            )
        }
    }

    // Candlesticks
    val stepX = plotWidth / sliceCount
    val bodyWidth = (stepX * 0.60f).coerceIn(2f, 14f)
    val wickWidth = (bodyWidth * 0.22f).coerceIn(1.2f, 2.5f)
    for (idx in visible.indices) {
        val candle = visible[idx]
        val cx = idx * stepX + stepX / 2f
        val candleColor = if (candle.isBullish) BullEmerald else BearCrimson

        val yHigh = yForPrice(candle.high)
        val yLow = yForPrice(candle.low)
        val yOpen = yForPrice(candle.open)
        val yClose = yForPrice(candle.close)

        drawLine(
            color = candleColor,
            start = Offset(cx, yHigh),
            end = Offset(cx, yLow),
            strokeWidth = wickWidth
        )

        val bodyTop = min(yOpen, yClose)
        val bodyHeight = max(abs(yClose - yOpen), 2f)
        drawRoundRect(
            color = candleColor,
            topLeft = Offset(cx - bodyWidth / 2f, bodyTop),
            size = Size(bodyWidth, bodyHeight),
            cornerRadius = CornerRadius(2f, 2f)
        )
    }

    // EMA Overlays (EMA9 gold, EMA21 cyan, EMA50 violet matching HTML legend)
    if (config.showEma) {
        drawIndicatorLine(reusablePath, analysis.indicators.ema50, startIndex, endIndex, plotWidth, VioletSignal.copy(alpha = 0.92f), 2.0f, ::yForPrice)
        drawIndicatorLine(reusablePath, analysis.indicators.ema21, startIndex, endIndex, plotWidth, InfoCyan.copy(alpha = 0.92f), 2.0f, ::yForPrice)
        drawIndicatorLine(reusablePath, analysis.indicators.ema9, startIndex, endIndex, plotWidth, BinanceGold.copy(alpha = 0.95f), 2.3f, ::yForPrice)
    }

    // Right-side Current Price Tag (emerald pill matching HTML #0ECB81 tag)
    val lastY = yForPrice(analysis.ticker.lastPrice).coerceIn(10f, pricePaneHeight - 10f)
    val tagH = lastPriceTagLayout.size.height + 6f
    val tagW = (size.width - axisX + 2f).coerceAtLeast(lastPriceTagLayout.size.width + 8f)
    drawRoundRect(
        color = if (analysis.ticker.priceChangePercent24h >= 0) BullEmerald else BearCrimson,
        topLeft = Offset(axisX - 3f, lastY - tagH / 2f),
        size = Size(tagW, tagH),
        cornerRadius = CornerRadius(4f, 4f)
    )
    drawText(
        textLayoutResult = lastPriceTagLayout,
        topLeft = Offset(axisX + 2f, lastY - lastPriceTagLayout.size.height / 2f)
    )

    // Left-aligned dashed SL / TP1 / TP2 pills (de-overlapped cleanly, matching HTML drawChart)
    val planBounds = scaleCache.activePlanBounds
    if (config.showTradePlan && planBounds != null && planTagLayouts.size >= 2) {
        val rawLevels = buildList {
            add(Triple(yForPrice(planBounds.first), BearCrimson, planTagLayouts[0]))
            add(Triple(yForPrice(planBounds.second), BullEmerald, planTagLayouts[1]))
            val tp2 = planBounds.third
            if (tp2 != null && planTagLayouts.size >= 3) {
                add(Triple(yForPrice(tp2), BullEmerald, planTagLayouts[2]))
            }
        }.sortedBy { it.first }

        val adjustedTagYs = FloatArray(rawLevels.size)
        val minSpacing = 22f
        rawLevels.forEachIndexed { i, item ->
            var labelY = item.first.coerceIn(12f, pricePaneHeight - 12f)
            if (i > 0 && labelY - adjustedTagYs[i - 1] < minSpacing) {
                labelY = (adjustedTagYs[i - 1] + minSpacing).coerceAtMost(pricePaneHeight - 10f)
            }
            adjustedTagYs[i] = labelY
        }

        rawLevels.forEachIndexed { i, (lineY, color, layout) ->
            drawLine(
                color = color.copy(alpha = 0.85f),
                start = Offset(0f, lineY),
                end = Offset(plotWidth, lineY),
                strokeWidth = 1.6f,
                pathEffect = DASH_PLAN
            )
            val tagY = adjustedTagYs[i]
            val badgeH = layout.size.height + 7f
            val badgeW = layout.size.width + 14f
            drawRoundRect(
                color = ObsidianBg,
                topLeft = Offset(6f, tagY - badgeH / 2f),
                size = Size(badgeW, badgeH),
                cornerRadius = CornerRadius(6f, 6f)
            )
            drawRoundRect(
                color = color,
                topLeft = Offset(6f, tagY - badgeH / 2f),
                size = Size(badgeW, badgeH),
                cornerRadius = CornerRadius(6f, 6f),
                style = Stroke(width = 1.4f)
            )
            drawText(
                textLayoutResult = layout,
                topLeft = Offset(13f, tagY - layout.size.height / 2f)
            )
        }
    }

    // Elliott Wave Structure Overlay (causal zigzag legs, confirmed solid vs provisional dashed, badges, Fibs, invalidation)
    if (waveRenderBundle != null && sliceCount > 0) {
        drawElliottWaveOverlay(
            bundle = waveRenderBundle,
            scaleCache = scaleCache,
            startIndex = startIndex,
            endIndex = endIndex,
            stepX = stepX,
            plotWidth = plotWidth,
            topPad = topPad,
            pricePaneHeight = pricePaneHeight,
            yForPrice = ::yForPrice
        )
    }
}

private fun conciseWaveLabel(raw: String): String {
    val clean = raw.trim()
    return when {
        clean.startsWith("W", ignoreCase = true) && clean.length in 2..3 && clean[1].isDigit() ->
            clean.drop(1)
        clean.length > 3 -> clean.take(2)
        else -> clean
    }
}

private fun DrawScope.drawElliottWaveOverlay(
    bundle: WaveRenderBundle,
    scaleCache: ChartScaleCache,
    startIndex: Int,
    endIndex: Int,
    stepX: Float,
    plotWidth: Float,
    topPad: Float,
    pricePaneHeight: Float,
    yForPrice: (Double) -> Float
) {
    fun keyForPivot(p: WavePivot) = "${p.timestampMillis}:${p.index}"
    fun xForGlobal(g: Int): Float = (g - startIndex) * stepX + stepX / 2f

    // 1. Optional Fibonacci target horizontal guides inside price bounds
    bundle.fibTargets.forEach { (price, layout) ->
        if (price in scaleCache.minPrice..scaleCache.maxPrice) {
            val y = yForPrice(price)
            drawLine(
                color = InfoCyan.copy(alpha = 0.35f),
                start = Offset(0f, y),
                end = Offset(plotWidth, y),
                strokeWidth = 1f,
                pathEffect = DASH_SR
            )
            drawText(
                textLayoutResult = layout,
                topLeft = Offset(
                    (plotWidth - layout.size.width - 6f).coerceAtLeast(4f),
                    (y - layout.size.height - 2f).coerceIn(topPad, pricePaneHeight - layout.size.height)
                )
            )
        }
    }

    // 2. Elliott Wave Invalidation Level
    val inv = bundle.candidate.invalidationLevel
    if (inv in scaleCache.minPrice..scaleCache.maxPrice && bundle.invLabelLayout != null) {
        val invY = yForPrice(inv)
        drawLine(
            color = BearCrimson.copy(alpha = 0.65f),
            start = Offset(0f, invY),
            end = Offset(plotWidth, invY),
            strokeWidth = 1.3f,
            pathEffect = DASH_CROSSHAIR
        )
        drawText(
            textLayoutResult = bundle.invLabelLayout,
            topLeft = Offset(
                (plotWidth - bundle.invLabelLayout.size.width - 6f).coerceAtLeast(4f),
                (invY + 2f).coerceIn(topPad, pricePaneHeight - bundle.invLabelLayout.size.height)
            )
        )
    }

    // 3. Wave Legs (solid confirmed vs dashed provisional) with clean left-edge clipping
    bundle.candidate.legs.forEach { leg ->
        val gStart = bundle.pivotGlobalIndexByKey[keyForPivot(leg.startPivot)] ?: leg.startPivot.index
        val gEnd = bundle.pivotGlobalIndexByKey[keyForPivot(leg.endPivot)] ?: leg.endPivot.index
        if (gEnd < startIndex || gStart >= endIndex) return@forEach

        var sx = xForGlobal(gStart)
        var sy = yForPrice(leg.startPivot.price)
        var ex = xForGlobal(gEnd)
        var ey = yForPrice(leg.endPivot.price)

        if (sx < 0f && ex > 0f) {
            val frac = (0f - sx) / (ex - sx)
            sy += (ey - sy) * frac
            sx = 0f
        }
        if (ex > plotWidth && sx < plotWidth) {
            val frac = (plotWidth - sx) / (ex - sx)
            ey = sy + (ey - sy) * frac
            ex = plotWidth
        }

        drawLine(
            color = bundle.baseColor.copy(alpha = if (leg.isProvisional) 0.78f else 0.94f),
            start = Offset(sx, sy),
            end = Offset(ex, ey),
            strokeWidth = if (leg.isProvisional) 2.1f else 2.6f,
            cap = StrokeCap.Round,
            pathEffect = if (leg.isProvisional) DASH_PLAN else null
        )
    }

    // 4. Pivot Labels (0, 1..5, A..E, W..Z)
    bundle.pivotNodes.forEach { node ->
        if (node.globalIndex !in startIndex until endIndex) return@forEach
        val cx = xForGlobal(node.globalIndex).coerceIn(11f, (plotWidth - 11f).coerceAtLeast(11f))
        val anchorY = yForPrice(node.price)
        val offsetY = if (node.isHigh) anchorY - 15f else anchorY + 15f
        val cy = offsetY.coerceIn(topPad + 11f, (pricePaneHeight - 11f).coerceAtLeast(topPad + 11f))
        val radius = 10.5f

        drawCircle(
            color = ObsidianBg,
            radius = radius,
            center = Offset(cx, cy)
        )
        if (node.isConfirmed) {
            drawCircle(
                color = bundle.baseColor.copy(alpha = 0.24f),
                radius = radius,
                center = Offset(cx, cy)
            )
            drawCircle(
                color = bundle.baseColor,
                radius = radius,
                center = Offset(cx, cy),
                style = Stroke(width = 1.6f)
            )
        } else {
            drawCircle(
                color = BinanceGold,
                radius = radius,
                center = Offset(cx, cy),
                style = Stroke(width = 1.5f, pathEffect = DASH_CROSSHAIR)
            )
        }
        drawText(
            textLayoutResult = node.labelLayout,
            topLeft = Offset(
                cx - node.labelLayout.size.width / 2f,
                cy - node.labelLayout.size.height / 2f
            )
        )
    }
}

private fun DrawScope.drawBollingerBandFill(
    fillPath: Path,
    upper: List<Double?>,
    lower: List<Double?>,
    startIndex: Int,
    endIndex: Int,
    plotWidth: Float,
    yForValue: (Double) -> Float
) {
    val count = endIndex - startIndex
    if (count <= 1) return
    val stepX = plotWidth / count
    fillPath.reset()
    val lowerPts = ArrayList<Offset>(count)
    var started = false
    for (local in 0 until count) {
        val u = upper.getOrNull(startIndex + local)
        val l = lower.getOrNull(startIndex + local)
        if (u != null && l != null) {
            val x = local * stepX + stepX / 2f
            val yu = yForValue(u)
            val yl = yForValue(l)
            if (!started) {
                fillPath.moveTo(x, yu)
                started = true
            } else {
                fillPath.lineTo(x, yu)
            }
            lowerPts.add(Offset(x, yl))
        }
    }
    if (started && lowerPts.isNotEmpty()) {
        for (i in lowerPts.lastIndex downTo 0) {
            fillPath.lineTo(lowerPts[i].x, lowerPts[i].y)
        }
        fillPath.close()
        drawPath(
            path = fillPath,
            color = InfoCyan.copy(alpha = 0.06f)
        )
    }
}

private fun DrawScope.drawIndicatorLine(
    path: Path,
    series: List<Double?>,
    startIndex: Int,
    endIndex: Int,
    plotWidth: Float,
    color: Color,
    strokeWidth: Float,
    yForValue: (Double) -> Float
) {
    val count = endIndex - startIndex
    if (count <= 1) return
    val stepX = plotWidth / count
    path.reset()
    var started = false
    for (local in 0 until count) {
        val value = series.getOrNull(startIndex + local)
        if (value != null) {
            val x = local * stepX + stepX / 2f
            val y = yForValue(value)
            if (!started) {
                path.moveTo(x, y)
                started = true
            } else {
                path.lineTo(x, y)
            }
        }
    }
    if (started) {
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

private fun DrawScope.drawRsiStaticPane(
    rsiSeries: List<Double?>,
    startIndex: Int,
    sliceCount: Int,
    label70: TextLayoutResult,
    label30: TextLayoutResult,
    reusablePath: Path
) {
    val plotWidth = size.width * 0.88f
    val axisX = plotWidth + 8f
    val topPad = 10f
    val height = size.height - 20f

    fun yForRsi(v: Double): Float {
        val clamped = v.coerceIn(0.0, 100.0)
        return topPad + height * (1f - (clamped / 100.0).toFloat())
    }

    val y70 = yForRsi(70.0)
    drawLine(TerminalBorder, Offset(0f, y70), Offset(plotWidth, y70), 1.2f, pathEffect = DASH_RSI)
    drawText(label70, topLeft = Offset(axisX, y70 - label70.size.height / 2f))

    val y30 = yForRsi(30.0)
    drawLine(TerminalBorder, Offset(0f, y30), Offset(plotWidth, y30), 1.2f, pathEffect = DASH_RSI)
    drawText(label30, topLeft = Offset(axisX, y30 - label30.size.height / 2f))

    drawIndicatorLine(
        path = reusablePath,
        series = rsiSeries,
        startIndex = startIndex,
        endIndex = startIndex + sliceCount,
        plotWidth = plotWidth,
        color = VioletSignal,
        strokeWidth = 2.6f,
        yForValue = ::yForRsi
    )

    // Terminal dot at latest RSI reading (matching HTML)
    val lastLocal = (sliceCount - 1).coerceAtLeast(0)
    val lastVal = rsiSeries.getOrNull(startIndex + lastLocal)
    if (lastVal != null && sliceCount > 0) {
        val stepX = plotWidth / sliceCount
        val cx = lastLocal * stepX + stepX / 2f
        drawCircle(
            color = VioletSignal,
            radius = 5f,
            center = Offset(cx, yForRsi(lastVal))
        )
    }
}

private fun DrawScope.drawMacdStaticPane(
    macdLine: List<Double?>,
    signalLine: List<Double?>,
    histLine: List<Double?>,
    maxAbs: Double,
    startIndex: Int,
    sliceCount: Int,
    zeroLabel: TextLayoutResult,
    reusablePath: Path
) {
    val plotWidth = size.width * 0.88f
    val axisX = plotWidth + 8f
    val endIndex = startIndex + sliceCount
    val topPad = 10f
    val height = size.height - 20f

    fun yForVal(v: Double): Float {
        val norm = ((v / maxAbs).coerceIn(-1.0, 1.0) + 1.0) / 2.0
        return topPad + height * (1f - norm.toFloat())
    }

    val zeroY = yForVal(0.0)
    drawLine(TerminalBorder, Offset(0f, zeroY), Offset(plotWidth, zeroY), 1f)
    drawText(zeroLabel, topLeft = Offset(axisX, zeroY - zeroLabel.size.height / 2f))

    val stepX = plotWidth / sliceCount.coerceAtLeast(1)
    val barW = (stepX * 0.6f).coerceAtLeast(2f)
    for (local in 0 until sliceCount) {
        val hVal = histLine.getOrNull(startIndex + local) ?: continue
        val cx = local * stepX + stepX / 2f
        val yH = yForVal(hVal)
        val barTop = min(zeroY, yH)
        val barHeight = max(abs(yH - zeroY), 1.5f)
        drawRect(
            color = if (hVal >= 0) BullEmerald.copy(alpha = 0.7f) else BearCrimson.copy(alpha = 0.7f),
            topLeft = Offset(cx - barW / 2f, barTop),
            size = Size(barW, barHeight)
        )
    }

    drawIndicatorLine(reusablePath, macdLine, startIndex, endIndex, plotWidth, InfoCyan, 2.2f, ::yForVal)
    drawIndicatorLine(reusablePath, signalLine, startIndex, endIndex, plotWidth, BinanceGold, 2.2f, ::yForVal)
}
