package com.example.analysis

import com.google.firebase.FirebaseException
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.UnknownException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.SocketTimeoutException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GeminiInstitutionalAiClientErrorTest {

    private fun newUnknownException(message: String, cause: Throwable?): UnknownException =
        UnknownException::class.java
            .getConstructor(String::class.java, Throwable::class.java)
            .newInstance(message, cause)

    private fun newServerException(message: String, cause: Throwable? = null): ServerException =
        ServerException::class.java
            .getConstructor(String::class.java, Throwable::class.java)
            .newInstance(message, cause)

    private fun newQuotaExceededException(message: String, cause: Throwable? = null): QuotaExceededException =
        QuotaExceededException::class.java
            .getConstructor(String::class.java, Throwable::class.java)
            .newInstance(message, cause)

    private fun newRequestTimeoutException(message: String, cause: Throwable? = null): RequestTimeoutException =
        RequestTimeoutException::class.java
            .getConstructor(String::class.java, Throwable::class.java, List::class.java)
            .newInstance(message, cause, emptyList<Content>())

    @Test
    fun `unknown exception wrapping IOException is transient and formats network message`() {
        val cause = IOException("Unable to resolve host generativelanguage.googleapis.com")
        val ex = newUnknownException("Something unexpected happened.", cause)

        assertTrue(GeminiInstitutionalAiClient.isTransientAiFailure(ex))
        assertEquals(
            "Network error contacting Gemini AI: Unable to resolve host generativelanguage.googleapis.com",
            GeminiInstitutionalAiClient.formatUserFacingError(ex)
        )
    }

    @Test
    fun `unknown exception wrapping SocketTimeoutException is transient`() {
        val ex = newUnknownException(
            "Something unexpected happened.",
            SocketTimeoutException("Read timed out")
        )

        assertTrue(GeminiInstitutionalAiClient.isTransientAiFailure(ex))
        assertEquals(
            "Network error contacting Gemini AI: Read timed out",
            GeminiInstitutionalAiClient.formatUserFacingError(ex)
        )
    }

    @Test
    fun `unknown exception wrapping App Check failure blocks failover and surfaces clear guidance`() {
        val cause = FirebaseException("App Check attestation failed with HTTP 403")
        val ex = newUnknownException("Something unexpected happened.", cause)

        assertFalse(GeminiInstitutionalAiClient.isTransientAiFailure(ex))
        val formatted = GeminiInstitutionalAiClient.formatUserFacingError(ex)
        assertTrue(formatted.contains("Firebase App Check verification failed"))
        assertTrue(formatted.contains("App Check attestation failed with HTTP 403"))
        assertTrue(formatted.contains("DEBUG/") || formatted.contains("RELEASE/"))
    }

    @Test
    fun `unknown exception wrapping deepest non-blank cause extracts cause message`() {
        val root = RuntimeException("RESOURCE_EXHAUSTED: 429 rate limit reached")
        val wrapper = IllegalStateException("", root)
        val ex = newUnknownException("Something unexpected happened.", wrapper)

        assertTrue(GeminiInstitutionalAiClient.isTransientAiFailure(ex))
        assertEquals(
            "Gemini AI error: RESOURCE_EXHAUSTED: 429 rate limit reached",
            GeminiInstitutionalAiClient.formatUserFacingError(ex)
        )
        assertTrue(
            GeminiInstitutionalAiClient.collectCauseChainMessages(ex)
                .contains("UnknownException: Something unexpected happened. <- IllegalStateException <- RuntimeException: RESOURCE_EXHAUSTED: 429 rate limit reached")
        )
    }

    @Test
    fun `server exception 400 and 403 are non-transient while 503 and 429 are transient`() {
        assertFalse(
            GeminiInstitutionalAiClient.isTransientAiFailure(
                newServerException("HTTP 400 Bad Request: invalid thinkingLevel")
            )
        )
        assertFalse(
            GeminiInstitutionalAiClient.isTransientAiFailure(
                newServerException("HTTP 403 Forbidden: App Check token invalid")
            )
        )
        assertTrue(
            GeminiInstitutionalAiClient.isTransientAiFailure(
                newServerException("HTTP 503 Service Unavailable: high demand")
            )
        )
        assertTrue(
            GeminiInstitutionalAiClient.isTransientAiFailure(
                newServerException("HTTP 429 Too Many Requests")
            )
        )
    }

    @Test
    fun `request timeout and quota exceeded exceptions are always transient`() {
        assertTrue(
            GeminiInstitutionalAiClient.isTransientAiFailure(
                newRequestTimeoutException("Timed out")
            )
        )
        assertTrue(
            GeminiInstitutionalAiClient.isTransientAiFailure(
                newQuotaExceededException("Quota exceeded")
            )
        )
    }
}
