package io.github.playertwo1.bookconverter

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.lifecycleScope
import io.github.playertwo1.bookconverter.data.CoverMaintenance
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator
import io.github.playertwo1.bookconverter.ui.AppScaffold
import io.github.playertwo1.bookconverter.ui.Tab
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.ThemePreferences
import io.github.playertwo1.bookconverter.ui.theme.resolveIsDark
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val pendingTabRequest = mutableStateOf<Tab?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemePreferences.init(applicationContext)
        val initialRestoreMessage = if (savedInstanceState == null) {
            intent?.getStringExtra(EXTRA_RESTORE_MESSAGE)?.also {
                intent?.removeExtra(EXTRA_RESTORE_MESSAGE)
            }
        } else {
            null
        }
        val initialTab = if (savedInstanceState == null) {
            consumeTabExtra(intent) ?: Tab.Biblioteca
        } else {
            Tab.Biblioteca
        }
        setContent {
            val themeMode by ThemePreferences.themeMode.collectAsState()
            val isDark = resolveIsDark(themeMode, isSystemInDarkTheme())
            val requestedTab by pendingTabRequest
            DisposableEffect(isDark) {
                enableEdgeToEdge(
                    statusBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                    navigationBarStyle = if (isDark) {
                        SystemBarStyle.dark(Color.TRANSPARENT)
                    } else {
                        SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                    },
                )
                onDispose {}
            }
            BookconverterTheme(themeMode = themeMode) {
                AppScaffold(
                    initialTab = initialTab,
                    requestedTab = requestedTab,
                    onRequestedTabConsumed = { pendingTabRequest.value = null },
                    initialRestoreMessage = initialRestoreMessage,
                    onRestoreCompleted = ::relaunchAfterRestore,
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        consumeTabExtra(intent)?.let { requested ->
            pendingTabRequest.value = requested
        }
    }

    override fun onStart() {
        super.onStart()
        lifecycleScope.launch(Dispatchers.IO) {
            QueueManager.resumeIfPending(applicationContext)
            DriveUploadCoordinator.reconcilePendingUploads(applicationContext)
            MetadataEnrichmentCoordinator.reconcilePending(applicationContext)
            CoverMaintenance.run(applicationContext)
        }
    }

    private fun relaunchAfterRestore(summaryMessage: String) {
        startActivity(createPostRestoreIntent(this, summaryMessage))
        finish()
    }

    companion object {
        const val EXTRA_RESTORE_MESSAGE = "io.github.playertwo1.bookconverter.EXTRA_RESTORE_MESSAGE"
        const val EXTRA_INITIAL_TAB = "io.github.playertwo1.bookconverter.EXTRA_INITIAL_TAB"
        const val TAB_ACTIVITY = "activity"

        internal fun resolveTabExtra(rawValue: String?): Tab? = when (rawValue) {
            TAB_ACTIVITY -> Tab.Atividade
            else -> null
        }

        private fun consumeTabExtra(intent: Intent?): Tab? {
            val resolved = resolveTabExtra(intent?.getStringExtra(EXTRA_INITIAL_TAB))
            if (resolved != null) {
                intent?.removeExtra(EXTRA_INITIAL_TAB)
            }
            return resolved
        }

        internal fun createOpenActivityTabIntent(context: Context): Intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_INITIAL_TAB, TAB_ACTIVITY)
        }

        internal fun createPostRestoreIntent(context: Context, summaryMessage: String): Intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra(EXTRA_RESTORE_MESSAGE, summaryMessage)
        }
    }
}
