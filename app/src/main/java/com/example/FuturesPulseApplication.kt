package com.example

import android.app.Application
import android.util.Log
import com.example.ai.ensureFirebaseApp

class FuturesPulseApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        try {
            ensureFirebaseApp(this)
            Log.d("FuturesPulseApp", "FirebaseApp initialized in Application.onCreate")
        } catch (e: Exception) {
            Log.e("FuturesPulseApp", "Failed to eagerly initialize FirebaseApp in Application.onCreate", e)
        }
    }
}
