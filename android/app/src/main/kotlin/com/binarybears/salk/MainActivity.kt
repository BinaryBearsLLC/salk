package com.binarybears.salk

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.content.ContextCompat
import com.binarybears.salk.runtime.EvalRunUiState
import com.binarybears.salk.runtime.SalkEvalController
import com.binarybears.salk.ui.RootScreen
import com.binarybears.salk.ui.theme.SalkTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Single edge-to-edge Activity hosting Salk's Jetpack Compose Solar UI,
 * runtime `RECORD_AUDIO` permission bridge, and keep-screen-on handling for
 * active model downloads and hands-free voice loops.
 */
class MainActivity : ComponentActivity() {
    private var pendingMicPermission: CompletableDeferred<Boolean>? = null
    private var rootKeepScreenOn: Boolean = false
    private var evalKeepScreenOn: Boolean = false

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pendingMicPermission?.complete(granted)
        pendingMicPermission = null
    }

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* User decision respected silently; in-app experience never blocks on notifications. */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val salkApp = application as SalkApplication
        salkApp.registerMicrophonePermissionRequester { requestMicrophonePermission() }

        maybeHandleEvalLaunchIntent(intent, salkApp)

        setContent {
            SalkTheme {
                val evalState by salkApp.evalController.uiState.collectAsState()
                LaunchedEffect(evalState is EvalRunUiState.Running) {
                    evalKeepScreenOn = evalState is EvalRunUiState.Running
                    applyKeepScreenOnFlag()
                }
                RootScreen(
                    appViewModel = salkApp.appViewModel,
                    onKeepScreenOnChanged = { keepOn ->
                        rootKeepScreenOn = keepOn
                        applyKeepScreenOnFlag()
                    },
                    onRequestNotificationPermission = { requestNotificationPermissionIfNeeded() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val salkApp = application as? SalkApplication ?: return
        maybeHandleEvalLaunchIntent(intent, salkApp)
    }

    private fun applyKeepScreenOnFlag() {
        if (rootKeepScreenOn || evalKeepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    /**
     * Triggers the headless on-device Salk Eval Suite when launched via ADB:
     * `adb shell am start -n com.binarybears.salk/.MainActivity --es salk_run_eval "auto"`
     * (supports `auto`, `npu`, `gpu`, `cpu`). Normal user launches carry no extra and are untouched.
     */
    private fun maybeHandleEvalLaunchIntent(intent: Intent?, salkApp: SalkApplication) {
        val rawEngine = intent?.getStringExtra(SalkEvalController.EXTRA_RUN_EVAL) ?: return
        // Consume immediately so configuration changes or relaunches never re-trigger an eval.
        intent.removeExtra(SalkEvalController.EXTRA_RUN_EVAL)
        val parsedMode = SalkEvalController.parseEngineExtra(rawEngine) ?: return
        salkApp.evalController.startEval(engineOverride = parsedMode)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onDestroy() {
        val salkApp = application as? SalkApplication
        if (!isChangingConfigurations) {
            salkApp?.registerMicrophonePermissionRequester(null)
        }
        pendingMicPermission?.complete(false)
        pendingMicPermission = null
        super.onDestroy()
    }

    private suspend fun requestMicrophonePermission(): Boolean {
        val alreadyGranted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (alreadyGranted) return true

        val deferred = CompletableDeferred<Boolean>()
        withContext(Dispatchers.Main.immediate) {
            pendingMicPermission?.complete(false)
            pendingMicPermission = deferred
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
        return deferred.await()
    }
}
