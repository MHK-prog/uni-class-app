package com.mhkprog.uniclass

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat

class MainActivity : ComponentActivity() {
    private lateinit var store: ScheduleStore
    private var incomingFileUri by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ScheduleStore(applicationContext)
        incomingFileUri = extractImportUri(intent)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        setContent {
            EClassApp(
                store = store,
                incomingFileUri = incomingFileUri,
                onIncomingFileConsumed = { incomingFileUri = null },
                onExit = ::finish
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        incomingFileUri = extractImportUri(intent)
    }

    override fun onResume() {
        super.onResume()
        if (::store.isInitialized) {
            if (store.state.preferences.alarmsEnabled && !ClassAlarmScheduler.hasExactAlarmAccess(this)) {
                store.update { it.copy(preferences = it.preferences.copy(alarmsEnabled = false)) }
            } else {
                ClassAlarmScheduler.sync(applicationContext, store.state)
            }
        }
    }

    private fun extractImportUri(intent: Intent?): Uri? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data
        Intent.ACTION_SEND -> {
            @Suppress("DEPRECATION")
            val stream = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            stream ?: intent.clipData?.getItemAt(0)?.uri
        }
        Intent.ACTION_SEND_MULTIPLE -> {
            @Suppress("DEPRECATION")
            val streams = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
            streams?.firstOrNull() ?: intent.clipData?.getItemAt(0)?.uri
        }
        else -> null
    }
}
