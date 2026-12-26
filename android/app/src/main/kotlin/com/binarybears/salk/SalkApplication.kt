package com.binarybears.salk

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.binarybears.salk.persistence.SalkPreferencesStore
import com.binarybears.salk.persistence.SqliteConversationStore
import com.binarybears.salk.runtime.AndroidBackgroundReplyNotifier
import com.binarybears.salk.runtime.SalkEvalController
import com.binarybears.salk.runtime.SalkRuntimeContainer
import com.binarybears.salk.viewmodel.AppViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * Application entry point owning Salk's single local runtime container, SQLite store,
 * connectivity monitor, process foreground/background observer, and memory-pressure hook.
 *
 * Guarded against running inside QVAC's isolated `:qvac_worker` process so worker startup
 * never duplicates app state, SQLite handles, or service bindings.
 */
class SalkApplication : Application() {
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile
    private var micPermissionRequester: (suspend () -> Boolean)? = null

    lateinit var runtimeContainer: SalkRuntimeContainer
        private set

    lateinit var appViewModel: AppViewModel
        private set

    lateinit var evalController: SalkEvalController
        private set

    fun evalControllerOrNull(): SalkEvalController? =
        if (::evalController.isInitialized) evalController else null

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var isMainProcess: Boolean = false
    private var bootstrapJob: Job? = null

    override fun onCreate() {
        super.onCreate()

        // QVAC's BareKit worker runs in `com.binarybears.salk:qvac_worker`.
        // Only initialize UI/runtime singletons in the primary app process.
        isMainProcess = getProcessName() == packageName
        if (!isMainProcess) return

        val container = SalkRuntimeContainer(
            context = this,
            microphonePermissionRequester = {
                val requester = micPermissionRequester
                if (requester != null) requester() else false
            },
        )
        runtimeContainer = container

        val conversationStore = SqliteConversationStore(this)
        val preferencesStore = SalkPreferencesStore(this)
        val backgroundNotifier = AndroidBackgroundReplyNotifier(this)
        val physicalMem = container.memoryObserver.currentPhysicalMemoryBytes()

        val viewModel = AppViewModel(
            scope = applicationScope,
            llmRuntime = container.llm,
            sttRuntime = container.stt,
            ttsRuntime = container.tts,
            downloadRuntime = container.downloads,
            audioPipeline = container.audio,
            lifecycleRuntime = container.lifecycle,
            webSearchRuntime = container.webSearch,
            knowledgeRuntime = container.knowledge,
            knowledgeUriImporter = { uri -> container.knowledgeService.importUri(uri) },
            deviceBenchmarkRunner = { container.deviceBenchmarkService.runBenchmark() },
            isNpuHardwareAvailable = container.isNpuHardwareAvailable,
            onHardwareRoutingChanged = { mode, extendedSsd ->
                container.routingLlmService.updateRoutingConfig(mode, extendedSsd)
            },
            customModelManager = container.customModelManager,
            conversationStore = conversationStore,
            preferencesStore = preferencesStore,
            backgroundNotifier = backgroundNotifier,
            physicalMemoryBytes = physicalMem,
            clipboardCopy = { text -> copyToClipboard(text) },
        )
        appViewModel = viewModel

        evalController = SalkEvalController(
            scope = applicationScope,
            llmRuntime = container.routingLlmService,
            downloadRuntime = container.downloads,
            evalsDir = File(filesDir, "evals"),
            preferencesProvider = { viewModel.uiState.value.preferences },
            resolvedContextTokensProvider = { viewModel.resolvedContextWindowPreset().tokenCount },
            backendDeviceProvider = { container.routingLlmService.backendDevice() },
            onRoutingOverride = { mode, extendedSsd ->
                container.routingLlmService.updateRoutingConfig(mode, extendedSsd)
            },
            onBeforeEval = {
                // Wait for full bootstrap completion first so launchStartupPreload() has already been
                // scheduled, then wait for any active cold-start preload to finish cleanly before
                // touching the local LLM / Hexagon HTP0 runtime.
                runCatching { bootstrapJob?.join() }
                delay(300L)
                val waitDeadline = System.nanoTime() + 45_000_000_000L
                while (System.nanoTime() < waitDeadline) {
                    val state = viewModel.uiState.value
                    if (state.isBootstrapped && !state.startupPreload.isRunning) break
                    delay(150L)
                }
                runCatching { container.lifecycle.startIfNeeded() }
                runCatching { viewModel.chatViewModel.cancelGeneration() }
            },
            onAfterEval = {
                viewModel.refreshDiagnostics()
            },
            physicalMemoryBytesProvider = { container.memoryObserver.currentPhysicalMemoryBytes() },
            context = this,
            kvCacheFormatProvider = { container.routingLlmService.activeKVCacheFormat() },
        )

        // Route memory pressure callbacks through AppViewModel so recovery + UI banner stay in sync.
        container.memoryObserver.setPressureHandler { level ->
            viewModel.handleMemoryPressure(level)
        }

        registerProcessLifecycleObserver()
        registerConnectivityMonitor()

        bootstrapJob = applicationScope.launch {
            viewModel.bootstrap()
        }
    }

    fun registerMicrophonePermissionRequester(requester: (suspend () -> Boolean)?) {
        micPermissionRequester = requester
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (isMainProcess) {
            runtimeContainer.memoryObserver.notifyTrimMemory(level)
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        if (isMainProcess) {
            runtimeContainer.memoryObserver.notifyLowMemory()
        }
    }

    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Salk", text))
    }

    private fun registerProcessLifecycleObserver() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                private var hasStartedOnce = false

                override fun onStart(owner: LifecycleOwner) {
                    if (!hasStartedOnce) {
                        hasStartedOnce = true
                        return
                    }
                    applicationScope.launch {
                        appViewModel.handleAppLifecycle(isForeground = true)
                    }
                }

                override fun onStop(owner: LifecycleOwner) {
                    applicationScope.launch {
                        appViewModel.handleAppLifecycle(isForeground = false)
                    }
                }
            },
        )
    }

    private fun registerConnectivityMonitor() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm

        fun pushCurrentState() {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            val (isOffline, isMobile) = evaluateConnectivity(caps)
            applicationScope.launch {
                appViewModel.updateConnectivity(isOffline = isOffline, isOnMobileData = isMobile)
            }
        }

        pushCurrentState()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = pushCurrentState()
            override fun onLost(network: Network) {
                val active = cm.activeNetwork
                if (active == null || active == network) {
                    applicationScope.launch {
                        appViewModel.updateConnectivity(isOffline = true, isOnMobileData = false)
                    }
                } else {
                    pushCurrentState()
                }
            }
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val active = cm.activeNetwork
                val caps = if (active == null || active == network) {
                    networkCapabilities
                } else {
                    cm.getNetworkCapabilities(active)
                }
                val (isOffline, isMobile) = evaluateConnectivity(caps)
                applicationScope.launch {
                    appViewModel.updateConnectivity(isOffline = isOffline, isOnMobileData = isMobile)
                }
            }
        }
        networkCallback = callback
        runCatching {
            cm.registerDefaultNetworkCallback(callback)
        }
    }

    companion object {
        /**
         * Evaluates `(isOffline, isOnMobileData)` from Android [NetworkCapabilities].
         *
         * Handles Always-On / kill-switch VPNs that keep a dummy `TRANSPORT_VPN` interface
         * alive with `INTERNET | VALIDATED` even in Airplane Mode with zero underlying
         * physical transports (`UnderlyingNetworks: []`): a VPN counts as online only when
         * backed by at least one real physical transport.
         */
        internal fun evaluateConnectivity(caps: NetworkCapabilities?): Pair<Boolean, Boolean> {
            if (caps == null) return true to false
            val hasValidatedInternet =
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (!hasValidatedInternet) return true to false

            val hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            val hasPhysicalTransport = hasWifi ||
                hasCellular ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_USB) ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_SATELLITE))

            val isVpnOnly = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && !hasPhysicalTransport
            if (isVpnOnly) return true to false

            val isMobile = hasCellular && !hasWifi
            return false to isMobile
        }
    }
}
