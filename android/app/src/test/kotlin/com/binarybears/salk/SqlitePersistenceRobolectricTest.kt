package com.binarybears.salk

import android.app.Application
import android.content.ComponentCallbacks2
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import org.robolectric.shadows.ShadowNetworkCapabilities
import com.binarybears.salk.core.catalog.ModelCatalog
import com.binarybears.salk.core.domain.AppPreferences
import com.binarybears.salk.core.domain.GenerationStats
import com.binarybears.salk.core.domain.MessageRole
import com.binarybears.salk.core.domain.SupertonicVoice
import com.binarybears.salk.core.memory.ContextWindowPreset
import com.binarybears.salk.core.memory.KVCacheCompressionMode
import com.binarybears.salk.core.memory.MemoryPressureLevel
import com.binarybears.salk.core.protocols.SalkRuntimeError
import com.binarybears.salk.persistence.SalkPreferencesStore
import com.binarybears.salk.persistence.SqliteConversationStore
import com.binarybears.salk.runtime.DeviceMemoryObserver
import com.binarybears.salk.runtime.QvacErrorMapper
import com.binarybears.salk.runtime.QvacOperationContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SqlitePersistenceRobolectricTest {

    @Test
    fun sqliteConversationStoreCrudSearchAndCascadeDelete() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val store = SqliteConversationStore(context, dbName = "test_salk_${System.nanoTime()}.db")

        val convo1 = store.createConversation(
            title = "Offline AI Notes",
            modelId = ModelCatalog.qwen35_4B.id,
        )
        val convo2 = store.createConversation(
            title = "Pasta Recipes",
            modelId = ModelCatalog.qwen35_2B.id,
        )

        val userMsg = store.appendMessage(
            conversationId = convo1.id,
            role = MessageRole.USER,
            content = "How does QVAC run locally?",
        )
        val assistantMsg = store.appendMessage(
            conversationId = convo1.id,
            role = MessageRole.ASSISTANT,
            content = "It runs directly on your phone with zero servers.",
            thinkingText = "Explain local inference clearly.",
            thinkingSeconds = 1.8,
            stats = GenerationStats(
                promptTokens = 42,
                completionTokens = 18,
                cachedTokens = 12,
                tokensPerSecond = 24.5,
                backendDevice = "OpenCL",
                activeKVFormat = "Q8_0 (Flash Attention)",
            ),
            modelId = ModelCatalog.qwen35_4B.id,
        )
        store.appendMessage(
            conversationId = convo2.id,
            role = MessageRole.USER,
            content = "Best carbonara tips",
        )

        // Persist compaction metadata
        store.updateConversation(
            convo1.copy(
                estimatedTokens = 1200,
                memorySummary = "User asked about QVAC local runtime.",
                memoryStartID = assistantMsg.id,
                compactionCount = 1,
            ),
        )

        val fetched1 = store.fetchConversation(convo1.id)
        assertNotNull(fetched1)
        assertEquals(2, fetched1!!.sortedMessages.size)
        assertEquals(userMsg.id, fetched1.sortedMessages[0].id)
        assertEquals(assistantMsg.id, fetched1.sortedMessages[1].id)
        assertEquals("Explain local inference clearly.", fetched1.sortedMessages[1].thinkingText)
        assertEquals(24.5, fetched1.sortedMessages[1].tokensPerSecond!!, 0.01)
        assertEquals("User asked about QVAC local runtime.", fetched1.memorySummary)
        assertEquals(1, fetched1.compactionCount)

        // Search matches both title and message content
        assertEquals(1, store.fetchConversations("carbonara").size)
        assertEquals(convo2.id, store.fetchConversations("carbonara").first().id)
        assertEquals(1, store.fetchConversations("zero servers").size)
        assertEquals(convo1.id, store.fetchConversations("zero servers").first().id)

        // Remove individual message
        store.removeMessages(setOf(assistantMsg.id), convo1.id)
        assertEquals(1, store.fetchConversation(convo1.id)!!.messages.size)

        // Delete conversation cascades messages
        store.deleteConversation(convo1.id)
        assertNull(store.fetchConversation(convo1.id))
        assertEquals(1, store.fetchConversations().size)

        // Delete all conversations
        val deletedIds = store.deleteAllConversations()
        assertEquals(listOf(convo2.id), deletedIds)
        assertTrue(store.fetchConversations().isEmpty())
    }

    @Test
    fun preferencesStoreRoundTripsAllFieldsAndVoiceHint() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val prefsStore = SalkPreferencesStore(context)
        prefsStore.reset()

        val custom = AppPreferences(
            selectedChatModelID = ModelCatalog.qwen35_2B.id,
            selectedSTTModelID = ModelCatalog.transcribePsy2.id,
            selectedTTSModelID = ModelCatalog.supertonic3Q4.id,
            contextWindow = ContextWindowPreset.EXTENDED_16K,
            kvCacheMode = KVCacheCompressionMode.Q4_0,
            enableThinking = true,
            reasoningBudget = 2048,
            temperature = 0.45,
            maxResponseTokens = 1536,
            selectedVoice = SupertonicVoice.M3,
            ttsSpeed = 1.15,
            lowMemoryVoiceMode = true,
            autoTrimContext = false,
            showsSpeed = true,
            pendingDownloadIDs = listOf(ModelCatalog.qwen35_2B.id),
            hasCompletedOnboarding = true,
        )
        prefsStore.save(custom)
        assertEquals(custom, prefsStore.load())

        assertFalse(prefsStore.isVoiceHintDismissed())
        prefsStore.setVoiceHintDismissed(true)
        assertTrue(prefsStore.isVoiceHintDismissed())
    }

    @Suppress("DEPRECATION")
    @Test
    fun deviceMemoryObserverMapsAndroidTrimLevelsAccurately() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val observer = DeviceMemoryObserver(context, context.filesDir)

        // Switching app to background (UI_HIDDEN = 20) MUST NOT be treated as CRITICAL!
        observer.notifyTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(MemoryPressureLevel.NOMINAL, observer.currentPressureLevel())

        observer.notifyTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(MemoryPressureLevel.NOMINAL, observer.currentPressureLevel())

        observer.notifyTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(MemoryPressureLevel.WARNING, observer.currentPressureLevel())

        observer.notifyTrimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE)
        assertEquals(MemoryPressureLevel.WARNING, observer.currentPressureLevel())

        observer.notifyTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(MemoryPressureLevel.CRITICAL, observer.currentPressureLevel())

        observer.notifyTrimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        assertEquals(MemoryPressureLevel.CRITICAL, observer.currentPressureLevel())
    }

    @Test
    fun qvacErrorMapperMapsNetworkAndDownloadErrorsCleanly() {
        val dlCtx = QvacOperationContext.Download(ModelCatalog.qwen35_4B.id, "abc")
        val offline = QvacErrorMapper.map(UnknownHostException("hf.co"), dlCtx)
        assertTrue(offline is SalkRuntimeError.OfflineDownloadUnavailable)

        val ioOffline = QvacErrorMapper.map(IOException("Network is unreachable"), dlCtx)
        assertTrue(ioOffline is SalkRuntimeError.OfflineDownloadUnavailable)

        val generic = QvacErrorMapper.map(RuntimeException("boom"), QvacOperationContext.Inference)
        assertTrue(generic is SalkRuntimeError.InferenceFailed)
    }

    @Test
    fun ttsPcmNormalizationPreventsZeroCrossingClippingAndWavHeaderIsValid() {
        // Quiet zero-crossing Int16 samples (-1, 0, +1) must normalize near 0, never clip to +-1.0f
        val normalized = com.binarybears.salk.runtime.QvacTTSService.normalizeSignedInt16Doubles(
            listOf(-32768.0, -1.0, 0.0, 1.0, 16384.0, 32767.0),
        )
        assertEquals(6, normalized.size)
        assertEquals(-1.0f, normalized[0], 0.0001f)
        assertTrue(kotlin.math.abs(normalized[1]) < 0.001f)
        assertEquals(0.0f, normalized[2], 0.00001f)
        assertTrue(kotlin.math.abs(normalized[3]) < 0.001f)
        assertEquals(0.5f, normalized[4], 0.001f)
        assertTrue(normalized[5] > 0.999f)

        // WAV encoding produces valid 44-byte RIFF/WAVE header + exact payload
        val pcm = ByteArray(320) { it.toByte() }
        val wav = com.binarybears.salk.runtime.QvacSTTService.encodeWav(pcm, sampleRate = 16_000, channels = 1)
        assertEquals(44 + 320, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
    }

    @Test
    fun connectivityEvaluatorDetectsOfflineThroughKillSwitchVpn() {
        // Null capabilities -> offline
        assertEquals(true to false, SalkApplication.evaluateConnectivity(null))

        // Kill-switch VPN in Airplane Mode: TRANSPORT_VPN only, INTERNET + VALIDATED, zero physical transports
        val vpnOnlyCaps = ShadowNetworkCapabilities.newInstance()
        val vpnOnlyShadow = org.robolectric.Shadows.shadowOf(vpnOnlyCaps)
        vpnOnlyShadow.addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        vpnOnlyShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        vpnOnlyShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        assertEquals(true to false, SalkApplication.evaluateConnectivity(vpnOnlyCaps))

        // VPN backed by Wi-Fi -> online, not mobile data
        val vpnWifiCaps = ShadowNetworkCapabilities.newInstance()
        val vpnWifiShadow = org.robolectric.Shadows.shadowOf(vpnWifiCaps)
        vpnWifiShadow.addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        vpnWifiShadow.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        vpnWifiShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        vpnWifiShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        assertEquals(false to false, SalkApplication.evaluateConnectivity(vpnWifiCaps))

        // VPN backed by Cellular -> online, mobile data
        val vpnCellCaps = ShadowNetworkCapabilities.newInstance()
        val vpnCellShadow = org.robolectric.Shadows.shadowOf(vpnCellCaps)
        vpnCellShadow.addTransportType(NetworkCapabilities.TRANSPORT_VPN)
        vpnCellShadow.addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
        vpnCellShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        vpnCellShadow.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        assertEquals(false to true, SalkApplication.evaluateConnectivity(vpnCellCaps))
    }
}
