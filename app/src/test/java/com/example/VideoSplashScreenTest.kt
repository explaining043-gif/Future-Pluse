package com.example

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.example.ui.screens.IntroSplashSessionGuard
import com.example.ui.screens.VideoSplashScreen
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
    fun `session guard blocks repeated splash during same launch`() {
        assertTrue(IntroSplashSessionGuard.shouldShowIntro())
        IntroSplashSessionGuard.markCompleted()
        assertFalse(IntroSplashSessionGuard.shouldShowIntro())
        IntroSplashSessionGuard.resetForTesting()
        assertTrue(IntroSplashSessionGuard.shouldShowIntro())
    }

    @Test
    fun `splash screen displays without video and navigates once after duration`() {
        var finishedCount = 0
        var showSplash by mutableStateOf(true)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            if (showSplash) {
                VideoSplashScreen(
                    onSplashFinished = {
                        finishedCount++
                        showSplash = false
                    },
                    splashDurationMillis = 1_000L
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.onNodeWithTag("video_splash_screen").assertExists()
        assertEquals(0, finishedCount)

        composeRule.mainClock.advanceTimeBy(1_000L)
        composeRule.waitForIdle()

        assertEquals(1, finishedCount)
        assertFalse(IntroSplashSessionGuard.shouldShowIntro())
    }

    @Test
    fun `splash screen with zero duration finishes immediately once`() {
        var finishedCount = 0

        composeRule.setContent {
            VideoSplashScreen(
                onSplashFinished = { finishedCount++ },
                splashDurationMillis = 0L
            )
        }

        composeRule.waitForIdle()
        assertEquals(1, finishedCount)
        assertFalse(IntroSplashSessionGuard.shouldShowIntro())
    }
}
