package com.binarybears.salk.core

import com.binarybears.salk.core.downloads.DownloadEvent
import com.binarybears.salk.core.downloads.DownloadFormatting
import com.binarybears.salk.core.downloads.DownloadSpeedEstimator
import com.binarybears.salk.core.downloads.DownloadState
import com.binarybears.salk.core.downloads.DownloadStateMachine
import com.binarybears.salk.core.downloads.Sha256Verifier
import com.binarybears.salk.core.protocols.ModelDownloadProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DownloadStateMachineTest {
    @Test
    fun fullLifecycleTransitions() {
        val id = "QWEN3_5_4B_MULTIMODAL_Q4_K_M"
        var sm = DownloadStateMachine()
        assertEquals(DownloadState.NotInstalled, sm.state(id))

        sm = sm.apply(DownloadEvent.Enqueue(1000L), id).first
        assertEquals(DownloadState.Queued, sm.state(id))

        sm = sm.apply(
            DownloadEvent.Progress(ModelDownloadProgress(id, 400L, 1000L, 0.4, 200.0, false)),
            id,
        ).first
        val dl = assertIs<DownloadState.Downloading>(sm.state(id))
        assertEquals(40, dl.percentCompleted)

        sm = sm.apply(DownloadEvent.Pause, id).first
        val paused = assertIs<DownloadState.Paused>(sm.state(id))
        assertEquals(400L, paused.bytesDownloaded)
        assertTrue(paused.canResume)

        sm = sm.apply(DownloadEvent.Resume(1000L), id).first
        assertIs<DownloadState.Downloading>(sm.state(id))

        sm = sm.apply(DownloadEvent.BeginVerification(1000L), id).first
        assertIs<DownloadState.Verifying>(sm.state(id))

        sm = sm.apply(DownloadEvent.Complete(1000L, true, 12345L), id).first
        val installed = assertIs<DownloadState.Installed>(sm.state(id))
        assertTrue(installed.isInstalled)
        assertTrue(installed.sha256Verified)

        sm = sm.apply(DownloadEvent.Delete, id).first
        assertEquals(DownloadState.NotInstalled, sm.state(id))
    }

    @Test
    fun speedEstimatorAndEtaFormatting() {
        val estimator = DownloadSpeedEstimator(smoothingFactor = 0.5)
        estimator.record(0L, 0.0)
        val rate1 = estimator.record(1_000_000L, 1.0)
        assertEquals(1_000_000.0, rate1, 0.01)
        val rate2 = estimator.record(3_000_000L, 2.0)
        assertEquals(1_500_000.0, rate2, 0.01)

        assertEquals("45s left", DownloadFormatting.formatETA(45.0))
        assertEquals("2m left", DownloadFormatting.formatETA(120.0))
        assertEquals("2m 15s left", DownloadFormatting.formatETA(135.0))
        assertEquals("1h 5m left", DownloadFormatting.formatETA(3900.0))
    }

    @Test
    fun sha256VerifierMatchesKnownVector() {
        val expected = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
        assertTrue(Sha256Verifier.isValidSha256Hex(expected))
        assertFalse(Sha256Verifier.isValidSha256Hex("not-a-hash"))
        assertEquals(expected, Sha256Verifier.hexDigest("hello".encodeToByteArray()))
        assertTrue(Sha256Verifier.verify("hello".encodeToByteArray(), expected))
        assertFalse(Sha256Verifier.verify("world".encodeToByteArray(), expected))
    }
}
