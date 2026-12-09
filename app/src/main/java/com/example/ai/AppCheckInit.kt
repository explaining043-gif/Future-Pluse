package com.example.ai

import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.BuildConfig
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

private const val TAG = "AppCheckInit"

private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"
private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

fun ensureFirebaseApp(context: Context): FirebaseApp {
    val appContext = context.applicationContext ?: context
    FirebaseApp.getApps(appContext).firstOrNull()?.let { return it }

    try {
        val app = FirebaseApp.initializeApp(appContext)
        if (app != null) return app
    } catch (e: Exception) {
        Log.w(TAG, "Standard FirebaseApp.initializeApp failed, trying explicit options", e)
    }

    FirebaseApp.getApps(appContext).firstOrNull()?.let { return it }

    val options = com.google.firebase.FirebaseOptions.Builder()
        .setApplicationId("1:388566585772:android:b02160c8fd651dfe8eea09")
        .setApiKey("AIzaSyC2M6BFFOxQ7YYCsr45DdKgwiv-ILuEg8s")
        .setProjectId("futurespulse-1cf9b")
        .setStorageBucket("futurespulse-1cf9b.firebasestorage.app")
        .setGcmSenderId("388566585772")
        .build()

    return FirebaseApp.initializeApp(appContext, options)
}

data class AppCheckDiagnosticStatus(
    val buildMode: String,
    val providerName: String,
    val configured: Boolean,
    val intentDebugTokenPresent: Boolean,
    val recaptchaSiteKeyPresent: Boolean,
    val initError: String? = null
)

object AppCheckDiagnostics {
    @Volatile
    var lastStatus: AppCheckDiagnosticStatus = AppCheckDiagnosticStatus(
        buildMode = if (BuildConfig.DEBUG) "DEBUG" else "RELEASE",
        providerName = "uninitialized",
        configured = false,
        intentDebugTokenPresent = false,
        recaptchaSiteKeyPresent = false,
        initError = null
    )
        internal set

    fun formatSummary(): String {
        val st = lastStatus
        return buildString {
            append("${st.buildMode}/${st.providerName}")
            if (st.buildMode == "DEBUG") {
                append(if (st.intentDebugTokenPresent) ", intentToken=yes" else ", intentToken=no")
            } else {
                append(if (st.recaptchaSiteKeyPresent) ", siteKey=yes" else ", siteKey=no")
            }
            if (!st.configured) {
                append(", configured=false")
            }
            if (!st.initError.isNullOrBlank()) {
                append(", initError=${st.initError}")
            }
        }
    }
}

fun configureAppCheck(context: Context, intent: Intent?) {
    val buildMode = if (BuildConfig.DEBUG) "DEBUG" else "RELEASE"
    try {
        val appContext = context.applicationContext ?: context
        ensureFirebaseApp(appContext)

        if (BuildConfig.DEBUG) {
            val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)
            val hasIntentToken = !debugToken.isNullOrEmpty()

            if (hasIntentToken) {
                val persistenceKey = FirebaseApp.getInstance().persistenceKey
                val prefs = appContext.getSharedPreferences(
                    "$DEBUG_STORE_PREFIX$persistenceKey",
                    Context.MODE_PRIVATE
                )
                // Synchronous commit() ensures DebugAppCheckProviderFactory reads the injected debug secret immediately.
                prefs.edit()
                    .putString(DEBUG_SECRET_KEY, debugToken)
                    .commit()
                Log.d(TAG, "App Check debug secret configured successfully.")
            } else {
                Log.w(TAG, "No debug token found in Intent extra.")
            }

            FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                DebugAppCheckProviderFactory.getInstance()
            )
            AppCheckDiagnostics.lastStatus = AppCheckDiagnosticStatus(
                buildMode = buildMode,
                providerName = "DebugAppCheckProvider",
                configured = true,
                intentDebugTokenPresent = hasIntentToken,
                recaptchaSiteKeyPresent = false,
                initError = null
            )
            Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        } else {
            val resId = context.resources.getIdentifier(RECAPTCHA_SITE_KEY_RES, "string", context.packageName)
                .takeIf { it != 0 }
                ?: runCatching { com.example.R.string.recaptcha_site_key }.getOrDefault(0)
            val siteKey = if (resId != 0) context.getString(resId).trim() else ""
            if (siteKey.isNotBlank()) {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    RecaptchaAppCheckProviderFactory.getInstance(siteKey)
                )
                AppCheckDiagnostics.lastStatus = AppCheckDiagnosticStatus(
                    buildMode = buildMode,
                    providerName = "RecaptchaAppCheckProvider",
                    configured = true,
                    intentDebugTokenPresent = false,
                    recaptchaSiteKeyPresent = true,
                    initError = null
                )
                Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
            } else {
                FirebaseAppCheck.getInstance().installAppCheckProviderFactory(
                    DebugAppCheckProviderFactory.getInstance()
                )
                AppCheckDiagnostics.lastStatus = AppCheckDiagnosticStatus(
                    buildMode = buildMode,
                    providerName = "DebugAppCheckProvider(Fallback)",
                    configured = true,
                    intentDebugTokenPresent = false,
                    recaptchaSiteKeyPresent = false,
                    initError = "recaptcha_site_key missing; fell back to DebugAppCheckProvider"
                )
                Log.w(TAG, "recaptcha_site_key resource missing or blank in release; fell back to DebugAppCheckProviderFactory.")
            }
        }
    } catch (e: Exception) {
        AppCheckDiagnostics.lastStatus = AppCheckDiagnosticStatus(
            buildMode = buildMode,
            providerName = if (BuildConfig.DEBUG) "DebugAppCheckProvider" else "RecaptchaAppCheckProvider",
            configured = false,
            intentDebugTokenPresent = false,
            recaptchaSiteKeyPresent = false,
            initError = e.localizedMessage ?: e::class.java.simpleName
        )
        Log.e(TAG, "Failed to initialize Firebase App Check", e)
    }
}
