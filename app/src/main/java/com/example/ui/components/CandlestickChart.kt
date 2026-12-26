package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AreaChart
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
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
import com.example.ui.theme.TerminalHighlightBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import com.example.ui.theme.VioletSignal
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private val DASH_SR = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))
private val DASH_PLAN = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))
private val DASH_CROSSHAIR = PathEffect.dashPathEffect(floatArrayOf(5f, 5f))
private val DASH_GRID = PathEffect.dashPathEffect(floatArrayOf(3f, 6f))
private val DASH_RSI = PathEffect.dashPathEffect(floatArrayOf(6f, 6f))

private enum class ChartDisplayMode { CANDLES, AREA }
private enum class ChartInteractionMode { CROSSHAIR, PAN }

private val axisTimeFormatter = ThreadLocal.withInitial {
    SimpleDateFormat("HH:mm", Locale.US)
}

private val GRID_LABEL_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 8.4.sp,
    color = TextMuted
)

private val LAST_PRICE_TAG_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 8.3.sp,
    fontWeight = FontWeight.ExtraBold,
    color = Color(0xFF041C14)
)

private val COUNTDOWN_TAG_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 7.6.sp,
    fontWeight = FontWeight.Bold,
    color = TextPrimary
)

private val CROSSHAIR_PRICE_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 8.2.sp,
    fontWeight = FontWeight.ExtraBold,
    color = Color(0xFF141100)
)

private val CROSSHAIR_TIME_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 8.0.sp,
    fontWeight = FontWeight.Bold,
    color = Color(0xFF141100)
)

private val EXTREMUM_LABEL_STYLE = TextStyle(
    fontFamily = JetBrainsMonoFamily,
    fontSize = 7.8.sp,
    fontWeight = FontWeight.Bold,
    color = TextSecondary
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
private data class TradePlanOverlayLevels(
    val entry: Double,
    val stopLoss: Double,
    val takeProfit1: Double,
    val takeProfit2: Double?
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
    val planLevels: TradePlanOverlayLevels?,
    val highLocalIndex: Int,
    val highPrice: Double,
    val lowLocalIndex: Int,
    val lowPrice: Double,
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
    onToggleEma: (() -> Unit)? = null,
    onToggleBollinger: (() -> Unit)? = null,
    onToggleSupportResistance: (() -> Unit)? = null,
    onToggleTradePlan: (() -> Unit)? = null,
    onToggleVolume: (() -> Unit)? = null,
    externalZoomCount: Int? = null,
    onExternalZoomCountChange: ((Int) -> Unit)? = null,
    externalPanOffset: Int = 0,
    onExternalPanOffsetChange: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val total = analysis.candles.size
    var displayMode by rememberSaveable { mutableStateOf(ChartDisplayMode.CANDLES) }
    var interactionMode by rememberSaveable { mutableStateOf(ChartInteractionMode.CROSSHAIR) }
    var isExpanded by rememberSaveable { mutableStateOf(false) }

    var internalZoomCount by remember(visibleCount, total) {
        mutableIntStateOf(visibleCount.coerceIn(20, total.coerceAtLeast(20)))
    }
    var internalPanOffset by remember(analysis.symbol, analysis.timeframe) {
        mutableIntStateOf(0)
    }

    val effectiveVisibleTarget = (externalZoomCount ?: internalZoomCount).coerceIn(20, total.coerceAtLeast(20))
    val sliceCount = min(effectiveVisibleTarget, total)
    val maxPan = (total - sliceCount).coerceAtLeast(0)
    val panOffset = (if (onExternalPanOffsetChange != null) externalPanOffset else internalPanOffset).coerceIn(0, maxPan)

    val endIndex = (total - panOffset).coerceIn(sliceCount, total)
    val startIndex = (endIndex - sliceCount).coerceAtLeast(0)

    val updateZoomCount: (Int) -> Unit = { nextCount ->
        val clamped = nextCount.coerceIn(20, total.coerceAtLeast(20))
        if (onExternalZoomCountChange != null) {
            onExternalZoomCountChange(clamped)
        } else {
            internalZoomCount = clamped
        }
    }
    val updatePanOffset: (Int) -> Unit = { nextPan ->
        val clamped = nextPan.coerceIn(0, (total - sliceCount).coerceAtLeast(0))
        if (onExternalPanOffsetChange != null) {
            onExternalPanOffsetChange(clamped)
        } else {
            internalPanOffset = clamped
        }
    }

    val visibleCandles = remember(analysis.candles, startIndex, endIndex) {
        if (total == 0 || startIndex >= endIndex) emptyList()
        else analysis.candles.subList(startIndex, endIndex)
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
    val activeRsi = analysis.indicators.rsi14.getOrNull(activeGlobalIdx)
    val pairParts = remember(analysis.symbol) { splitPerpSymbol(analysis.symbol) }

    // Live candle close countdown ticker (updates every 1s)
    var countdownText by remember(analysis.timeframe) { mutableStateOf("--:--") }
    LaunchedEffect(analysis.symbol, analysis.timeframe) {
        val tfMs = analysis.timeframe.durationMillis.coerceAtLeast(60_000L)
        while (true) {
            val now = System.currentTimeMillis()
            val nextClose = ((now / tfMs) + 1L) * tfMs
            val remSec = ((nextClose - now) / 1000L).coerceAtLeast(0L)
            val h = remSec / 3600L
            val m = (remSec % 3600L) / 60L
            val s = remSec % 60L
            countdownText = if (h > 0L) {
                String.format(Locale.US, "%d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.US, "%02d:%02d", m, s)
            }
            delay(1000L)
        }
    }

    val scaleCache = remember(
        analysis,
        config.showBollinger,
        config.showTradePlan,
        config.showElliottWave,
        activeWaveCount,
        startIndex,
        endIndex
    ) {
        var minP = if (visibleCandles.isEmpty()) 0.0 else Double.MAX_VALUE
        var maxP = if (visibleCandles.isEmpty()) 1.0 else -Double.MAX_VALUE
        var highIdx = 0
        var lowIdx = 0
        var highVal = if (visibleCandles.isEmpty()) 1.0 else -Double.MAX_VALUE
        var lowVal = if (visibleCandles.isEmpty()) 0.0 else Double.MAX_VALUE

        visibleCandles.forEachIndexed { idx, c ->
            if (c.high > highVal) {
                highVal = c.high
                highIdx = idx
            }
            if (c.low < lowVal) {
                lowVal = c.low
                lowIdx = idx
            }
            if (c.high > maxP) maxP = c.high
            if (c.low < minP) minP = c.low
        }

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
        val planLevels: TradePlanOverlayLevels? = if (haEval != null) {
            val np = haEval.netTradePlan
            if (haEval.decision != HighAccuracyDecision.NO_TRADE && np != null) {
                TradePlanOverlayLevels(
                    entry = np.entryPrice,
                    stopLoss = np.stopLoss,
                    takeProfit1 = np.takeProfit1,
                    takeProfit2 = if (np.supportedTakeProfitCount >= 2) np.takeProfit2 else null
                )
            } else null
        } else if (analysis.direction != SignalDirection.NEUTRAL && stdPlan != null) {
            TradePlanOverlayLevels(
                entry = stdPlan.entryPrice,
                stopLoss = stdPlan.stopLoss,
                takeProfit1 = stdPlan.takeProfit1,
                takeProfit2 = stdPlan.takeProfit2
            )
        } else null

        if (config.showTradePlan && planLevels != null) {
            maxP = max(maxP, max(planLevels.entry, max(planLevels.stopLoss, max(planLevels.takeProfit1, planLevels.takeProfit2 ?: planLevels.takeProfit1))))
            minP = min(minP, min(planLevels.entry, min(planLevels.stopLoss, min(planLevels.takeProfit1, planLevels.takeProfit2 ?: planLevels.takeProfit1))))
        }

        val span = (maxP - minP).coerceAtLeast(maxP * 0.002)
        minP -= span * 0.08
        maxP += span * 0.08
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
            planLevels = planLevels,
            highLocalIndex = highIdx,
            highPrice = highVal,
            lowLocalIndex = lowIdx,
            lowPrice = lowVal,
            macdMaxAbs = macdMax
        )
    }

    val textMeasurer: TextMeasurer = rememberTextMeasurer()

    val gridLayouts = remember(scaleCache.minPrice, scaleCache.maxPrice) {
        (0..4).map { step ->
            val priceAtLine = scaleCache.maxPrice - (scaleCache.adjustedSpan * (step / 4f))
            textMeasurer.measure(formatPrice(priceAtLine), style = GRID_LABEL_STYLE)
        }
    }

    val lastPriceTagLayout = remember(analysis.ticker.lastPrice) {
        textMeasurer.measure(formatPrice(analysis.ticker.lastPrice), style = LAST_PRICE_TAG_STYLE)
    }

    val countdownTagLayout = remember(countdownText, panOffset) {
        if (panOffset > 0) null
        else textMeasurer.measure(countdownText, style = COUNTDOWN_TAG_STYLE)
    }

    val highExtremumLayout = remember(scaleCache.highPrice) {
        textMeasurer.measure("H ${formatPrice(scaleCache.highPrice)}", style = EXTREMUM_LABEL_STYLE)
    }
    val lowExtremumLayout = remember(scaleCache.lowPrice) {
        textMeasurer.measure("L ${formatPrice(scaleCache.lowPrice)}", style = EXTREMUM_LABEL_STYLE)
    }

    val planTagLayouts = remember(scaleCache.planLevels) {
        val levels = scaleCache.planLevels
        if (levels == null) emptyList()
        else listOfNotNull(
            textMeasurer.measure(
                "ENT ${formatPrice(levels.entry)}",
                style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 8.2.sp, fontWeight = FontWeight.Bold, color = BinanceGold)
            ),
            textMeasurer.measure(
                "SL ${formatPrice(levels.stopLoss)}",
                style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 8.2.sp, fontWeight = FontWeight.Bold, color = BearCrimson)
            ),
            textMeasurer.measure(
                "TP1 ${formatPrice(levels.takeProfit1)}",
                style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 8.2.sp, fontWeight = FontWeight.Bold, color = BullEmerald)
            ),
            levels.takeProfit2?.let { tp2 ->
                textMeasurer.measure(
                    "TP2 ${formatPrice(tp2)}",
                    style = TextStyle(fontFamily = JetBrainsMonoFamily, fontSize = 8.2.sp, fontWeight = FontWeight.Bold, color = BullEmerald)
                )
            }
        )
    }

    val crosshairLayouts = remember(selectedLocalIndex, activeCandle, scaleCache) {
        if (selectedLocalIndex != null && activeCandle != null) {
            val pLayout = textMeasurer.measure(formatPrice(activeCandle.close), style = CROSSHAIR_PRICE_STYLE)
            val fmt = axisTimeFormatter.get()
            val tLabel = fmt?.format(Date(activeCandle.openTime)) ?: ""
            val tLayout = textMeasurer.measure(tLabel, style = CROSSHAIR_TIME_STYLE)
            pLayout to tLayout
        } else null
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

    val chartHeight by animateDpAsState(
        targetValue = if (isExpanded) 372.dp else 252.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "chartCanvasHeight"
    )

    val sharedPath = remember { Path() }
    val fillPath = remember { Path() }
    var panDragAccumulator by remember { mutableFloatStateOf(0f) }

    V2GlassCard(
        borderColor = TerminalHighlightBorder,
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
            // Top Terminal Chart Bar: Pair + Mode Switch + Pan/Crosshair + Zoom + Expand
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
                    CoinLogo(symbol = analysis.symbol, size = 22.dp)
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = "${pairParts.first}/${pairParts.second} · ${analysis.timeframe.label}",
                                style = MaterialTheme.typography.titleSmall.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.5.sp
                                ),
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (panOffset > 0) {
                                Surface(
                                    color = BinanceGold.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, BinanceGold.copy(alpha = 0.55f)),
                                    shape = PillShape,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .clip(PillShape)
                                        .clickable {
                                            updatePanOffset(0)
                                            onSelectLocalIndex(null)
                                        }
                                        .testTag("chart_jump_live_button")
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.MyLocation,
                                            contentDescription = "Jump to live candle",
                                            tint = BinanceGold,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "LIVE",
                                            style = MonoCaption.copy(fontSize = 9.sp, fontWeight = FontWeight.ExtraBold),
                                            color = BinanceGold
                                        )
                                    }
                                }
                            }
                        }
                        if (config.showEma || config.showBollinger) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (config.showEma) {
                                    Text("E9", style = MonoCaption.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold), color = BinanceGold)
                                    Text("E21", style = MonoCaption.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold), color = InfoCyan)
                                    Text("E50", style = MonoCaption.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold), color = VioletSignal)
                                }
                                if (config.showBollinger) {
                                    Text("BB(20)", style = MonoCaption.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold), color = TextSecondary)
                                }
                            }
                        }
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    // Display Mode (Candles / Area)
                    Surface(
                        color = TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = PillShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(PillShape)
                            .clickable {
                                displayMode = if (displayMode == ChartDisplayMode.CANDLES) {
                                    ChartDisplayMode.AREA
                                } else {
                                    ChartDisplayMode.CANDLES
                                }
                            }
                            .testTag("chart_mode_toggle")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (displayMode == ChartDisplayMode.CANDLES) Icons.Default.CandlestickChart else Icons.Default.AreaChart,
                                contentDescription = if (displayMode == ChartDisplayMode.CANDLES) "Switch to Area chart" else "Switch to Candlestick chart",
                                tint = InfoCyan,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }

                    // Interaction Mode (Crosshair Scrub vs History Pan)
                    val isPanMode = interactionMode == ChartInteractionMode.PAN
                    Surface(
                        color = if (isPanMode) BinanceGold.copy(alpha = 0.16f) else TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, if (isPanMode) BinanceGold else TerminalBorder),
                        shape = PillShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(PillShape)
                            .clickable {
                                interactionMode = if (isPanMode) ChartInteractionMode.CROSSHAIR else ChartInteractionMode.PAN
                            }
                            .testTag("chart_interaction_toggle")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (isPanMode) Icons.Default.OpenWith else Icons.Default.TouchApp,
                                contentDescription = if (isPanMode) "History Pan Mode" else "Crosshair Scrub Mode",
                                tint = if (isPanMode) BinanceGold else TextSecondary,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(3.dp))
                            Text(
                                text = if (isPanMode) "Pan" else "Cross",
                                style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                                color = if (isPanMode) BinanceGold else TextPrimary
                            )
                        }
                    }

                    // Zoom Pill
                    Surface(
                        color = TerminalSurfaceHigh,
                        shape = PillShape,
                        border = BorderStroke(1.dp, TerminalBorder),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(PillShape)
                            .clickable {
                                if (onExternalZoomCountChange != null) {
                                    val next = when {
                                        sliceCount <= 45 -> 80
                                        sliceCount <= 95 -> 130
                                        else -> 50
                                    }
                                    updateZoomCount(next)
                                } else {
                                    onCycleZoom()
                                }
                            }
                            .testTag("chart_zoom_button")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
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
                                style = MonoCaption.copy(fontSize = 9.8.sp, fontWeight = FontWeight.Bold),
                                color = TextPrimary
                            )
                        }
                    }

                    // Expand Height Button
                    Surface(
                        color = if (isExpanded) InfoCyan.copy(alpha = 0.16f) else TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, if (isExpanded) InfoCyan.copy(alpha = 0.6f) else TerminalBorder),
                        shape = PillShape,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(PillShape)
                            .clickable { isExpanded = !isExpanded }
                            .testTag("chart_expand_toggle")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = if (isExpanded) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
                                contentDescription = if (isExpanded) "Compact chart height" else "Expand chart height",
                                tint = if (isExpanded) InfoCyan else TextSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            // Elliott Wave Sub-ribbon (Alternative Counts & Wave Score)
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
                                    .minimumInteractiveComponentSize()
                                    .clip(PillShape)
                                    .clickable { onSelectWaveCount(cand.id) }
                                    .testTag("chart_wave_count_pill_$idx")
                            ) {
                                Text(
                                    text = "$tag·${cand.currentWaveLabel}",
                                    style = MonoCaption.copy(fontSize = 9.5.sp, fontWeight = FontWeight.Bold),
                                    color = if (isSelected) InfoCyan else TextSecondary,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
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

            // Live OHLCV + Indicator Inspector HUD
            if (activeCandle != null) {
                Spacer(modifier = Modifier.height(7.dp))
                val isSelected = selectedLocalIndex != null
                val cColor = if (activeCandle.isBullish) BullEmerald else BearCrimson
                val candleChangePct = if (activeCandle.open > 0.0) {
                    ((activeCandle.close - activeCandle.open) / activeCandle.open) * 100.0
                } else 0.0

                Surface(
                    color = DeepNavyCanvas,
                    border = BorderStroke(1.dp, if (isSelected) BinanceGold.copy(alpha = 0.55f) else TerminalBorder),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = if (isSelected) formatCandleTime(activeCandle.openTime) else "LIVE BAR",
                                    style = MonoCaption.copy(fontSize = 9.8.sp, fontWeight = FontWeight.ExtraBold),
                                    color = if (isSelected) BinanceGold else InfoCyan
                                )
                                Text(
                                    text = "${if (candleChangePct >= 0) "+" else ""}${String.format(Locale.US, "%.2f", candleChangePct)}%",
                                    style = MonoCaption.copy(fontSize = 9.8.sp, fontWeight = FontWeight.Bold),
                                    color = cColor
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "Vol ${formatCompactUsd(activeCandle.quoteVolume)}",
                                    style = MonoCaption.copy(fontSize = 9.3.sp),
                                    color = TextSecondary
                                )
                                if (activeRsi != null) {
                                    Text(
                                        text = "RSI ${String.format(Locale.US, "%.1f", activeRsi)}",
                                        style = MonoCaption.copy(fontSize = 9.3.sp, fontWeight = FontWeight.Bold),
                                        color = VioletSignal
                                    )
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "O ${formatPrice(activeCandle.open)}  H ${formatPrice(activeCandle.high)}  L ${formatPrice(activeCandle.low)}  C ${formatPrice(activeCandle.close)}",
                                style = MonoCaption.copy(fontSize = 9.6.sp),
                                color = cColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (activeEma9 != null && activeEma21 != null) {
                                Text(
                                    text = "E9 ${formatPrice(activeEma9)}",
                                    style = MonoCaption.copy(fontSize = 9.2.sp),
                                    color = BinanceGold
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Main Interactive TradingView-Grade Canvas
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(chartHeight)
                    .clip(RoundedCornerShape(12.dp))
                    .background(ObsidianBg)
                    // 2-Finger Pinch-to-Zoom (does NOT block LazyColumn single-finger vertical scroll)
                    .pointerInput(total, sliceCount) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var pinchAccum = 1f
                            do {
                                val event = awaitPointerEvent()
                                val pressedCount = event.changes.count { it.pressed }
                                if (pressedCount >= 2) {
                                    val zoomFactor = event.calculateZoom()
                                    if (abs(zoomFactor - 1f) > 0.015f) {
                                        pinchAccum *= zoomFactor
                                        if (abs(pinchAccum - 1f) > 0.06f) {
                                            val currentVisible = (externalZoomCount ?: internalZoomCount)
                                            val nextVisible = (currentVisible / pinchAccum).roundToInt()
                                                .coerceIn(20, total.coerceAtLeast(20))
                                            updateZoomCount(nextVisible)
                                            pinchAccum = 1f
                                        }
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }
                    // Tap to focus candle OHLCV / Double-Tap to toggle expanded Cinema Chart
                    .pointerInput(visibleCandles.size, selectedLocalIndex) {
                        detectTapGestures(
                            onTap = { offset ->
                                if (visibleCandles.isNotEmpty()) {
                                    val chartWidth = size.width * 0.81f
                                    val step = chartWidth / visibleCandles.size.coerceAtLeast(1)
                                    val tapped = (offset.x / step).toInt().coerceIn(0, visibleCandles.lastIndex)
                                    onSelectLocalIndex(if (selectedLocalIndex == tapped) null else tapped)
                                }
                            },
                            onDoubleTap = {
                                isExpanded = !isExpanded
                            }
                        )
                    }
                    // Horizontal Drag: Crosshair Scrub OR Smooth History Pan (lets vertical drag scroll LazyColumn!)
                    .pointerInput(visibleCandles.size, interactionMode, panOffset, maxPan) {
                        detectHorizontalDragGestures(
                            onDragStart = { panDragAccumulator = 0f },
                            onDragEnd = { panDragAccumulator = 0f },
                            onHorizontalDrag = { change, dragAmount ->
                                change.consume()
                                if (visibleCandles.isNotEmpty()) {
                                    val chartWidth = size.width * 0.81f
                                    val step = (chartWidth / visibleCandles.size.coerceAtLeast(1)).coerceAtLeast(2f)
                                    if (interactionMode == ChartInteractionMode.PAN) {
                                        panDragAccumulator += dragAmount
                                        val candleShift = (panDragAccumulator / step).toInt()
                                        if (candleShift != 0) {
                                            panDragAccumulator -= candleShift * step
                                            updatePanOffset(panOffset + candleShift)
                                        }
                                    } else {
                                        val dragged = (change.position.x / step).toInt().coerceIn(0, visibleCandles.lastIndex)
                                        onSelectLocalIndex(dragged)
                                    }
                                }
                            }
                        )
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawMainCandlestickStaticLayer(
                        analysis = analysis,
                        config = config,
                        displayMode = displayMode,
                        scaleCache = scaleCache,
                        startIndex = startIndex,
                        sliceCount = sliceCount,
                        panOffset = panOffset,
                        gridLayouts = gridLayouts,
                        lastPriceTagLayout = lastPriceTagLayout,
                        countdownTagLayout = countdownTagLayout,
                        highExtremumLayout = highExtremumLayout,
                        lowExtremumLayout = lowExtremumLayout,
                        planTagLayouts = planTagLayouts,
                        waveRenderBundle = waveRenderBundle,
                        reusablePath = sharedPath,
                        fillPath = fillPath
                    )
                }

                // 60 FPS Crosshair Overlay Layer with Floating Y-Price & X-Time Pills
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val idx = selectedLocalIndex
                    if (idx != null && idx in visibleCandles.indices) {
                        val plotWidth = size.width * 0.81f
                        val axisX = plotWidth + 8f
                        val topPad = 16f
                        val bottomPad = 12f
                        val pricePaneHeight = (size.height - topPad - bottomPad) * (if (config.showVolume) 0.78f else 0.96f)
                        val stepX = plotWidth / sliceCount.coerceAtLeast(1)
                        val cx = idx * stepX + stepX / 2f
                        val ratio = ((visibleCandles[idx].close - scaleCache.minPrice) / scaleCache.adjustedSpan)
                            .toFloat()
                            .coerceIn(0f, 1f)
                        val cy = topPad + pricePaneHeight * (1f - ratio)

                        drawLine(
                            color = BinanceGold.copy(alpha = 0.88f),
                            start = Offset(cx, 0f),
                            end = Offset(cx, size.height),
                            strokeWidth = 1.4f,
                            pathEffect = DASH_CROSSHAIR
                        )
                        drawLine(
                            color = BinanceGold.copy(alpha = 0.88f),
                            start = Offset(0f, cy),
                            end = Offset(plotWidth, cy),
                            strokeWidth = 1.4f,
                            pathEffect = DASH_CROSSHAIR
                        )
                        drawCircle(color = BinanceGold.copy(alpha = 0.28f), radius = 10f, center = Offset(cx, cy))
                        drawCircle(color = ObsidianBg, radius = 6.5f, center = Offset(cx, cy))
                        drawCircle(color = BinanceGold, radius = 4f, center = Offset(cx, cy))

                        crosshairLayouts?.let { (pLayout, tLayout) ->
                            // Right Y-axis Crosshair Price Pill
                            val pTagH = pLayout.size.height + 6f
                            val pTagW = (size.width - axisX + 2f).coerceAtLeast(pLayout.size.width + 8f)
                            val pTopY = (cy - pTagH / 2f).coerceIn(2f, pricePaneHeight - pTagH)
                            drawRoundRect(
                                color = BinanceGold,
                                topLeft = Offset(axisX - 3f, pTopY),
                                size = Size(pTagW, pTagH),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                            drawText(
                                textLayoutResult = pLayout,
                                topLeft = Offset(axisX + 2f, pTopY + 3f)
                            )

                            // Bottom X-axis Crosshair Time Pill
                            val tTagW = tLayout.size.width + 10f
                            val tTagH = tLayout.size.height + 5f
                            val tLeftX = (cx - tTagW / 2f).coerceIn(2f, (plotWidth - tTagW).coerceAtLeast(2f))
                            val tTopY = size.height - tTagH - 2f
                            drawRoundRect(
                                color = BinanceGold,
                                topLeft = Offset(tLeftX, tTopY),
                                size = Size(tTagW, tTagH),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                            drawText(
                                textLayoutResult = tLayout,
                                topLeft = Offset(tLeftX + 5f, tTopY + 2.5f)
                            )
                        }
                    }
                }
            }

            if (timeAxisLabels.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth(0.82f)
                        .padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    timeAxisLabels.forEach { t ->
                        Text(
                            text = t,
                            style = MonoCaption.copy(fontSize = 9.2.sp),
                            color = TextMuted
                        )
                    }
                }
            }

            // Quick Interactive Overlay Toolbar (EMA, BB, S/R, PLAN, VOL, WAVE)
            val hasOverlayCallbacks = onToggleEma != null || onToggleBollinger != null ||
                onToggleSupportResistance != null || onToggleTradePlan != null ||
                onToggleVolume != null || onToggleElliottWave != null

            if (hasOverlayCallbacks) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    onToggleEma?.let { toggle ->
                        ChartOverlayChip(
                            label = "EMA",
                            active = config.showEma,
                            activeColor = BinanceGold,
                            onClick = toggle,
                            testTag = "chart_overlay_ema"
                        )
                    }
                    onToggleBollinger?.let { toggle ->
                        ChartOverlayChip(
                            label = "BB",
                            active = config.showBollinger,
                            activeColor = InfoCyan,
                            onClick = toggle,
                            testTag = "chart_overlay_bb"
                        )
                    }
                    onToggleSupportResistance?.let { toggle ->
                        ChartOverlayChip(
                            label = "S/R",
                            active = config.showSupportResistance,
                            activeColor = BullEmerald,
                            onClick = toggle,
                            testTag = "chart_overlay_sr"
                        )
                    }
                    onToggleTradePlan?.let { toggle ->
                        ChartOverlayChip(
                            label = "PLAN",
                            active = config.showTradePlan,
                            activeColor = BearCrimson,
                            onClick = toggle,
                            testTag = "chart_overlay_plan"
                        )
                    }
                    onToggleVolume?.let { toggle ->
                        ChartOverlayChip(
                            label = "VOL",
                            active = config.showVolume,
                            activeColor = TextPrimary,
                            onClick = toggle,
                            testTag = "chart_overlay_vol"
                        )
                    }
                    onToggleElliottWave?.let { toggle ->
                        ChartOverlayChip(
                            label = "WAVE",
                            active = config.showElliottWave,
                            activeColor = VioletSignal,
                            onClick = toggle,
                            testTag = "chart_wave_toggle"
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChartOverlayChip(
    label: String,
    active: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    testTag: String
) {
    val bg by animateColorAsState(
        targetValue = if (active) activeColor.copy(alpha = 0.16f) else DeepNavyCanvas,
        animationSpec = tween(160),
        label = "chipBg"
    )
    val border by animateColorAsState(
        targetValue = if (active) activeColor.copy(alpha = 0.6f) else TerminalBorder,
        animationSpec = tween(160),
        label = "chipBorder"
    )
    Surface(
        color = bg,
        border = BorderStroke(1.dp, border),
        shape = PillShape,
        modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(PillShape)
            .clickable { onClick() }
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(if (active) activeColor else TextMuted.copy(alpha = 0.45f))
            )
            Text(
                text = label,
                style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                color = if (active) activeColor else TextSecondary
            )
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
    panOffsetFromRight: Int = 0,
    modifier: Modifier = Modifier
) {
    val total = analysis.candles.size
    val sliceCount = min(visibleCount, total)
    val maxPan = (total - sliceCount).coerceAtLeast(0)
    val safePan = panOffsetFromRight.coerceIn(0, maxPan)
    val endIndex = (total - safePan).coerceIn(sliceCount, total)
    val startIndex = (endIndex - sliceCount).coerceAtLeast(0)
    val activeIdx = selectedLocalIndex?.coerceIn(0, (sliceCount - 1).coerceAtLeast(0))
        ?: (sliceCount - 1).coerceAtLeast(0)
    val activeGlobalIdx = startIndex + activeIdx

    val activeRsi = analysis.indicators.rsi14.getOrNull(activeGlobalIdx)
    val activeMacd = analysis.indicators.macdLine.getOrNull(activeGlobalIdx)
    val activeMacdSignal = analysis.indicators.macdSignal.getOrNull(activeGlobalIdx)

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
    val areaPath = remember { Path() }

    V2GlassCard(
        borderColor = TerminalBorder,
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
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

                Column(horizontalAlignment = Alignment.End) {
                    if (oscillatorType == OscillatorType.RSI) {
                        val rsiVal = activeRsi ?: 50.0
                        val (zoneLabel, zoneColor) = when {
                            rsiVal >= 70.0 -> "OVERBOUGHT" to BearCrimson
                            rsiVal <= 30.0 -> "OVERSOLD" to BullEmerald
                            rsiVal >= 55.0 -> "BULL ZONE" to InfoCyan
                            rsiVal <= 45.0 -> "BEAR ZONE" to OrangeEma
                            else -> "NEUTRAL" to TextSecondary
                        }
                        val readout = buildAnnotatedString {
                            withStyle(SpanStyle(color = TextSecondary)) { append("RSI ") }
                            withStyle(SpanStyle(color = VioletSignal, fontWeight = FontWeight.ExtraBold)) {
                                append(activeRsi?.let { String.format(Locale.US, "%.1f", it) } ?: "--")
                            }
                        }
                        Text(text = readout, style = MonoCaption.copy(fontSize = 12.sp))
                        Text(
                            text = zoneLabel,
                            style = MonoCaption.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                            color = zoneColor
                        )
                    } else {
                        val diff = (activeMacd ?: 0.0) - (activeMacdSignal ?: 0.0)
                        val macdColor = if ((activeMacd ?: 0.0) >= 0) BullEmerald else BearCrimson
                        val readout = buildAnnotatedString {
                            withStyle(SpanStyle(color = TextSecondary)) { append("MACD ") }
                            withStyle(SpanStyle(color = macdColor, fontWeight = FontWeight.ExtraBold)) {
                                append(activeMacd?.let { String.format(Locale.US, "%.2f", it) } ?: "--")
                            }
                        }
                        Text(text = readout, style = MonoCaption.copy(fontSize = 12.sp))
                        Text(
                            text = if (diff >= 0.0) "BULL CROSS +" else "BEAR CROSS -",
                            style = MonoCaption.copy(fontSize = 9.sp, fontWeight = FontWeight.Bold),
                            color = if (diff >= 0.0) BullEmerald else BearCrimson
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(86.dp)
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
                            reusablePath = sharedPath,
                            areaPath = areaPath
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
                            color = BinanceGold.copy(alpha = 0.7f),
                            start = Offset(cx, 0f),
                            end = Offset(cx, size.height),
                            strokeWidth = 1.3f,
                            pathEffect = DASH_CROSSHAIR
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
    displayMode: ChartDisplayMode,
    scaleCache: ChartScaleCache,
    startIndex: Int,
    sliceCount: Int,
    panOffset: Int,
    gridLayouts: List<TextLayoutResult>,
    lastPriceTagLayout: TextLayoutResult,
    countdownTagLayout: TextLayoutResult?,
    highExtremumLayout: TextLayoutResult,
    lowExtremumLayout: TextLayoutResult,
    planTagLayouts: List<TextLayoutResult>,
    waveRenderBundle: WaveRenderBundle?,
    reusablePath: Path,
    fillPath: Path
) {
    val endIndex = startIndex + sliceCount
    if (startIndex >= endIndex || endIndex > analysis.candles.size) return
    val visible = analysis.candles.subList(startIndex, endIndex)
    if (visible.isEmpty()) return

    val plotWidth = size.width * 0.81f
    val axisX = plotWidth + 8f
    val topPad = 16f
    val bottomPad = 12f
    val pricePaneHeight = (size.height - topPad - bottomPad) * (if (config.showVolume) 0.78f else 0.96f)
    val volPaneTop = topPad + pricePaneHeight + 6f
    val volPaneHeight = (size.height - bottomPad - volPaneTop).coerceAtLeast(12f)
    val stepX = plotWidth / sliceCount.coerceAtLeast(1)

    fun yForPrice(p: Double): Float {
        if (!p.isFinite() || !scaleCache.adjustedSpan.isFinite() || scaleCache.adjustedSpan <= 0.0) {
            return topPad
        }
        val ratio = ((p - scaleCache.minPrice) / scaleCache.adjustedSpan).toFloat().coerceIn(0f, 1f)
        return topPad + pricePaneHeight * (1f - ratio)
    }

    // 1. Subtle Vertical Time Gridlines (aligned with time-axis intervals)
    for (col in 1..3) {
        val gx = plotWidth * (col / 4f)
        drawLine(
            color = TerminalSurfaceHigh.copy(alpha = 0.55f),
            start = Offset(gx, topPad),
            end = Offset(gx, size.height - bottomPad),
            strokeWidth = 1f,
            pathEffect = DASH_GRID
        )
    }

    // 2. Horizontal Dotted Price Gridlines + Y-axis Price Labels
    for (step in 0..4) {
        val frac = step / 4f
        val y = topPad + pricePaneHeight * frac
        drawLine(
            color = TerminalSurfaceHigh.copy(alpha = 0.85f),
            start = Offset(0f, y),
            end = Offset(plotWidth, y),
            strokeWidth = 1.0f,
            pathEffect = DASH_GRID
        )
        gridLayouts.getOrNull(step)?.let { measured ->
            drawText(
                textLayoutResult = measured,
                topLeft = Offset(axisX, (y - measured.size.height / 2f).coerceIn(2f, size.height - measured.size.height))
            )
        }
    }

    // 3. R:R Trade Zone Shading (when Trade Plan active)
    val planLevels = scaleCache.planLevels
    if (config.showTradePlan && planLevels != null) {
        val zoneStartX = plotWidth * 0.58f
        val zoneW = plotWidth - zoneStartX
        val yEntry = yForPrice(planLevels.entry)
        val yTp = yForPrice(planLevels.takeProfit2 ?: planLevels.takeProfit1)
        val ySl = yForPrice(planLevels.stopLoss)

        val tpTop = min(yEntry, yTp)
        val tpH = abs(yEntry - yTp)
        if (tpH > 2f) {
            drawRect(
                color = BullEmerald.copy(alpha = 0.065f),
                topLeft = Offset(zoneStartX, tpTop),
                size = Size(zoneW, tpH)
            )
        }
        val slTop = min(yEntry, ySl)
        val slH = abs(ySl - yEntry)
        if (slH > 2f) {
            drawRect(
                color = BearCrimson.copy(alpha = 0.065f),
                topLeft = Offset(zoneStartX, slTop),
                size = Size(zoneW, slH)
            )
        }
    }

    // 4. Support / Resistance Levels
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

    // 5. Bollinger Bands (Shaded envelope + Basis dotted line + Upper/Lower edges)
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
        drawIndicatorLine(reusablePath, analysis.indicators.bbUpper, startIndex, endIndex, plotWidth, InfoCyan.copy(alpha = 0.45f), 1.3f, ::yForPrice)
        drawIndicatorLine(reusablePath, analysis.indicators.bbLower, startIndex, endIndex, plotWidth, InfoCyan.copy(alpha = 0.45f), 1.3f, ::yForPrice)
        drawIndicatorLine(reusablePath, analysis.indicators.bbMiddle, startIndex, endIndex, plotWidth, TextSecondary.copy(alpha = 0.4f), 1.1f, ::yForPrice)
    }

    // 6. Volume Bars with Spike Highlighting (>= 1.5x SMA20)
    if (config.showVolume) {
        val barWidth = (stepX * 0.65f).coerceAtLeast(2f)
        for (idx in visible.indices) {
            val candle = visible[idx]
            val volSma = analysis.indicators.volumeSma20.getOrNull(startIndex + idx)
            val isSpike = volSma != null && volSma > 0.0 && candle.volume >= volSma * 1.45
            val cx = idx * stepX + stepX / 2f
            val h = ((candle.volume / scaleCache.maxVolume).toFloat() * volPaneHeight).coerceAtLeast(2f)
            val alpha = if (isSpike) 0.68f else 0.30f
            val color = if (candle.isBullish) BullEmerald.copy(alpha = alpha) else BearCrimson.copy(alpha = alpha)
            drawRoundRect(
                color = color,
                topLeft = Offset(cx - barWidth / 2f, volPaneTop + volPaneHeight - h),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(1.5f, 1.5f)
            )
        }
    }

    // 7. Primary Price Series (Candlesticks OR Glowing Area Line)
    if (displayMode == ChartDisplayMode.CANDLES) {
        val bodyWidth = (stepX * 0.62f).coerceIn(2f, 14f)
        val wickWidth = (bodyWidth * 0.22f).coerceIn(1.2f, 2.4f)
        for (idx in visible.indices) {
            val candle = visible[idx]
            val cx = idx * stepX + stepX / 2f
            val candleColor = if (candle.isBullish) BullEmerald else BearCrimson

            val yHigh = yForPrice(candle.high)
            val yLow = yForPrice(candle.low)
            val yOpen = yForPrice(candle.open)
            val yClose = yForPrice(candle.close)

            drawLine(
                color = candleColor.copy(alpha = 0.88f),
                start = Offset(cx, yHigh),
                end = Offset(cx, yLow),
                strokeWidth = wickWidth
            )

            val bodyTop = min(yOpen, yClose)
            val bodyHeight = max(abs(yClose - yOpen), 2f)
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(candleColor, candleColor.copy(alpha = 0.78f)),
                    startY = bodyTop,
                    endY = bodyTop + bodyHeight
                ),
                topLeft = Offset(cx - bodyWidth / 2f, bodyTop),
                size = Size(bodyWidth, bodyHeight),
                cornerRadius = CornerRadius(2f, 2f)
            )
        }
    } else {
        val isNetUp = visible.last().close >= visible.first().open
        val lineColor = if (isNetUp) BullEmerald else BearCrimson
        reusablePath.reset()
        fillPath.reset()
        visible.forEachIndexed { idx, candle ->
            val cx = idx * stepX + stepX / 2f
            val cy = yForPrice(candle.close)
            if (idx == 0) {
                reusablePath.moveTo(cx, cy)
                fillPath.moveTo(cx, topPad + pricePaneHeight)
                fillPath.lineTo(cx, cy)
            } else {
                reusablePath.lineTo(cx, cy)
                fillPath.lineTo(cx, cy)
            }
        }
        val lastX = visible.lastIndex * stepX + stepX / 2f
        val lastCy = yForPrice(visible.last().close)
        fillPath.lineTo(lastX, topPad + pricePaneHeight)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(lineColor.copy(alpha = 0.30f), Color.Transparent),
                startY = topPad,
                endY = topPad + pricePaneHeight
            )
        )
        drawPath(
            path = reusablePath,
            color = lineColor,
            style = Stroke(width = 2.6f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawCircle(color = lineColor.copy(alpha = 0.25f), radius = 9f, center = Offset(lastX, lastCy))
        drawCircle(color = lineColor, radius = 4.5f, center = Offset(lastX, lastCy))
    }

    // 8. EMA Overlays (EMA9 gold, EMA21 cyan, EMA50 violet)
    if (config.showEma) {
        drawIndicatorLine(reusablePath, analysis.indicators.ema50, startIndex, endIndex, plotWidth, VioletSignal.copy(alpha = 0.90f), 1.9f, ::yForPrice)
        drawIndicatorLine(reusablePath, analysis.indicators.ema21, startIndex, endIndex, plotWidth, InfoCyan.copy(alpha = 0.92f), 2.0f, ::yForPrice)
        drawIndicatorLine(reusablePath, analysis.indicators.ema9, startIndex, endIndex, plotWidth, BinanceGold.copy(alpha = 0.96f), 2.3f, ::yForPrice)
    }

    // 9. Visible Session High & Low Callouts
    if (visible.size >= 8) {
        val hx = (scaleCache.highLocalIndex * stepX + stepX / 2f)
            .coerceIn(6f, (plotWidth - highExtremumLayout.size.width - 6f).coerceAtLeast(6f))
        val hy = (yForPrice(scaleCache.highPrice) - highExtremumLayout.size.height - 2f)
            .coerceIn(2f, pricePaneHeight - highExtremumLayout.size.height)
        drawText(textLayoutResult = highExtremumLayout, topLeft = Offset(hx, hy))

        val lx = (scaleCache.lowLocalIndex * stepX + stepX / 2f)
            .coerceIn(6f, (plotWidth - lowExtremumLayout.size.width - 6f).coerceAtLeast(6f))
        val ly = (yForPrice(scaleCache.lowPrice) + 2f)
            .coerceIn(topPad, (pricePaneHeight - lowExtremumLayout.size.height).coerceAtLeast(topPad))
        drawText(textLayoutResult = lowExtremumLayout, topLeft = Offset(lx, ly))
    }

    // 10. Live Price Dotted Ray + Right-Side Price Pill + Candle Close Countdown
    if (panOffset == 0) {
        val lastColor = if (analysis.ticker.priceChangePercent24h >= 0) BullEmerald else BearCrimson
        val lastY = yForPrice(analysis.ticker.lastPrice).coerceIn(10f, pricePaneHeight - 10f)
        drawLine(
            color = lastColor.copy(alpha = 0.55f),
            start = Offset(0f, lastY),
            end = Offset(plotWidth, lastY),
            strokeWidth = 1.1f,
            pathEffect = DASH_CROSSHAIR
        )

        val tagH = lastPriceTagLayout.size.height + 6f
        val tagW = (size.width - axisX + 2f).coerceAtLeast(lastPriceTagLayout.size.width + 8f)
        val tagTopY = (lastY - tagH / 2f).coerceIn(2f, pricePaneHeight - tagH - (countdownTagLayout?.size?.height?.plus(8f) ?: 0f))
        drawRoundRect(
            color = lastColor,
            topLeft = Offset(axisX - 3f, tagTopY),
            size = Size(tagW, tagH),
            cornerRadius = CornerRadius(4f, 4f)
        )
        drawText(
            textLayoutResult = lastPriceTagLayout,
            topLeft = Offset(axisX + 2f, tagTopY + 3f)
        )

        countdownTagLayout?.let { cLayout ->
            val cTop = tagTopY + tagH + 1f
            val cH = cLayout.size.height + 4f
            drawRoundRect(
                color = TerminalSurfaceHigh,
                topLeft = Offset(axisX - 3f, cTop),
                size = Size(tagW, cH),
                cornerRadius = CornerRadius(3f, 3f)
            )
            drawText(
                textLayoutResult = cLayout,
                topLeft = Offset(axisX + 2f, cTop + 2f)
            )
        }
    }

    // 11. De-overlapped Dashed Entry / SL / TP1 / TP2 Pills
    if (config.showTradePlan && planLevels != null && planTagLayouts.size >= 3) {
        val rawLevels = buildList {
            add(Triple(yForPrice(planLevels.entry), BinanceGold, planTagLayouts[0]))
            add(Triple(yForPrice(planLevels.stopLoss), BearCrimson, planTagLayouts[1]))
            add(Triple(yForPrice(planLevels.takeProfit1), BullEmerald, planTagLayouts[2]))
            if (planLevels.takeProfit2 != null && planTagLayouts.size >= 4) {
                add(Triple(yForPrice(planLevels.takeProfit2), BullEmerald, planTagLayouts[3]))
            }
        }.sortedBy { it.first }

        val adjustedTagYs = FloatArray(rawLevels.size)
        val minSpacing = 20f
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
                strokeWidth = 1.5f,
                pathEffect = DASH_PLAN
            )
            val tagY = adjustedTagYs[i]
            val badgeH = layout.size.height + 6f
            val badgeW = layout.size.width + 12f
            drawRoundRect(
                color = ObsidianBg.copy(alpha = 0.94f),
                topLeft = Offset(6f, tagY - badgeH / 2f),
                size = Size(badgeW, badgeH),
                cornerRadius = CornerRadius(6f, 6f)
            )
            drawRoundRect(
                color = color.copy(alpha = 0.85f),
                topLeft = Offset(6f, tagY - badgeH / 2f),
                size = Size(badgeW, badgeH),
                cornerRadius = CornerRadius(6f, 6f),
                style = Stroke(width = 1.3f)
            )
            drawText(
                textLayoutResult = layout,
                topLeft = Offset(12f, tagY - layout.size.height / 2f)
            )
        }
    }

    // 12. Elliott Wave Structure Overlay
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

    bundle.pivotNodes.forEach { node ->
        if (node.globalIndex !in startIndex until endIndex) return@forEach
        val cx = xForGlobal(node.globalIndex).coerceIn(11f, (plotWidth - 11f).coerceAtLeast(11f))
        val anchorY = yForPrice(node.price)
        val offsetY = if (node.isHigh) anchorY - 15f else anchorY + 15f
        val cy = offsetY.coerceIn(topPad + 11f, (pricePaneHeight - 11f).coerceAtLeast(topPad + 11f))
        val radius = 10.5f

        drawCircle(color = ObsidianBg, radius = radius, center = Offset(cx, cy))
        if (node.isConfirmed) {
            drawCircle(color = bundle.baseColor.copy(alpha = 0.24f), radius = radius, center = Offset(cx, cy))
            drawCircle(color = bundle.baseColor, radius = radius, center = Offset(cx, cy), style = Stroke(width = 1.6f))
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
            color = InfoCyan.copy(alpha = 0.065f)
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
    reusablePath: Path,
    areaPath: Path
) {
    val plotWidth = size.width * 0.88f
    val axisX = plotWidth + 8f
    val topPad = 8f
    val height = size.height - 16f

    fun yForRsi(v: Double): Float {
        val clamped = v.coerceIn(0.0, 100.0)
        return topPad + height * (1f - (clamped / 100.0).toFloat())
    }

    val y70 = yForRsi(70.0)
    val y30 = yForRsi(30.0)
    val y50 = yForRsi(50.0)

    // Overbought / Oversold translucent zones
    drawRect(
        color = BearCrimson.copy(alpha = 0.06f),
        topLeft = Offset(0f, topPad),
        size = Size(plotWidth, (y70 - topPad).coerceAtLeast(1f))
    )
    drawRect(
        color = BullEmerald.copy(alpha = 0.06f),
        topLeft = Offset(0f, y30),
        size = Size(plotWidth, (topPad + height - y30).coerceAtLeast(1f))
    )

    drawLine(BearCrimson.copy(alpha = 0.38f), Offset(0f, y70), Offset(plotWidth, y70), 1.1f, pathEffect = DASH_RSI)
    drawText(label70, topLeft = Offset(axisX, y70 - label70.size.height / 2f))

    drawLine(TerminalSurfaceHigh, Offset(0f, y50), Offset(plotWidth, y50), 1f, pathEffect = DASH_GRID)

    drawLine(BullEmerald.copy(alpha = 0.38f), Offset(0f, y30), Offset(plotWidth, y30), 1.1f, pathEffect = DASH_RSI)
    drawText(label30, topLeft = Offset(axisX, y30 - label30.size.height / 2f))

    // Gradient area fill beneath RSI curve
    if (sliceCount > 1) {
        val stepX = plotWidth / sliceCount
        areaPath.reset()
        var started = false
        var firstX = 0f
        var lastX = 0f
        for (local in 0 until sliceCount) {
            val v = rsiSeries.getOrNull(startIndex + local) ?: continue
            val x = local * stepX + stepX / 2f
            val y = yForRsi(v)
            if (!started) {
                firstX = x
                areaPath.moveTo(x, topPad + height)
                areaPath.lineTo(x, y)
                started = true
            } else {
                areaPath.lineTo(x, y)
            }
            lastX = x
        }
        if (started && lastX > firstX) {
            areaPath.lineTo(lastX, topPad + height)
            areaPath.close()
            drawPath(
                path = areaPath,
                brush = Brush.verticalGradient(
                    colors = listOf(VioletSignal.copy(alpha = 0.22f), Color.Transparent),
                    startY = topPad,
                    endY = topPad + height
                )
            )
        }
    }

    drawIndicatorLine(
        path = reusablePath,
        series = rsiSeries,
        startIndex = startIndex,
        endIndex = startIndex + sliceCount,
        plotWidth = plotWidth,
        color = VioletSignal,
        strokeWidth = 2.4f,
        yForValue = ::yForRsi
    )

    val lastLocal = (sliceCount - 1).coerceAtLeast(0)
    val lastVal = rsiSeries.getOrNull(startIndex + lastLocal)
    if (lastVal != null && sliceCount > 0) {
        val stepX = plotWidth / sliceCount
        val cx = lastLocal * stepX + stepX / 2f
        val cy = yForRsi(lastVal)
        drawCircle(color = VioletSignal.copy(alpha = 0.28f), radius = 8f, center = Offset(cx, cy))
        drawCircle(color = VioletSignal, radius = 4.2f, center = Offset(cx, cy))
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
    val topPad = 8f
    val height = size.height - 16f

    fun yForVal(v: Double): Float {
        val norm = ((v / maxAbs).coerceIn(-1.0, 1.0) + 1.0) / 2.0
        return topPad + height * (1f - norm.toFloat())
    }

    val zeroY = yForVal(0.0)
    drawLine(TerminalHighlightBorder, Offset(0f, zeroY), Offset(plotWidth, zeroY), 1.1f)
    drawText(zeroLabel, topLeft = Offset(axisX, zeroY - zeroLabel.size.height / 2f))

    val stepX = plotWidth / sliceCount.coerceAtLeast(1)
    val barW = (stepX * 0.62f).coerceAtLeast(2f)
    for (local in 0 until sliceCount) {
        val hVal = histLine.getOrNull(startIndex + local) ?: continue
        val prevVal = if (local > 0) histLine.getOrNull(startIndex + local - 1) else null
        val expanding = prevVal != null && abs(hVal) >= abs(prevVal)
        val cx = local * stepX + stepX / 2f
        val yH = yForVal(hVal)
        val barTop = min(zeroY, yH)
        val barHeight = max(abs(yH - zeroY), 1.5f)
        val alpha = if (expanding) 0.82f else 0.42f
        drawRoundRect(
            color = if (hVal >= 0) BullEmerald.copy(alpha = alpha) else BearCrimson.copy(alpha = alpha),
            topLeft = Offset(cx - barW / 2f, barTop),
            size = Size(barW, barHeight),
            cornerRadius = CornerRadius(1.2f, 1.2f)
        )
    }

    drawIndicatorLine(reusablePath, macdLine, startIndex, endIndex, plotWidth, InfoCyan, 2.2f, ::yForVal)
    drawIndicatorLine(reusablePath, signalLine, startIndex, endIndex, plotWidth, BinanceGold, 2.1f, ::yForVal)
}
