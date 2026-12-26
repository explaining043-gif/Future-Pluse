package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.model.PerpContractInfo
import com.example.model.SignalDirection
import com.example.ui.theme.BadgeShape
import com.example.ui.theme.BearCrimson
import com.example.ui.theme.BearCrimsonContainer
import com.example.ui.theme.BinanceGold
import com.example.ui.theme.BinanceGoldContainer
import com.example.ui.theme.BullEmerald
import com.example.ui.theme.BullEmeraldContainer
import com.example.ui.theme.ButtonShape
import com.example.ui.theme.CardShape
import com.example.ui.theme.DeepNavyCanvas
import com.example.ui.theme.InfoCyan
import com.example.ui.theme.InfoCyanContainer
import com.example.ui.theme.MonoCaption
import com.example.ui.theme.MonoMetric
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.OrangeEma
import com.example.ui.theme.PillShape
import com.example.ui.theme.SegControlShape
import com.example.ui.theme.SegItemShape
import com.example.ui.theme.TerminalBorder
import com.example.ui.theme.TerminalSurface
import com.example.ui.theme.TerminalSurfaceHigh
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import com.example.ui.theme.TileShape
import com.example.ui.theme.VioletSignal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val candleDateFormat = ThreadLocal.withInitial {
    SimpleDateFormat("MM/dd HH:mm", Locale.US)
}

private val clockTimeFormat = ThreadLocal.withInitial {
    SimpleDateFormat("hh:mm a", Locale.US)
}

fun formatPrice(price: Double): String {
    if (price <= 0.0) return "0.00"
    return when {
        price >= 10000.0 -> String.format(Locale.US, "%,.2f", price)
        price >= 100.0 -> String.format(Locale.US, "%,.2f", price)
        price >= 10.0 -> String.format(Locale.US, "%.3f", price)
        price >= 1.0 -> String.format(Locale.US, "%.4f", price)
        price >= 0.01 -> String.format(Locale.US, "%.5f", price)
        else -> String.format(Locale.US, "%.7f", price)
    }
}

fun formatCompactUsd(amount: Double): String {
    val absVal = abs(amount)
    return when {
        absVal >= 1_000_000_000.0 -> String.format(Locale.US, "$%.2fB", amount / 1_000_000_000.0)
        absVal >= 1_000_000.0 -> String.format(Locale.US, "$%.2fM", amount / 1_000_000.0)
        absVal >= 1_000.0 -> String.format(Locale.US, "$%.1fK", amount / 1_000.0)
        else -> String.format(Locale.US, "$%.2f", amount)
    }
}

fun formatCandleTime(millis: Long): String {
    return candleDateFormat.get()?.format(Date(millis)) ?: ""
}

fun formatClockTime(millis: Long): String {
    return clockTimeFormat.get()?.format(Date(millis)) ?: ""
}

fun splitPerpSymbol(symbol: String): Pair<String, String> {
    return when {
        symbol.endsWith("USDT") -> symbol.removeSuffix("USDT") to "USDT"
        symbol.endsWith("USDC") -> symbol.removeSuffix("USDC") to "USDC"
        else -> symbol to "PERP"
    }
}

private val NUMERIC_PREFIX_REGEX = Regex("^(1000000|100000|10000|1000)")

private val COIN_BADGE_COLORS = listOf(
    BinanceGold,
    InfoCyan,
    BullEmerald,
    VioletSignal,
    OrangeEma
)

fun extractBaseCoinSymbol(pairSymbol: String): String =
    com.example.notifications.FuturesCoinLogoMapper.extractBaseCoinSymbol(pairSymbol)

fun buildCryptoIconFallbackUrls(pairSymbol: String): List<String> =
    com.example.notifications.FuturesCoinLogoMapper.buildCryptoIconFallbackUrls(pairSymbol)

@Composable
fun CoinLogo(
    symbol: String,
    size: Dp = 24.dp,
    modifier: Modifier = Modifier
) {
    val baseUpper = remember(symbol) { extractBaseCoinSymbol(symbol) }
    val fallbackUrls = remember(baseUpper, symbol) { buildCryptoIconFallbackUrls(symbol) }
    var attemptIndex by remember(baseUpper) { mutableIntStateOf(0) }
    val context = LocalContext.current

    if (attemptIndex < fallbackUrls.size) {
        val currentUrl = fallbackUrls[attemptIndex]
        val imageRequest = remember(currentUrl, context) {
            ImageRequest.Builder(context)
                .data(currentUrl)
                .crossfade(true)
                .build()
        }

        AsyncImage(
            model = imageRequest,
            contentDescription = "${baseUpper.ifBlank { "Crypto" }} logo",
            contentScale = ContentScale.Fit,
            onError = {
                if (attemptIndex < fallbackUrls.size) {
                    attemptIndex += 1
                }
            },
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(Color.Transparent)
        )
    } else {
        val badgeText = remember(baseUpper) {
            baseUpper.take(3).ifBlank { "?" }
        }
        val fontSize = when {
            badgeText.length <= 2 -> 9.sp
            else -> 7.5.sp
        }

        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(TerminalSurfaceHigh)
                .border(0.75.dp, TerminalBorder, CircleShape)
        ) {
            Text(
                text = badgeText,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = fontSize,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.2).sp
                ),
                color = TextSecondary,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

fun signalColors(direction: SignalDirection): Pair<Color, Color> = when (direction) {
    SignalDirection.STRONG_LONG, SignalDirection.LONG -> BullEmerald to BullEmeraldContainer
    SignalDirection.STRONG_SHORT, SignalDirection.SHORT -> BearCrimson to BearCrimsonContainer
    SignalDirection.NEUTRAL -> BinanceGold to BinanceGoldContainer
}

@Composable
fun V2Badge(
    text: String,
    fgColor: Color,
    bgColor: Color = fgColor.copy(alpha = 0.12f),
    borderColor: Color = fgColor.copy(alpha = 0.32f),
    shape: Shape = BadgeShape,
    modifier: Modifier = Modifier
) {
    Surface(
        color = bgColor,
        border = BorderStroke(1.dp, borderColor),
        shape = shape,
        modifier = modifier
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp,
                letterSpacing = 0.3.sp
            ),
            color = fgColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.5.dp)
        )
    }
}

@Composable
fun SignalBadge(
    direction: SignalDirection,
    compact: Boolean = false,
    filled: Boolean = true,
    modifier: Modifier = Modifier
) {
    val (fg, _) = signalColors(direction)
    V2Badge(
        text = direction.label,
        fgColor = fg,
        bgColor = fg.copy(alpha = if (filled) 0.14f else 0.08f),
        borderColor = fg.copy(alpha = 0.42f),
        shape = if (compact) PillShape else BadgeShape,
        modifier = modifier
    )
}

@Composable
fun V2SegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    activeColor: Color = BinanceGold,
    testTagPrefix: String? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = SegControlShape,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            options.forEachIndexed { idx, label ->
                val selected = idx == selectedIndex
                val bgColor by animateColorAsState(
                    targetValue = if (selected) TerminalSurfaceHigh else Color.Transparent,
                    animationSpec = tween(180),
                    label = "segBg"
                )
                val borderColor by animateColorAsState(
                    targetValue = if (selected) activeColor.copy(alpha = 0.55f) else Color.Transparent,
                    animationSpec = tween(180),
                    label = "segBorder"
                )
                val labelColor by animateColorAsState(
                    targetValue = if (selected) activeColor else TextSecondary,
                    animationSpec = tween(180),
                    label = "segText"
                )
                Surface(
                    color = bgColor,
                    border = if (selected) BorderStroke(1.dp, borderColor) else null,
                    shape = SegItemShape,
                    modifier = Modifier
                        .weight(1f)
                        .minimumInteractiveComponentSize()
                        .clip(SegItemShape)
                        .clickable { onSelect(idx) }
                        .then(
                            if (testTagPrefix != null) Modifier.testTag("${testTagPrefix}_$idx")
                            else Modifier
                        )
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .then(
                                if (selected) {
                                    Modifier.background(
                                        Brush.verticalGradient(
                                            listOf(
                                                activeColor.copy(alpha = 0.14f),
                                                Color.Transparent
                                            )
                                        )
                                    )
                                } else Modifier
                            )
                            .padding(horizontal = 8.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                fontSize = 12.sp
                            ),
                            color = labelColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun V2Switch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    useGreen: Boolean = true,
    contentDescription: String? = null,
    modifier: Modifier = Modifier
) {
    val activeTrack = if (useGreen) BullEmerald else BinanceGold
    val trackColor by animateColorAsState(
        targetValue = if (checked) activeTrack else TerminalSurfaceHigh,
        animationSpec = tween(140),
        label = "v2SwitchTrack"
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) activeTrack else TextMuted,
        animationSpec = tween(140),
        label = "v2SwitchBorder"
    )
    val thumbColor by animateColorAsState(
        targetValue = when {
            checked && useGreen -> Color(0xFF04241A)
            checked -> Color(0xFF141414)
            else -> TextSecondary
        },
        animationSpec = tween(140),
        label = "v2SwitchThumb"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 22.dp else 5.dp,
        animationSpec = tween(140),
        label = "v2SwitchOffset"
    )
    val thumbSize by animateDpAsState(
        targetValue = if (checked) 18.dp else 14.dp,
        animationSpec = tween(140),
        label = "v2SwitchSize"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(PillShape)
            .clickable { onCheckedChange(!checked) }
    ) {
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .width(46.dp)
                .height(28.dp)
                .clip(PillShape)
                .background(trackColor)
                .border(2.dp, borderColor, PillShape)
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(thumbSize)
                    .clip(CircleShape)
                    .background(thumbColor)
            )
        }
    }
}

@Composable
fun V2GoldSlider(
    label: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary
            )
            Text(
                text = valueText,
                style = MonoMetric.copy(fontWeight = FontWeight.Bold),
                color = BinanceGold
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = BinanceGold,
                activeTrackColor = BinanceGold,
                inactiveTrackColor = TerminalSurfaceHigh
            )
        )
    }
}

@Composable
fun V2RecessedTile(
    label: String,
    value: String,
    valueColor: Color = TextPrimary,
    modifier: Modifier = Modifier
) {
    Surface(
        color = DeepNavyCanvas,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = TileShape,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .background(
                    Brush.verticalGradient(
                        listOf(
                            TerminalSurfaceHigh.copy(alpha = 0.42f),
                            ObsidianBg.copy(alpha = 0.35f)
                        )
                    )
                )
                .padding(horizontal = 11.dp, vertical = 9.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.4.sp
                ),
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(3.dp))
            Text(
                text = value,
                style = MonoMetric.copy(fontWeight = FontWeight.Bold),
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun V2StatGrid(
    items: List<Triple<String, String, Color>>,
    modifier: Modifier = Modifier
) {
    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = TileShape,
        modifier = modifier.fillMaxWidth()
    ) {
        Column {
            val rows = items.chunked(2)
            rows.forEachIndexed { rowIdx, rowItems ->
                Row(modifier = Modifier.fillMaxWidth()) {
                    rowItems.forEachIndexed { colIdx, (label, value, color) ->
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = TextSecondary
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            Text(
                                text = value,
                                style = MonoMetric.copy(fontWeight = FontWeight.SemiBold),
                                color = color
                            )
                        }
                        if (colIdx == 0 && rowItems.size == 2) {
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .height(52.dp)
                                    .background(TerminalBorder.copy(alpha = 0.65f))
                            )
                        }
                    }
                }
                if (rowIdx < rows.lastIndex) {
                    HorizontalDivider(color = TerminalBorder.copy(alpha = 0.65f), thickness = 1.dp)
                }
            }
        }
    }
}

@Composable
fun V2SheetTopBar(
    title: String,
    subtitle: String? = null,
    onDismiss: () -> Unit,
    trailingExtra: (@Composable () -> Unit)? = null
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 2.dp, bottom = 10.dp)
                .width(38.dp)
                .height(4.dp)
                .clip(CircleShape)
                .background(Color(0xFF3A424E))
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = TextPrimary
                )
                if (subtitle != null) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                trailingExtra?.invoke()
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(ButtonShape)
                        .clickable { onDismiss() }
                ) {
                    Surface(
                        color = TerminalSurfaceHigh,
                        border = BorderStroke(1.dp, TerminalBorder),
                        shape = ButtonShape,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close sheet",
                                tint = TextPrimary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ConfluenceMeter(
    score: Int,
    confidencePct: Int,
    direction: SignalDirection,
    showHeader: Boolean = true,
    modifier: Modifier = Modifier
) {
    val (accent, _) = signalColors(direction)
    val targetFraction = (confidencePct / 100f).coerceIn(0.05f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = 320),
        label = "confidenceProgress"
    )

    val barBrush = remember(direction) {
        when (direction) {
            SignalDirection.STRONG_LONG, SignalDirection.LONG ->
                Brush.horizontalGradient(listOf(BullEmerald, BullEmerald))
            SignalDirection.STRONG_SHORT, SignalDirection.SHORT ->
                Brush.horizontalGradient(listOf(BearCrimson, BearCrimson))
            SignalDirection.NEUTRAL ->
                Brush.horizontalGradient(listOf(BinanceGold, BinanceGold))
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        if (showHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Confluence Score: ${if (score >= 0) "+$score" else "$score"} / 100",
                    style = MonoCaption,
                    color = TextSecondary
                )
                Text(
                    text = "$confidencePct% Confidence",
                    style = MonoMetric,
                    color = accent
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(CircleShape)
                .background(TerminalSurfaceHigh)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(barBrush)
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PairPickerSheet(
    title: String,
    availableContracts: List<PerpContractInfo>,
    selectedOrWatchlistPairs: Set<String>,
    isAddMode: Boolean,
    onSelectPair: (String) -> Unit,
    onAddAllPerps: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by remember { mutableStateOf("") }

    val filtered = remember(query, availableContracts) {
        val clean = query.trim().uppercase()
        if (clean.isEmpty()) availableContracts
        else availableContracts.filter {
            it.symbol.contains(clean) || it.baseAsset.contains(clean)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        containerColor = ObsidianBg,
        contentColor = TextPrimary
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .padding(bottom = 24.dp)
        ) {
            V2SheetTopBar(
                title = title,
                subtitle = "${filtered.size} of ${availableContracts.size} Binance USDT-M Perpetuals",
                onDismiss = onDismiss,
                trailingExtra = if (isAddMode && onAddAllPerps != null && availableContracts.isNotEmpty()) {
                    {
                        Surface(
                            color = BinanceGold,
                            shape = ButtonShape,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .clip(ButtonShape)
                                .clickable {
                                    onAddAllPerps()
                                    onDismiss()
                                }
                                .testTag("add_all_perps_button")
                        ) {
                            Text(
                                text = "Scan All (${availableContracts.size})",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = Color(0xFF141100),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                            )
                        }
                    }
                } else null
            )

            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                placeholder = {
                    Text(
                        text = "Search any Binance perp (BTC, 1000PEPE, WIF...)",
                        color = TextMuted
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Search pairs",
                        tint = TextSecondary
                    )
                },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = BinanceGold,
                    unfocusedBorderColor = TerminalBorder,
                    focusedContainerColor = TerminalSurfaceHigh,
                    unfocusedContainerColor = TerminalSurfaceHigh,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = BinanceGold
                ),
                shape = TileShape,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("pair_search_input")
            )
            Spacer(modifier = Modifier.height(12.dp))
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
            ) {
                items(
                    items = filtered,
                    key = { it.symbol },
                    contentType = { "perp_contract_row" }
                ) { contract ->
                    val isSelected = contract.symbol in selectedOrWatchlistPairs
                    val isUp = contract.priceChangePercent24h >= 0.0
                    Surface(
                        color = if (isSelected) TerminalSurfaceHigh else TerminalSurface,
                        border = BorderStroke(
                            1.dp,
                            if (isSelected) BinanceGold.copy(alpha = 0.55f) else TerminalBorder
                        ),
                        shape = CardShape,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CardShape)
                            .clickable {
                                onSelectPair(contract.symbol)
                                if (!isAddMode) onDismiss()
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CoinLogo(
                                    symbol = contract.symbol,
                                    size = 24.dp
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = contract.baseAsset,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = TextPrimary
                                        )
                                    Surface(
                                        color = TerminalSurfaceHigh,
                                        border = BorderStroke(1.dp, TerminalBorder),
                                        shape = BadgeShape,
                                        modifier = Modifier.padding(start = 6.dp)
                                    ) {
                                        Text(
                                            text = "${contract.quoteAsset} PERP",
                                            style = MonoCaption.copy(fontWeight = FontWeight.Bold),
                                            color = TextSecondary,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                if (contract.quoteVolume24h > 0.0) {
                                    Spacer(modifier = Modifier.height(3.dp))
                                        Text(
                                            text = buildString {
                                                append("Vol ${formatCompactUsd(contract.quoteVolume24h)}")
                                                contract.fundingRate?.let { fr ->
                                                    append("  •  FR ${String.format(Locale.US, "%.4f", fr * 100)}%")
                                                }
                                            },
                                            style = MonoCaption,
                                            color = TextMuted
                                        )
                                    }
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (contract.lastPrice > 0.0) {
                                    Column(horizontalAlignment = Alignment.End) {
                                        Text(
                                            text = formatPrice(contract.lastPrice),
                                            style = MonoMetric,
                                            color = TextPrimary
                                        )
                                        Text(
                                            text = "${if (isUp) "+" else ""}${String.format(Locale.US, "%.2f", contract.priceChangePercent24h)}%",
                                            style = MonoCaption,
                                            color = if (isUp) BullEmerald else BearCrimson
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(12.dp))
                                }

                                Surface(
                                    color = when {
                                        isSelected -> BullEmeraldContainer
                                        isAddMode -> BinanceGoldContainer
                                        else -> InfoCyanContainer
                                    },
                                    shape = CircleShape,
                                    modifier = Modifier.size(32.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        when {
                                            isSelected -> Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = "Active",
                                                tint = BullEmerald,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            isAddMode -> Icon(
                                                imageVector = Icons.Default.Add,
                                                contentDescription = "Add ${contract.symbol}",
                                                tint = BinanceGold,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            else -> Icon(
                                                imageVector = Icons.Default.TrendingUp,
                                                contentDescription = "Open ${contract.symbol}",
                                                tint = InfoCyan,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun V2LiveDot(
    color: Color = BullEmerald,
    active: Boolean = true,
    size: Dp = 7.dp,
    modifier: Modifier = Modifier
) {
    val pulseTransition = rememberInfiniteTransition(label = "v2LiveDot")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.28f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse
        ),
        label = "v2LiveDotAlpha"
    )
    Box(
        modifier = modifier
            .size(size)
            .alpha(if (active) pulseAlpha else 0.45f)
            .clip(CircleShape)
            .background(color)
    )
}

@Composable
fun V2GlassCard(
    accentColor: Color? = null,
    borderColor: Color = accentColor?.copy(alpha = 0.45f) ?: TerminalBorder,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, borderColor),
        shape = CardShape,
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            (accentColor ?: TextPrimary).copy(alpha = 0.085f),
                            DeepNavyCanvas.copy(alpha = 0.38f),
                            ObsidianBg.copy(alpha = 0.16f)
                        )
                    )
                )
        ) {
            if (accentColor != null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    Color.Transparent,
                                    accentColor.copy(alpha = 0.72f),
                                    Color.Transparent
                                )
                            )
                        )
                )
            }
            content()
        }
    }
}

@Composable
fun V2RangeBar(
    lowLabel: String,
    highLabel: String,
    progress: Float,
    accentColor: Color = BullEmerald,
    modifier: Modifier = Modifier
) {
    val clamped = progress.coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = clamped,
        animationSpec = tween(durationMillis = 360),
        label = "rangeBarProgress"
    )
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = lowLabel,
                style = MonoCaption.copy(fontSize = 10.sp),
                color = TextMuted
            )
            Text(
                text = "${(clamped * 100).toInt()}% of 24h range",
                style = MonoCaption.copy(fontSize = 10.sp, fontWeight = FontWeight.Bold),
                color = accentColor
            )
            Text(
                text = highLabel,
                style = MonoCaption.copy(fontSize = 10.sp),
                color = TextMuted
            )
        }
        Spacer(modifier = Modifier.height(5.dp))
        Box(
            contentAlignment = Alignment.CenterStart,
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(TerminalSurfaceHigh)
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedProgress.coerceAtLeast(0.02f))
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.horizontalGradient(
                            listOf(accentColor.copy(alpha = 0.35f), accentColor)
                        )
                    )
            )
        }
    }
}

@Composable
fun V2SectionTitle(
    title: String,
    subtitle: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
            Text(
                text = title.uppercase(Locale.US),
                style = MonoCaption.copy(
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 0.8.sp
                ),
                color = TextSecondary
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = TextMuted
                )
            }
        }
        trailing?.invoke()
    }
}

@Composable
fun V2EmptyState(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentColor: Color = BinanceGold,
    actionLabel: String? = null,
    actionTestTag: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        color = TerminalSurface,
        border = BorderStroke(1.dp, TerminalBorder),
        shape = CardShape,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 28.dp)
        ) {
            Surface(
                color = accentColor.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, accentColor.copy(alpha = 0.35f)),
                shape = CircleShape,
                modifier = Modifier.size(52.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                color = TextPrimary,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                textAlign = TextAlign.Center
            )
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                Spacer(modifier = Modifier.height(16.dp))
                Surface(
                    color = accentColor,
                    shape = ButtonShape,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clip(ButtonShape)
                        .clickable { onAction() }
                        .then(if (actionTestTag != null) Modifier.testTag(actionTestTag) else Modifier)
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.ExtraBold),
                        color = Color(0xFF0A0D12),
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp)
                    )
                }
            }
        }
    }
}

