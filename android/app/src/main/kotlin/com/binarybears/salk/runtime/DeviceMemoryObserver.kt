package com.binarybears.salk.runtime

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.StatFs
import com.binarybears.salk.core.domain.DeviceMemoryProfile
import com.binarybears.salk.core.memory.MemoryBudgetGuard
import com.binarybears.salk.core.memory.MemoryPressureLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Monitors Android physical RAM, available memory (`ActivityManager.MemoryInfo`),
 * free disk space (`StatFs`), and `ComponentCallbacks2.onTrimMemory` pressure levels
 * to feed [MemoryBudgetGuard].
 */
open class DeviceMemoryObserver(
    private val context: Context?,
    private val storageProbeDir: File,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _pressureLevel = MutableStateFlow(MemoryPressureLevel.NOMINAL)
    val pressureLevel: StateFlow<MemoryPressureLevel> = _pressureLevel.asStateFlow()

    @Volatile
    private var onPressureHandler: (suspend (MemoryPressureLevel) -> Unit)? = null

    open fun currentPhysicalMemoryBytes(): Long {
        val ctx = context ?: return 8_589_934_592L
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 8_589_934_592L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return maxOf(0L, info.totalMem)
    }

    open fun currentAvailableMemoryBytes(): Long {
        val ctx = context ?: return 5_000_000_000L
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return 5_000_000_000L
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return maxOf(0L, info.availMem)
    }

    open fun currentFreeDiskBytes(): Long {
        val target = if (storageProbeDir.exists()) storageProbeDir else storageProbeDir.parentFile ?: storageProbeDir
        return runCatching {
            val stat = StatFs(target.absolutePath)
            stat.availableBytes
        }.getOrDefault(0L)
    }

    fun currentPressureLevel(): MemoryPressureLevel = _pressureLevel.value

    fun currentMemoryProfile(): DeviceMemoryProfile = MemoryBudgetGuard.evaluateDeviceMemory(
        physicalMemoryBytes = currentPhysicalMemoryBytes(),
        availableMemoryBytes = currentAvailableMemoryBytes(),
        freeDiskSpaceBytes = currentFreeDiskBytes(),
    )

    fun setPressureHandler(handler: (suspend (MemoryPressureLevel) -> Unit)?) {
        onPressureHandler = handler
    }

    /** Maps Android `ComponentCallbacks2.onTrimMemory(level)` into Salk's pressure ladder. */
    @Suppress("DEPRECATION")
    fun notifyTrimMemory(level: Int) {
        val mapped = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> MemoryPressureLevel.CRITICAL
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE -> MemoryPressureLevel.WARNING
            else -> MemoryPressureLevel.NOMINAL
        }
        emitPressure(mapped)
    }

    fun notifyLowMemory() {
        emitPressure(MemoryPressureLevel.CRITICAL)
    }

    fun emitPressure(level: MemoryPressureLevel) {
        _pressureLevel.value = level
        val handler = onPressureHandler
        if (handler != null && level != MemoryPressureLevel.NOMINAL) {
            scope.launch {
                handler(level)
            }
        }
    }
}
