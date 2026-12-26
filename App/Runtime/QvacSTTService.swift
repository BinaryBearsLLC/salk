import Foundation
import QvacSDK
import SalkCore
import os

/// On-device Speech-to-Text service backed by QVAC `parakeet-transcription`.
///
/// Supports `PARAKEET_TRANSCRIBEPSY_250M_EU_Q8_0` (with automatic Core ML Apple Neural Engine
/// bundle staging on iOS 18+ and English trunk routing) as well as `PARAKEET_TRANSCRIBEPSY2_250M_Q8_0`,
/// exposing both single-shot and duplex VAD streaming transcription.
public actor QvacSTTService: STTRuntimeProtocol {
    private let runtimeActor: QvacRuntimeActor
    private let modelStore: QvacModelStore

    private var loadedCatalogModelID: String?
    private var loadedRuntimeModelID: String?
    private var lastEncoderUsedCoreML: Bool?
    private var lastDecoderUsedCoreML: Bool?

    public init(
        runtimeActor: QvacRuntimeActor,
        modelStore: QvacModelStore
    ) {
        self.runtimeActor = runtimeActor
        self.modelStore = modelStore
    }

    // MARK: - STTRuntimeProtocol

    public func loadedSTTModelID() async -> String? {
        loadedCatalogModelID
    }

    public func lastCoreMLDiagnostics() async -> (encoder: Bool?, decoder: Bool?) {
        (lastEncoderUsedCoreML, lastDecoderUsedCoreML)
    }

    public func loadSTTModel(_ model: ModelDescriptor) async throws {
        guard await modelStore.isInstalled(modelID: model.id) else {
            throw SalkRuntimeError.modelNotInstalled(modelID: model.id)
        }

        if loadedCatalogModelID == model.id, loadedRuntimeModelID != nil {
            return
        }

        if loadedRuntimeModelID != nil {
            await unloadSTTModel()
        }

        let client = try await runtimeActor.ensureClient()
        // Run Parakeet GGML ops on CPU/AMX (`useGpu: false`) with bounded threads so STT never
        // competes with the active Chat LLM's Metal residency set or triggers `MTLCompilerService`
        // XPC Jetsam kills on 8 GB iPhones (Core ML ANE encoder sidecar still runs when available).
        let sttThreads = min(4, max(2, ProcessInfo.processInfo.processorCount / 2))
        let config = LoadModelSrcRequestParakeetTranscriptionModelConfig(
            threads: sttThreads,
            useGpu: false,
            sampleRate: 16_000,
            channels: 1,
            streaming: true,
            streamingChunkMs: 640,
            streamingEmitPartials: true,
            streamingEnergyVad: true,
            language: model.defaultLanguage ?? "en"
        )
        let loadRequest = LoadModelRequest.loadModelSrcRequest(
            .parakeetTranscription(
                LoadModelSrcRequestParakeetTranscription(
                    modelSrc: model.src,
                    modelName: model.qvacConstantName,
                    sha256Checksum: model.sha256Checksum.isEmpty ? nil : model.sha256Checksum,
                    requireSecureTransport: true,
                    modelFitPolicy: .log,
                    modelConfig: config
                )
            )
        )

        do {
            let runtimeModelID = try await client.models.load(loadRequest)
            loadedCatalogModelID = model.id
            loadedRuntimeModelID = runtimeModelID
            await runtimeActor.recordError(nil)
        } catch {
            let mapped = QvacErrorMapper.map(error, context: .modelLoad(modelID: model.id))
            await runtimeActor.recordError(mapped.localizedDescription)
            throw mapped
        }
    }

    public func unloadSTTModel() async {
        guard let runtimeModelID = loadedRuntimeModelID else {
            loadedCatalogModelID = nil
            return
        }
        loadedCatalogModelID = nil
        loadedRuntimeModelID = nil

        if let client = await runtimeActor.currentClientIfRunning() {
            _ = try? await client.models.unload(runtimeModelID)
        }
    }

    public func transcribe(pcm16kMonoInt16: Data, language: String) async throws -> STTTranscriptionResult {
        guard !pcm16kMonoInt16.isEmpty else {
            return STTTranscriptionResult(
                text: "",
                language: language,
                durationMs: 0,
                encoderUsedCoreML: lastEncoderUsedCoreML ?? false,
                decoderUsedCoreML: lastDecoderUsedCoreML ?? false
            )
        }

        let tempURL = FileManager.default.temporaryDirectory
            .appendingPathComponent("salk-stt-\(UUID().uuidString).wav")
        let wavData = Self.encodeWAV(pcm16kMonoInt16: pcm16kMonoInt16, sampleRate: 16_000, channels: 1)
        do {
            try wavData.write(to: tempURL, options: [.atomic])
        } catch {
            throw SalkRuntimeError.transcriptionFailed(reason: "Failed to stage local audio buffer: \(error.localizedDescription)")
        }
        defer { try? FileManager.default.removeItem(at: tempURL) }

        return try await transcribeAudioFile(at: tempURL, language: language)
    }

    public func transcribeAudioFile(at url: URL, language: String) async throws -> STTTranscriptionResult {
        let runtimeModelID = try await ensureLoadedRuntimeModelID()
        let client = try await runtimeActor.ensureClient()
        let startTime = Date()

        do {
            // Keep `metadata: true` so QVAC 0.28.0's JS worker takes its null-safe segment filter
            // (`carriesSegment`) instead of calling `e.text.includes` on non-text Parakeet frames.
            let response = try await client.speech.transcribe(
                modelId: runtimeModelID,
                audio: .file(url),
                prompt: nil,
                metadata: true
            )

            let elapsedMs = Date().timeIntervalSince(startTime) * 1000.0
            let stats = response.stats
            let encoderCoreML = Self.flagFromStats(stats?.encoderUsedCoreml ?? stats?.encoderOnCoreml)
            let decoderCoreML = Self.flagFromStats(stats?.decoderUsedCoreml)
            recordCoreMLDiagnostics(encoder: encoderCoreML, decoder: decoderCoreML)

            let durationMs = stats?.totalWallMs
                ?? (stats?.totalTime.map { $0 * 1000.0 })
                ?? elapsedMs
            let directText = response.text.trimmingCharacters(in: .whitespacesAndNewlines)
            let text = directText.isEmpty ? Self.assembleText(from: response.segments) : directText

            return STTTranscriptionResult(
                text: text,
                language: language,
                durationMs: durationMs,
                encoderUsedCoreML: encoderCoreML ?? false,
                decoderUsedCoreML: decoderCoreML ?? false
            )
        } catch {
            let mapped = QvacErrorMapper.map(error, context: .transcription)
            await runtimeActor.recordError(mapped.localizedDescription)
            throw mapped
        }
    }

    public func startStreamingSession(
        language: String,
        endOfTurnSilenceMs: Int
    ) async throws -> any STTStreamingSessionProtocol {
        let runtimeModelID = try await ensureLoadedRuntimeModelID()
        let client = try await runtimeActor.ensureClient()

        let parakeetConfig = TranscribeStreamRequestParakeetStreamingConfig(
            chunkMs: 640,
            emitPartials: true,
            emitEnergyVad: true
        )
        let session = client.speech.transcribeSession(
            modelId: runtimeModelID,
            prompt: nil,
            metadata: true,
            emitVadEvents: true,
            endOfTurnSilenceMs: endOfTurnSilenceMs,
            parakeetStreamingConfig: parakeetConfig
        )

        return QvacSTTStreamingSession(
            session: session,
            runtimeActor: runtimeActor,
            language: language,
            onDiagnostics: { [weak self] encoder, decoder in
                await self?.recordCoreMLDiagnostics(encoder: encoder, decoder: decoder)
            },
            fallbackTranscribe: { [weak self] pcm, lang in
                guard let self else { return "" }
                return (try? await self.transcribe(pcm16kMonoInt16: pcm, language: lang).text) ?? ""
            }
        )
    }

    // MARK: - Internal Helpers

    private func ensureLoadedRuntimeModelID() async throws -> String {
        if let loadedRuntimeModelID {
            return loadedRuntimeModelID
        }
        let defaultModel = ModelCatalog.defaultSTTModel
        try await loadSTTModel(defaultModel)
        guard let runtimeModelID = loadedRuntimeModelID else {
            throw SalkRuntimeError.modelNotInstalled(modelID: defaultModel.id)
        }
        return runtimeModelID
    }

    func recordCoreMLDiagnostics(encoder: Bool?, decoder: Bool?) {
        if let encoder {
            lastEncoderUsedCoreML = encoder
        }
        if let decoder {
            lastDecoderUsedCoreML = decoder
        }
    }

    static func assembleText(from segments: [QvacTranscriptionSegment]) -> String {
        var accumulated = ""
        var lastId: Double?
        var lastEndMs: Double = -1
        for segment in segments {
            let raw = segment.text
            guard !raw.isEmpty else { continue }
            if accumulated.isEmpty {
                guard !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
                accumulated = raw
            } else if segment.append {
                // Parakeet BPE subwords already encode word-leading spaces; concatenate raw pieces directly.
                accumulated += raw
            } else if !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                if let prevId = lastId, segment.id != prevId, segment.startMs >= lastEndMs, lastEndMs > 0 {
                    if !accumulated.hasSuffix(" ") && !raw.hasPrefix(" ") {
                        accumulated += " "
                    }
                    accumulated += raw
                } else {
                    accumulated = raw
                }
            }
            lastId = segment.id
            lastEndMs = max(lastEndMs, segment.endMs)
        }
        return accumulated.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    static func flagFromStats(_ value: Double?) -> Bool? {
        guard let value else { return nil }
        return value > 0
    }

    /// Wraps raw 16 kHz mono signed 16-bit little-endian PCM into a standard 44-byte RIFF WAVE container.
    private static func encodeWAV(pcm16kMonoInt16 pcm: Data, sampleRate: UInt32, channels: UInt16) -> Data {
        let bitsPerSample: UInt16 = 16
        let byteRate = sampleRate * UInt32(channels) * UInt32(bitsPerSample / 8)
        let blockAlign = channels * (bitsPerSample / 8)
        let dataSize = UInt32(min(pcm.count, Int(UInt32.max - 36)))
        let chunkSize = 36 + dataSize

        var header = Data(capacity: 44 + pcm.count)
        header.append(contentsOf: "RIFF".utf8)
        header.append(contentsOf: withUnsafeBytes(of: chunkSize.littleEndian) { Array($0) })
        header.append(contentsOf: "WAVE".utf8)
        header.append(contentsOf: "fmt ".utf8)
        header.append(contentsOf: withUnsafeBytes(of: UInt32(16).littleEndian) { Array($0) })
        header.append(contentsOf: withUnsafeBytes(of: UInt16(1).littleEndian) { Array($0) }) // PCM
        header.append(contentsOf: withUnsafeBytes(of: channels.littleEndian) { Array($0) })
        header.append(contentsOf: withUnsafeBytes(of: sampleRate.littleEndian) { Array($0) })
        header.append(contentsOf: withUnsafeBytes(of: byteRate.littleEndian) { Array($0) })
        header.append(contentsOf: withUnsafeBytes(of: blockAlign.littleEndian) { Array($0) })
        header.append(contentsOf: withUnsafeBytes(of: bitsPerSample.littleEndian) { Array($0) })
        header.append(contentsOf: "data".utf8)
        header.append(contentsOf: withUnsafeBytes(of: dataSize.littleEndian) { Array($0) })
        header.append(pcm)
        return header
    }
}

// MARK: - Duplex Streaming STT Session

private final class QvacSTTStreamingSession: STTStreamingSessionProtocol, Sendable {
    let events: AsyncThrowingStream<STTStreamEvent, Error>

    private static let maxFallbackPcmBytes = 1_048_576 // ~32 s at 16 kHz mono Int16

    private let session: QvacStreamSession<QvacTranscriptionEvent, TranscribeResponseStats>
    private let runtimeActor: QvacRuntimeActor
    private let capturedPCM = OSAllocatedUnfairLock(initialState: Data())
    private let pumpTask: Task<Void, Never>

    init(
        session: QvacStreamSession<QvacTranscriptionEvent, TranscribeResponseStats>,
        runtimeActor: QvacRuntimeActor,
        language: String,
        onDiagnostics: @escaping @Sendable (Bool?, Bool?) async -> Void,
        fallbackTranscribe: @escaping @Sendable (Data, String) async -> String
    ) {
        self.session = session
        self.runtimeActor = runtimeActor

        let (stream, continuation) = AsyncThrowingStream.makeStream(
            of: STTStreamEvent.self,
            throwing: Error.self
        )
        self.events = stream

        let pcmStore = self.capturedPCM
        let startTime = Date()
        let pump = Task {
            var accumulatedText = ""
            var lastSegmentId: Double?
            var lastSegmentEndMs: Double = -1
            var isSpeaking = false

            do {
                for try await event in session {
                    if Task.isCancelled {
                        continuation.finish()
                        return
                    }

                    switch event {
                    case .vad(let vad):
                        if vad.speaking, !isSpeaking {
                            isSpeaking = true
                            continuation.yield(.speechStarted)
                        } else if !vad.speaking, isSpeaking {
                            isSpeaking = false
                            continuation.yield(.speechEnded)
                        }

                    case .endOfTurn:
                        if isSpeaking {
                            isSpeaking = false
                        }
                        continuation.yield(.speechEnded)

                    case .text(let piece):
                        let trimmed = piece.trimmingCharacters(in: .whitespacesAndNewlines)
                        guard !trimmed.isEmpty else { continue }
                        if accumulatedText.isEmpty {
                            accumulatedText = trimmed
                        } else if trimmed.hasPrefix(accumulatedText) {
                            accumulatedText = trimmed
                        } else {
                            accumulatedText += " " + trimmed
                        }
                        continuation.yield(.partial(accumulatedText))

                    case .segment(let segment):
                        let raw = segment.text
                        guard !raw.isEmpty else { continue }
                        if accumulatedText.isEmpty {
                            guard !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
                            accumulatedText = raw
                        } else if segment.append {
                            accumulatedText += raw
                        } else if !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            if let prevId = lastSegmentId,
                               segment.id != prevId,
                               segment.startMs >= lastSegmentEndMs,
                               lastSegmentEndMs > 0
                            {
                                if !accumulatedText.hasSuffix(" ") && !raw.hasPrefix(" ") {
                                    accumulatedText += " "
                                }
                                accumulatedText += raw
                            } else {
                                accumulatedText = raw
                            }
                        }
                        lastSegmentId = segment.id
                        lastSegmentEndMs = max(lastSegmentEndMs, segment.endMs)
                        let cleaned = accumulatedText.trimmingCharacters(in: .whitespacesAndNewlines)
                        if !cleaned.isEmpty {
                            continuation.yield(.partial(cleaned))
                        }
                    }
                }

                let stats = session.stats
                let encoderCoreML = QvacSTTService.flagFromStats(stats?.encoderUsedCoreml ?? stats?.encoderOnCoreml)
                let decoderCoreML = QvacSTTService.flagFromStats(stats?.decoderUsedCoreml)
                await onDiagnostics(encoderCoreML, decoderCoreML)

                var finalText = accumulatedText.trimmingCharacters(in: .whitespacesAndNewlines)
                if finalText.isEmpty {
                    let buffered = pcmStore.withLock { $0 }
                    if buffered.count >= 6_400 { // >= 0.2s of audio
                        let recovered = await fallbackTranscribe(buffered, language)
                            .trimmingCharacters(in: .whitespacesAndNewlines)
                        if !recovered.isEmpty {
                            finalText = recovered
                        }
                    }
                }

                let durationMs = stats?.totalWallMs
                    ?? (stats?.totalTime.map { $0 * 1000.0 })
                    ?? (Date().timeIntervalSince(startTime) * 1000.0)

                continuation.yield(
                    .final(
                        STTTranscriptionResult(
                            text: finalText,
                            language: language,
                            durationMs: durationMs,
                            encoderUsedCoreML: encoderCoreML ?? false,
                            decoderUsedCoreML: decoderCoreML ?? false
                        )
                    )
                )
                continuation.finish()
            } catch is CancellationError {
                continuation.finish()
            } catch {
                let mapped = QvacErrorMapper.map(error, context: .transcription)
                if case .cancelled = mapped {
                    continuation.finish()
                } else {
                    continuation.finish(throwing: mapped)
                }
            }
        }
        self.pumpTask = pump

        continuation.onTermination = { _ in
            session.close()
            pump.cancel()
        }
    }

    func sendAudioChunk(_ pcm16kMonoInt16: Data) async throws {
        guard !pcm16kMonoInt16.isEmpty else { return }
        capturedPCM.withLock { buf in
            let remaining = Self.maxFallbackPcmBytes - buf.count
            if remaining > 0 {
                buf.append(pcm16kMonoInt16.prefix(remaining))
            }
        }
        do {
            try session.write(pcm16kMonoInt16)
        } catch {
            throw QvacErrorMapper.map(error, context: .transcription)
        }
    }

    func finishAudio() async throws {
        session.end()
    }

    func cancel() async {
        session.close()
        pumpTask.cancel()
        _ = try? await runtimeActor.cancel(requestId: session.requestId, clearCache: false)
    }
}
