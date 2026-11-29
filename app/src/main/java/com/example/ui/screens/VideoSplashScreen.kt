package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import com.example.R
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay

/**
 * Process-scoped launch guard ensuring the animated intro plays at most once per cold app launch,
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

internal object SplashPlaybackContract {
    const val SAFETY_TIMEOUT_MS: Long = 14_000L

    fun rawIntroVideoUri(packageName: String): Uri =
        Uri.parse("android.resource://$packageName/${R.raw.futurespulse_intro}")
}

@OptIn(UnstableApi::class)
internal fun createIntroExoPlayer(context: Context): Player? = try {
    val videoUri = SplashPlaybackContract.rawIntroVideoUri(context.packageName)
    ExoPlayer.Builder(context.applicationContext)
        .setAudioAttributes(AudioAttributes.DEFAULT, /* handleAudioFocus = */ false)
        .setHandleAudioBecomingNoisy(false)
        .build()
        .apply {
            volume = 0f
            repeatMode = Player.REPEAT_MODE_OFF
            playWhenReady = true
            setMediaItem(MediaItem.fromUri(videoUri))
            prepare()
        }
} catch (_: Throwable) {
    null
}

@OptIn(UnstableApi::class)
@Composable
fun VideoSplashScreen(
    onSplashFinished: () -> Unit,
    modifier: Modifier = Modifier,
    playerFactory: (Context) -> Player? = ::createIntroExoPlayer
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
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

    // Consume hardware back press while splash is visible so the intro cannot be bypassed or exit mid-play.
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

    val exoPlayer = remember(context) {
        try {
            playerFactory(context)
        } catch (_: Throwable) {
            null
        }
    }

    // Immediate graceful fallback if player initialization failed, plus safety watchdog for stalled decoders.
    LaunchedEffect(exoPlayer) {
        if (exoPlayer == null) {
            finishOnce()
            return@LaunchedEffect
        }
        delay(SplashPlaybackContract.SAFETY_TIMEOUT_MS)
        finishOnce()
    }

    // Observe player completion/error events and release all ExoPlayer resources cleanly on exit.
    DisposableEffect(exoPlayer) {
        val player = exoPlayer
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    finishOnce()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                finishOnce()
            }
        }
        player?.addListener(listener)

        onDispose {
            if (player != null) {
                player.removeListener(listener)
                runCatching {
                    player.stop()
                    player.clearVideoSurface()
                    player.release()
                }
            }
        }
    }

    // Pause/resume safely with Activity lifecycle if the user backgrounds the app mid-intro.
    DisposableEffect(lifecycleOwner, exoPlayer) {
        val observer = LifecycleEventObserver { _, event ->
            val player = exoPlayer ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> {
                    runCatching { player.pause() }
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (!finishedGate.get() && player.playbackState != Player.STATE_ENDED) {
                        runCatching { player.play() }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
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
    ) {
        if (exoPlayer != null) {
            ContentFrame(
                player = exoPlayer,
                modifier = Modifier.fillMaxSize(),
                surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                contentScale = ContentScale.Crop,
                shutter = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black)
                    )
                }
            )
        }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
