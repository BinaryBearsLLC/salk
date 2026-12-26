import AVFoundation
import Foundation
import SalkCore
import os

/// Full-duplex local audio I/O service backed by `AVAudioEngine`, `AVAudioConverter`,
/// and `AVAudioPlayerNode`.
///
/// - Captures microphone audio resampled to 16 kHz mono signed 16-bit PCM alongside
///   live normalized RMS signal levels for the voice waveform.
/// - Streams synthesized Float32 PCM buffers at each model's dynamic sample rate with
///   instantaneous barge-in cancellation (`stopPlaybackImmediately()`).
/// - Manages `AVAudioSession` (`.playAndRecord`, speaker + Bluetooth HFP routing,
///   interruptions, and route changes) cleanly under Swift 6 strict concurrency.
public actor AudioPipelineService: AudioPipelineProtocol {
    private let controller: AudioEngineController

    public init() {
        self.controller = AudioEngineController()
    }

    public func requestMicrophonePermission() async -> Bool {
        #if os(iOS)
        switch AVAudioApplication.shared.recordPermission {
        case .granted:
            return true
        case .denied:
            return false
        case .undetermined:
            return await AVAudioApplication.requestRecordPermission()
        @unknown default:
            return false
        }
        #else
        return true
        #endif
    }

    public func startCapture() async throws -> AsyncThrowingStream<AudioCaptureChunk, Error> {
        let granted = await requestMicrophonePermission()
        guard granted else {
            throw SalkRuntimeError.audioPermissionDenied
        }
        return try controller.startCapture()
    }

    public func stopCapture() async {
        controller.stopCapture()
    }

    public func enqueuePlayback(_ chunk: TTSAudioChunk) async throws {
        try controller.enqueuePlayback(chunk)
    }

    public func waitForPlaybackCompletion() async {
        await controller.waitForPlaybackCompletion()
    }

    public func stopPlaybackImmediately() async {
        controller.stopPlaybackImmediately()
    }

    public func setSpeakerMuted(_ muted: Bool) async {
        controller.setSpeakerMuted(muted)
    }

    public func isSpeakerMuted() async -> Bool {
        controller.isSpeakerMuted()
    }

    public func deactivateSession() async {
        controller.deactivateSession()
    }
}

// MARK: - Dedicated Core Audio Engine Controller

private final class AudioEngineController: @unchecked Sendable {
    private static let logger = Logger(subsystem: "com.binarybears.salk", category: "AudioPipeline")

    private struct MutableState: Sendable {
        var speakerMuted = false
        var pendingPlaybackBuffers = 0
        var playbackWaiters: [CheckedContinuation<Void, Never>] = []
        var captureContinuation: AsyncThrowingStream<AudioCaptureChunk, Error>.Continuation?
        var captureStartUptime: TimeInterval = 0
    }

    private let engineQueue = DispatchQueue(label: "com.binarybears.salk.audio-engine", qos: .userInteractive)
    private let stateLock = OSAllocatedUnfairLock(initialState: MutableState())

    private let engine = AVAudioEngine()
    private let playerNode = AVAudioPlayerNode()

    private var playerAttached = false
    private var connectedPlaybackSampleRate: Double?
    private var connectedPlaybackChannels: AVAudioChannelCount?
    private var needsGraphReconnect = false
    private var isCaptureTapInstalled = false
    private var tapGeneration: UInt64 = 0
    private var isSessionActive = false

    #if os(iOS)
    private var interruptionObserver: NSObjectProtocol?
    private var routeChangeObserver: NSObjectProtocol?
    #endif
    private var configChangeObserver: NSObjectProtocol?

    init() {
        setupSessionObservers()
    }

    deinit {
        removeSessionObservers()
        stopCapture()
        stopPlaybackImmediately()
        engineQueue.sync {
            if engine.isRunning {
                engine.stop()
            }
        }
    }

    // MARK: - Capture (16 kHz Mono Int16 PCM + RMS)

    func startCapture() throws -> AsyncThrowingStream<AudioCaptureChunk, Error> {
        let (stream, continuation) = AsyncThrowingStream.makeStream(
            of: AudioCaptureChunk.self,
            throwing: Error.self
        )

        // Finish any prior capture stream and stop any lingering playback before acquiring engineQueue.
        stopCapture()
        stopPlaybackImmediately()

        var installedGeneration: UInt64 = 0
        do {
            try engineQueue.sync {
                try configureAndActivateSessionLocked()

                // Remove any previous capture tap, stop playerNode cleanly, and stop engine before mutating graph.
                if isCaptureTapInstalled {
                    engine.inputNode.removeTap(onBus: 0)
                    isCaptureTapInstalled = false
                }
                if playerAttached, playerNode.engine === engine {
                    playerNode.stop()
                    playerNode.reset()
                }
                if engine.isRunning {
                    engine.stop()
                }

                stateLock.withLock { state in
                    state.captureContinuation = continuation
                    state.captureStartUptime = ProcessInfo.processInfo.systemUptime
                }

                let inputNode = engine.inputNode
                let inputFormat = inputNode.outputFormat(forBus: 0)
                guard inputFormat.sampleRate > 0, inputFormat.channelCount > 0 else {
                    throw SalkRuntimeError.audioSessionFailed(reason: "Microphone input format is unavailable.")
                }

                guard let targetFormat = AVAudioFormat(
                    commonFormat: .pcmFormatInt16,
                    sampleRate: 16_000,
                    channels: 1,
                    interleaved: true
                ) else {
                    throw SalkRuntimeError.audioSessionFailed(reason: "Unable to create 16 kHz PCM capture format.")
                }

                guard let resampler = TapResampler(inputFormat: inputFormat, targetFormat: targetFormat) else {
                    throw SalkRuntimeError.audioSessionFailed(
                        reason: "Unable to create audio resampler from \(Int(inputFormat.sampleRate)) Hz to 16000 Hz."
                    )
                }

                let startUptime = ProcessInfo.processInfo.systemUptime
                tapGeneration &+= 1
                installedGeneration = tapGeneration

                inputNode.installTap(onBus: 0, bufferSize: 1024, format: inputFormat) { buffer, _ in
                    guard let (pcmData, scaledRMS) = resampler.convertToPCM16kAndRMS(buffer) else {
                        return
                    }
                    let timestamp = max(0, ProcessInfo.processInfo.systemUptime - startUptime)
                    continuation.yield(
                        AudioCaptureChunk(
                            pcm16kMonoInt16: pcmData,
                            rmsLevel: scaledRMS,
                            timestamp: timestamp
                        )
                    )
                }
                isCaptureTapInstalled = true

                try ensureEngineRunningLocked()
            }
        } catch {
            stateLock.withLock { state in
                state.captureContinuation = nil
            }
            continuation.finish(throwing: error)
            throw error
        }

        let capturedGen = installedGeneration
        continuation.onTermination = { [weak self] _ in
            guard let self else { return }
            self.engineQueue.async {
                if self.tapGeneration == capturedGen, self.isCaptureTapInstalled {
                    self.engine.inputNode.removeTap(onBus: 0)
                    self.isCaptureTapInstalled = false
                    let hasPendingPlayback = self.stateLock.withLock { $0.pendingPlaybackBuffers > 0 }
                    if !hasPendingPlayback {
                        if self.playerAttached, self.playerNode.engine === self.engine {
                            self.playerNode.stop()
                            self.playerNode.reset()
                        }
                        if self.engine.isRunning {
                            self.engine.stop()
                        }
                    }
                }
            }
            self.stateLock.withLock { state in
                state.captureContinuation = nil
            }
        }

        return stream
    }

    func stopCapture() {
        engineQueue.sync {
            tapGeneration &+= 1
            if isCaptureTapInstalled {
                engine.inputNode.removeTap(onBus: 0)
                isCaptureTapInstalled = false
            }
            let hasPendingPlayback = stateLock.withLock { $0.pendingPlaybackBuffers > 0 }
            if !hasPendingPlayback {
                if playerAttached, playerNode.engine === engine {
                    playerNode.stop()
                    playerNode.reset()
                }
                if engine.isRunning {
                    engine.stop()
                }
            }
        }
        let active = stateLock.withLock { state -> AsyncThrowingStream<AudioCaptureChunk, Error>.Continuation? in
            let current = state.captureContinuation
            state.captureContinuation = nil
            return current
        }
        active?.finish()
    }

    // MARK: - Playback (Dynamic Sample-Rate Streaming + Instant Barge-In)

    func enqueuePlayback(_ chunk: TTSAudioChunk) throws {
        guard !chunk.samples.isEmpty else { return }
        if stateLock.withLock({ $0.speakerMuted }) {
            return
        }

        try engineQueue.sync {
            try configureAndActivateSessionLocked()
            #if os(iOS)
            applySpeakerRouteIfNoExternalOutputLocked(AVAudioSession.sharedInstance())
            #endif

            let sampleRate = Double(chunk.sampleRate)
            let channelCount = AVAudioChannelCount(max(1, chunk.channels))
            guard let format = AVAudioFormat(
                standardFormatWithSampleRate: sampleRate,
                channels: channelCount
            ) else {
                throw SalkRuntimeError.audioSessionFailed(
                    reason: "Unsupported playback format (\(chunk.sampleRate) Hz, \(chunk.channels) ch)."
                )
            }

            try ensurePlayerConnectedLocked(format: format)
            try ensureEngineRunningLocked()

            let frameCount = AVAudioFrameCount(chunk.samples.count / max(1, chunk.channels))
            guard frameCount > 0,
                  let pcmBuffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: frameCount),
                  let floatChannels = pcmBuffer.floatChannelData
            else { return }

            // Normalize quiet TTS output (e.g. Supertonic 3 ~0.41 peak) cleanly up to ~0.90 peak
            // with a smooth tanh soft-limiter ceiling at 0.95 so playback is loud and crisp without clipping.
            var rawPeak: Float = 0
            for s in chunk.samples {
                let a = abs(s)
                if a > rawPeak { rawPeak = a }
            }
            let gain: Float = rawPeak > 0.005 ? min(2.2, 0.90 / rawPeak) : 1.0
            var normalizedPeak: Float = 0

            @inline(__always)
            func applyGainAndSoftLimit(_ sample: Float) -> Float {
                let amplified = sample * gain
                let mag = abs(amplified)
                let limited: Float
                if mag <= 0.85 {
                    limited = amplified
                } else {
                    let excess = (mag - 0.85) / 0.10
                    let shaped = 0.85 + 0.10 * Float(tanh(Double(excess)))
                    limited = amplified >= 0 ? min(0.95, shaped) : max(-0.95, -shaped)
                }
                let outAbs = abs(limited)
                if outAbs > normalizedPeak { normalizedPeak = outAbs }
                return limited
            }

            pcmBuffer.frameLength = frameCount
            if chunk.channels == 1 {
                let dst = floatChannels[0]
                for frame in 0..<Int(frameCount) {
                    dst[frame] = applyGainAndSoftLimit(chunk.samples[frame])
                }
            } else {
                let channels = Int(channelCount)
                for frame in 0..<Int(frameCount) {
                    for ch in 0..<channels {
                        floatChannels[ch][frame] = applyGainAndSoftLimit(chunk.samples[frame * channels + ch])
                    }
                }
            }

            // Re-verify engine state right before scheduling & calling `playerNode.play()` so
            // `AVAudioPlayerNodeImpl::StartImpl` can never throw an Obj-C NSException if iOS
            // stopped the engine during route/session reconfiguration.
            if !engine.isRunning {
                try ensureEngineRunningLocked()
            }
            guard playerAttached, playerNode.engine === engine, engine.isRunning else {
                throw SalkRuntimeError.audioSessionFailed(reason: "Audio playback engine is not running.")
            }

            let (isMuted, wasIdle) = stateLock.withLock { state -> (Bool, Bool) in
                if state.speakerMuted { return (true, false) }
                let idle = state.pendingPlaybackBuffers == 0
                state.pendingPlaybackBuffers += 1
                return (false, idle)
            }
            guard !isMuted else { return }

            // Reset playerNode when starting a fresh playback turn so AVAudioPlayerNode never
            // stays stalled after an earlier capture/engine restart cycle.
            if wasIdle {
                playerNode.stop()
            }
            playerNode.volume = 1.0
            playerNode.scheduleBuffer(pcmBuffer, completionCallbackType: .dataPlayedBack) { [weak self] _ in
                self?.handlePlaybackBufferCompleted()
            }

            if wasIdle || !playerNode.isPlaying {
                playerNode.play()
            }

            #if os(iOS)
            let routeOutputs = AVAudioSession.sharedInstance().currentRoute.outputs
                .map(\.portType.rawValue)
                .joined(separator: ",")
            #else
            let routeOutputs = "default"
            #endif
            Self.logger.info(
                "enqueuePlayback route=\(routeOutputs, privacy: .public) rate=\(chunk.sampleRate) frames=\(frameCount) rawPeak=\(String(format: "%.3f", rawPeak), privacy: .public) gain=\(String(format: "%.2f", gain), privacy: .public) normPeak=\(String(format: "%.3f", normalizedPeak), privacy: .public) wasIdle=\(wasIdle)"
            )
        }
    }

    func waitForPlaybackCompletion() async {
        await withCheckedContinuation { continuation in
            let shouldResumeImmediately = stateLock.withLock { state -> Bool in
                if state.pendingPlaybackBuffers <= 0 || state.speakerMuted {
                    return true
                }
                state.playbackWaiters.append(continuation)
                return false
            }
            if shouldResumeImmediately {
                continuation.resume()
            }
        }
    }

    func stopPlaybackImmediately() {
        engineQueue.sync {
            if playerAttached, playerNode.engine === engine {
                playerNode.stop()
                playerNode.reset()
            }
        }
        drainPlaybackWaiters()
    }

    func setSpeakerMuted(_ muted: Bool) {
        stateLock.withLock { $0.speakerMuted = muted }
        engineQueue.sync {
            if playerAttached, playerNode.engine === engine {
                playerNode.volume = muted ? 0.0 : 1.0
                if muted {
                    playerNode.stop()
                    playerNode.reset()
                }
            }
        }
        if muted {
            drainPlaybackWaiters()
        }
    }

    func isSpeakerMuted() -> Bool {
        stateLock.withLock { $0.speakerMuted }
    }

    func deactivateSession() {
        stopCapture()
        stopPlaybackImmediately()
        engineQueue.sync {
            if engine.isRunning {
                engine.stop()
            }
            needsGraphReconnect = true
            #if os(iOS)
            if isSessionActive {
                try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
                isSessionActive = false
            }
            #else
            isSessionActive = false
            #endif
        }
    }

    // MARK: - Private Audio Session & Engine Helpers

    private func handlePlaybackBufferCompleted() {
        let (waiters, reachedZero) = stateLock.withLock { state -> ([CheckedContinuation<Void, Never>], Bool) in
            state.pendingPlaybackBuffers = max(0, state.pendingPlaybackBuffers - 1)
            guard state.pendingPlaybackBuffers == 0 else { return ([], false) }
            let pending = state.playbackWaiters
            state.playbackWaiters.removeAll()
            return (pending, true)
        }
        for waiter in waiters {
            waiter.resume()
        }
        if reachedZero {
            engineQueue.async { [weak self] in
                guard let self else { return }
                // Re-check under lock so a newly enqueued chunk is never interrupted.
                let stillIdle = self.stateLock.withLock { $0.pendingPlaybackBuffers == 0 }
                if stillIdle, self.playerAttached, self.playerNode.engine === self.engine, self.playerNode.isPlaying {
                    self.playerNode.stop()
                }
            }
        }
    }

    private func drainPlaybackWaiters() {
        let waiters = stateLock.withLock { state -> [CheckedContinuation<Void, Never>] in
            state.pendingPlaybackBuffers = 0
            let pending = state.playbackWaiters
            state.playbackWaiters.removeAll()
            return pending
        }
        for waiter in waiters {
            waiter.resume()
        }
    }

    private func configureAndActivateSessionLocked() throws {
        #if os(iOS)
        guard !isSessionActive else { return }
        let session = AVAudioSession.sharedInstance()
        #if compiler(>=6.2)
        let bluetoothOption: AVAudioSession.CategoryOptions = .allowBluetoothHFP
        #else
        let bluetoothOption: AVAudioSession.CategoryOptions = .allowBluetooth
        #endif

        do {
            // Use `.default` mode (NOT `.voiceChat`, which routes audio to the quiet earpiece
            // receiver and applies ~15-20 dB VoIP ducking!) with `.defaultToSpeaker`, Bluetooth HFP,
            // and Bluetooth A2DP so Salk speaks at full loudspeaker volume and respects headphones.
            try session.setCategory(
                .playAndRecord,
                mode: .default,
                options: [.defaultToSpeaker, bluetoothOption, .allowBluetoothA2DP]
            )
            try session.setActive(true, options: [])
            applySpeakerRouteIfNoExternalOutputLocked(session)
            isSessionActive = true
        } catch {
            throw SalkRuntimeError.audioSessionFailed(reason: error.localizedDescription)
        }
        #else
        isSessionActive = true
        #endif
    }

    #if os(iOS)
    private func applySpeakerRouteIfNoExternalOutputLocked(_ session: AVAudioSession) {
        let outputs = session.currentRoute.outputs
        let hasExternalOutput = outputs.contains { output in
            output.portType != .builtInReceiver && output.portType != .builtInSpeaker
        }
        if !hasExternalOutput {
            try? session.overrideOutputAudioPort(.speaker)
        }
    }
    #endif

    private func ensurePlayerConnectedLocked(format: AVAudioFormat) throws {
        let formatChanged = connectedPlaybackSampleRate != format.sampleRate
            || connectedPlaybackChannels != format.channelCount
        let mustAttach = !playerAttached || playerNode.engine !== engine

        guard mustAttach || formatChanged || needsGraphReconnect else { return }

        // Never mutate the AVAudioEngine graph while running; doing so invalidates the underlying
        // AUGraph and causes `AVAudioPlayerNode.play()` to throw an uncatchable Obj-C NSException.
        if playerAttached, playerNode.engine === engine, playerNode.isPlaying {
            playerNode.stop()
        }
        if engine.isRunning {
            engine.stop()
        }

        if mustAttach {
            engine.attach(playerNode)
            playerAttached = true
        }
        if connectedPlaybackSampleRate != nil {
            engine.disconnectNodeOutput(playerNode)
        }
        engine.connect(playerNode, to: engine.mainMixerNode, format: format)
        connectedPlaybackSampleRate = format.sampleRate
        connectedPlaybackChannels = format.channelCount
        needsGraphReconnect = false
        engine.prepare()
    }

    private func ensureEngineRunningLocked() throws {
        guard !engine.isRunning else { return }
        engine.prepare()
        do {
            try engine.start()
        } catch {
            throw SalkRuntimeError.audioSessionFailed(reason: "AVAudioEngine failed to start: \(error.localizedDescription)")
        }
    }

    private func setupSessionObservers() {
        configChangeObserver = NotificationCenter.default.addObserver(
            forName: .AVAudioEngineConfigurationChange,
            object: engine,
            queue: nil
        ) { [weak self] _ in
            guard let self else { return }
            self.engineQueue.async {
                self.needsGraphReconnect = true
                self.connectedPlaybackSampleRate = nil
                self.connectedPlaybackChannels = nil
            }
        }

        #if os(iOS)
        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: AVAudioSession.sharedInstance(),
            queue: nil
        ) { [weak self] notification in
            guard let self,
                  let typeRaw = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                  let type = AVAudioSession.InterruptionType(rawValue: typeRaw)
            else { return }

            switch type {
            case .began:
                self.stopCapture()
                self.stopPlaybackImmediately()
                self.engineQueue.async {
                    if self.engine.isRunning {
                        self.engine.pause()
                    }
                    self.isSessionActive = false
                    self.needsGraphReconnect = true
                }
            case .ended:
                self.engineQueue.async {
                    self.isSessionActive = false
                    self.needsGraphReconnect = true
                }
            @unknown default:
                break
            }
        }

        routeChangeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: AVAudioSession.sharedInstance(),
            queue: nil
        ) { [weak self] notification in
            guard let self,
                  let reasonRaw = notification.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
                  let reason = AVAudioSession.RouteChangeReason(rawValue: reasonRaw)
            else { return }

            if reason == .oldDeviceUnavailable {
                // Stop playback immediately when headphones/Bluetooth disconnect.
                self.stopPlaybackImmediately()
            }
        }
        #endif
    }

    private func removeSessionObservers() {
        if let configChangeObserver {
            NotificationCenter.default.removeObserver(configChangeObserver)
            self.configChangeObserver = nil
        }
        #if os(iOS)
        if let interruptionObserver {
            NotificationCenter.default.removeObserver(interruptionObserver)
            self.interruptionObserver = nil
        }
        if let routeChangeObserver {
            NotificationCenter.default.removeObserver(routeChangeObserver)
            self.routeChangeObserver = nil
        }
        #endif
    }
}

/// Encapsulates `AVAudioConverter` and `AVAudioFormat` for serial real-time tap invocation
/// without non-Sendable capture warnings under Swift 6 strict concurrency.
private final class TapResampler: @unchecked Sendable {
    private let converter: AVAudioConverter
    private let targetFormat: AVAudioFormat
    private let ratio: Double

    init?(inputFormat: AVAudioFormat, targetFormat: AVAudioFormat) {
        guard inputFormat.sampleRate > 0,
              let converter = AVAudioConverter(from: inputFormat, to: targetFormat)
        else { return nil }
        self.converter = converter
        self.targetFormat = targetFormat
        self.ratio = targetFormat.sampleRate / inputFormat.sampleRate
    }

    func convertToPCM16kAndRMS(_ buffer: AVAudioPCMBuffer) -> (Data, Float)? {
        guard buffer.frameLength > 0 else { return nil }

        let outputFrameCapacity = max(
            AVAudioFrameCount(1),
            AVAudioFrameCount(ceil(Double(buffer.frameLength) * ratio)) + 16
        )
        guard let convertedBuffer = AVAudioPCMBuffer(
            pcmFormat: targetFormat,
            frameCapacity: outputFrameCapacity
        ) else { return nil }

        var conversionError: NSError?
        let inputState = OSAllocatedUnfairLock(initialState: false)
        let bufferBox = UncheckedAudioBufferBox(buffer: buffer)
        let status = converter.convert(to: convertedBuffer, error: &conversionError) { _, outStatus in
            let alreadySupplied = inputState.withLock { supplied -> Bool in
                if supplied { return true }
                supplied = true
                return false
            }
            if alreadySupplied {
                outStatus.pointee = .noDataNow
                return nil
            }
            outStatus.pointee = .haveData
            return bufferBox.buffer
        }

        guard status != .error,
              conversionError == nil,
              convertedBuffer.frameLength > 0,
              let int16Ptr = convertedBuffer.int16ChannelData?[0]
        else { return nil }

        let frameCount = Int(convertedBuffer.frameLength)
        let byteCount = frameCount * MemoryLayout<Int16>.size
        let pcmData = Data(bytes: int16Ptr, count: byteCount)

        var sumSquares: Double = 0
        for i in 0..<frameCount {
            let normalized = Double(int16Ptr[i]) / 32768.0
            sumSquares += normalized * normalized
        }
        let rms = sqrt(sumSquares / Double(max(1, frameCount)))
        let scaledRMS = Float(min(1.0, max(0.0, rms * 3.5)))
        return (pcmData, scaledRMS)
    }
}

private struct UncheckedAudioBufferBox: @unchecked Sendable {
    let buffer: AVAudioPCMBuffer
}


