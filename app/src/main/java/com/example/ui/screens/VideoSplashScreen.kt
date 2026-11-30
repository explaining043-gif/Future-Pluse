package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

/**
 * Process-scoped launch guard ensuring the splash screen displays at most once per cold app launch,
 * surviving configuration changes, Activity recreation, and Compose recompositions.
 */
object IntroSplashSessionGuard {
    @Volatile
    var hasCompletedThisLaunch: Boolean = false
        private set

    fun shouldShowIntro(): Boolean = !hasCompletedThisLaunch

    fun markCompleted() {
        hasCompletedThisLaunch = true
    }

    fun resetForTesting() {
        hasCompletedThisLaunch = false
    }
}

internal const val DEFAULT_SPLASH_DURATION_MS: Long = 1_000L

@Composable
fun VideoSplashScreen(
    onSplashFinished: () -> Unit,
    modifier: Modifier = Modifier,
    splashDurationMillis: Long = DEFAULT_SPLASH_DURATION_MS
) {
    val context = LocalContext.current
    val view = LocalView.current
    val currentOnFinished by rememberUpdatedState(onSplashFinished)
    val finishedGate = remember { AtomicBoolean(false) }

    val finishOnce = remember {
        {
            if (finishedGate.compareAndSet(false, true)) {
                IntroSplashSessionGuard.markCompleted()
                currentOnFinished()
            }
        }
    }

    // Consume hardware back press while splash is visible so the intro cannot be bypassed.
    BackHandler(enabled = true) {}

    val activity = remember(context) { context.findActivity() }

    // Lock to portrait and enter immersive sticky-transient fullscreen only for the duration of the splash.
    DisposableEffect(activity, view) {
        val previousOrientation = activity?.requestedOrientation
        if (activity != null && activity.requestedOrientation != ActivityInfo.SCREEN_ORIENTATION_PORTRAIT) {
            activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }

        val window = activity?.window
        val insetsController = if (window != null) {
            WindowCompat.getInsetsController(window, view)
        } else {
            null
        }
        val previousBehavior = insetsController?.systemBarsBehavior
        insetsController?.let { controller ->
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }

        onDispose {
            insetsController?.let { controller ->
                controller.show(WindowInsetsCompat.Type.systemBars())
                if (previousBehavior != null) {
                    controller.systemBarsBehavior = previousBehavior
                }
            }
            if (activity != null && previousOrientation != null) {
                activity.requestedOrientation = previousOrientation
            }
        }
    }

    LaunchedEffect(splashDurationMillis) {
        if (splashDurationMillis > 0L) {
            delay(splashDurationMillis)
        }
        finishOnce()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black)
            .clipToBounds()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
            .testTag("video_splash_screen")
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
