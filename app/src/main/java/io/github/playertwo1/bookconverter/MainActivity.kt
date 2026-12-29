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
import androidx.lifecycle.lifecycleScope
import io.github.playertwo1.bookconverter.data.CoverMaintenance
import io.github.playertwo1.bookconverter.data.DriveUploadCoordinator
import io.github.playertwo1.bookconverter.data.MetadataEnrichmentCoordinator
import io.github.playertwo1.bookconverter.ui.AppScaffold
import io.github.playertwo1.bookconverter.ui.theme.BookconverterTheme
import io.github.playertwo1.bookconverter.ui.theme.ThemePreferences
import io.github.playertwo1.bookconverter.ui.theme.resolveIsDark
import io.github.playertwo1.bookconverter.worker.QueueManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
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
        setContent {
            val themeMode by ThemePreferences.themeMode.collectAsState()
            val isDark = resolveIsDark(themeMode, isSystemInDarkTheme())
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
                    initialRestoreMessage = initialRestoreMessage,
                    onRestoreCompleted = ::relaunchAfterRestore,
                )
            }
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

        internal fun createPostRestoreIntent(context: Context, summaryMessage: String): Intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            putExtra(EXTRA_RESTORE_MESSAGE, summaryMessage)
        }
    }
}
