package com.example

import android.content.Context
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import com.example.ui.screens.IntroSplashSessionGuard
import com.example.ui.screens.SplashPlaybackContract
import com.example.ui.screens.VideoSplashScreen
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VideoSplashScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUp() {
        IntroSplashSessionGuard.resetForTesting()
    }

    @After
    fun tearDown() {
        IntroSplashSessionGuard.resetForTesting()
    }

    @Test
    fun `raw intro mp4 resource is bundled and readable`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = SplashPlaybackContract.rawIntroVideoUri(context.packageName)
        assertEquals("android.resource://${context.packageName}/${R.raw.futurespulse_intro}", uri.toString())

        context.resources.openRawResourceFd(R.raw.futurespulse_intro).use { afd ->
            assertTrue("Expected bundled MP4 to have non-empty length", afd.length > 100_000L)
        }
    }

    @Test
    fun `session guard blocks repeated intro during same launch`() {
        assertTrue(IntroSplashSessionGuard.shouldShowIntro())
        IntroSplashSessionGuard.markCompleted()
        assertFalse(IntroSplashSessionGuard.shouldShowIntro())
        IntroSplashSessionGuard.resetForTesting()
        assertTrue(IntroSplashSessionGuard.shouldShowIntro())
    }

    @Test
    fun `null player triggers immediate graceful fallback to dashboard`() {
        var finishedCount = 0

        composeRule.setContent {
            VideoSplashScreen(
                onSplashFinished = { finishedCount++ },
                playerFactory = { null }
            )
        }

        composeRule.waitForIdle()
        assertEquals(1, finishedCount)
        assertFalse(IntroSplashSessionGuard.shouldShowIntro())
    }

    @Test
    fun `player factory exception triggers immediate graceful fallback`() {
        var finishedCount = 0

        composeRule.setContent {
            VideoSplashScreen(
                onSplashFinished = { finishedCount++ },
                playerFactory = { throw IllegalStateException("Decoder unavailable") }
            )
        }

        composeRule.waitForIdle()
        assertEquals(1, finishedCount)
        assertFalse(IntroSplashSessionGuard.shouldShowIntro())
    }

    @Test
    fun `player error triggers immediate fallback and releases player on exit`() {
        val fakePlayer = FakeSplashPlayer()
        var finishedCount = 0
        var showSplash by mutableStateOf(true)

        composeRule.setContent {
            if (showSplash) {
                VideoSplashScreen(
                    onSplashFinished = {
                        finishedCount++
                        showSplash = false
                    },
                    playerFactory = { fakePlayer }
                )
            }
        }

        composeRule.onNodeWithTag("video_splash_screen").assertExists()
        composeRule.runOnIdle {
            fakePlayer.dispatchPlayerError()
        }
        composeRule.waitForIdle()

        assertEquals(1, finishedCount)
        assertFalse(IntroSplashSessionGuard.shouldShowIntro())
        assertTrue(fakePlayer.released)
        assertTrue(fakePlayer.stopped)
    }

    @Test
    fun `playback completion navigates once and ignores subsequent events`() {
        val fakePlayer = FakeSplashPlayer()
        var finishedCount = 0

        composeRule.setContent {
            VideoSplashScreen(
                onSplashFinished = { finishedCount++ },
                playerFactory = { fakePlayer }
            )
        }

        composeRule.runOnIdle {
            fakePlayer.dispatchPlaybackStateEnded()
            fakePlayer.dispatchPlaybackStateEnded()
            fakePlayer.dispatchPlayerError()
        }
        composeRule.waitForIdle()

        assertEquals(1, finishedCount)
        assertFalse(IntroSplashSessionGuard.shouldShowIntro())
    }

    private class FakeSplashPlayer : SimpleBasePlayer(Looper.getMainLooper()) {
        @Volatile
        private var currentPlaybackState: Int = Player.STATE_READY

        @Volatile
        private var currentError: PlaybackException? = null

        var released = false
            private set
        var stopped = false
            private set

        override fun getState(): State = State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder()
                    .addAllCommands()
                    .build()
            )
            .setPlaybackState(currentPlaybackState)
            .setPlayerError(currentError)
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaylist(listOf(MediaItemData.Builder("intro").setMediaItem(MediaItem.EMPTY).build()))
            .build()

        override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> =
            Futures.immediateVoidFuture()

        override fun handleStop(): ListenableFuture<*> {
            stopped = true
            return Futures.immediateVoidFuture()
        }

        override fun handleClearVideoOutput(videoOutput: Any?): ListenableFuture<*> =
            Futures.immediateVoidFuture()

        override fun handleSetVideoOutput(videoOutput: Any): ListenableFuture<*> =
            Futures.immediateVoidFuture()

        override fun handleRelease(): ListenableFuture<*> {
            released = true
            return Futures.immediateVoidFuture()
        }

        fun dispatchPlaybackStateEnded() {
            currentPlaybackState = Player.STATE_ENDED
            invalidateState()
        }

        fun dispatchPlayerError() {
            currentPlaybackState = Player.STATE_IDLE
            currentError = PlaybackException(
                "Simulated playback failure",
                null,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            )
            invalidateState()
        }
    }
}
