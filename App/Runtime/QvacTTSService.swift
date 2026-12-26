import Foundation
import QvacSDK
import SalkCore

/// On-device Text-to-Speech service backed by QVAC `tts-ggml` (Supertonic 3).
///
/// Supports both single-shot "Read Aloud" synthesis (`client.speech.synthesize`) and
/// duplex token-to-audio streaming (`client.speech.synthesizeSession`) with sentence
/// accumulation and proper Int16-to-Float32 PCM normalization at dynamic sample rates.
public actor QvacTTSService: TTSRuntimeProtocol {
    private let runtimeActor: QvacRuntimeActor
    private let modelStore: QvacModelStore

    private var loadedCatalogModelID: String?
    private var loadedRuntimeModelID: String?
    private var loadedVoice: SupertonicVoice = .f1
    private var loadedSpeed: Double = 1.0

    public init(
        runtimeActor: QvacRuntimeActor,
        modelStore: QvacModelStore
    ) {
        self.runtimeActor = runtimeActor
        self.modelStore = modelStore
    }

    // MARK: - TTSRuntimeProtocol

    public func loadedTTSModelID() async -> String? {
        loadedCatalogModelID
    }

    public func loadTTSModel(_ model: ModelDescriptor, voice: SupertonicVoice) async throws {
        try await loadTTSModel(model, voice: voice, speed: loadedSpeed)
    }

    public func loadTTSModel(_ model: ModelDescriptor, voice: SupertonicVoice, speed: Double) async throws {
        guard await modelStore.isInstalled(modelID: model.id) else {
            throw SalkRuntimeError.modelNotInstalled(modelID: model.id)
        }

        let clampedSpeed = min(1.4, max(0.75, speed))
        if loadedCatalogModelID == model.id,
           loadedRuntimeModelID != nil,
           loadedVoice == voice,
           abs(loadedSpeed - clampedSpeed) < 0.02
        {
            return
        }

        if loadedRuntimeModelID != nil {
            await unloadTTSModel()
        }

        let client = try await runtimeActor.ensureClient()
        // Run Supertonic 3 on CPU/AMX (`useGpu: false`) with bounded threads so it never spins up a
        // second `ggml_metal` device or triggers `MTLCompilerService` XPC spikes on top of the active
        // Chat LLM's Metal residency set on 8 GB iPhones (matching Android `QvacTTSService.kt`).
        let ttsThreads = min(4, max(2, ProcessInfo.processInfo.processorCount / 2))
        let supertonicConfig = LoadModelSrcRequestTtsGgmlModelConfigSupertonic(
            ttsEngine: model.ttsEngine ?? "supertonic",
            language: .en,
            voice: voice.voiceCode,
            ttsSpeed: clampedSpeed,
            ttsNumInferenceSteps: 6,
            useGpu: false,
            threads: ttsThreads
        )
        let loadRequest = LoadModelRequest.loadModelSrcRequest(
            .ttsGgml(
                LoadModelSrcRequestTtsGgml(
                    modelSrc: model.src,
                    modelName: model.qvacConstantName,
                    sha256Checksum: model.sha256Checksum.isEmpty ? nil : model.sha256Checksum,
                    requireSecureTransport: true,
                    modelFitPolicy: .log,
                    modelConfig: .supertonic(supertonicConfig)
                )
            )
        )

        do {
            let runtimeModelID = try await client.models.load(loadRequest)
            loadedCatalogModelID = model.id
            loadedRuntimeModelID = runtimeModelID
            loadedVoice = voice
            loadedSpeed = clampedSpeed
            await runtimeActor.recordError(nil)
        } catch {
            let mapped = QvacErrorMapper.map(error, context: .modelLoad(modelID: model.id))
            await runtimeActor.recordError(mapped.localizedDescription)
            throw mapped
        }
    }

    public func unloadTTSModel() async {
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

    public func synthesize(text: String, voice: SupertonicVoice, speed: Double) async throws -> TTSAudioChunk {
        let trimmed = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else {
            return TTSAudioChunk(samples: [], sampleRate: 44_100, channels: 1, isFinal: true)
        }

        let runtimeModelID = try await ensureLoadedRuntimeModelID(preferredVoice: voice, speed: speed)
        let client = try await runtimeActor.ensureClient()

        do {
            // Supertonic 3 configures `voice` and `ttsSpeed` in `modelConfig` at load time;
            // QVAC rejects per-request `voice`/`pace` fields on non-Parler/CosyVoice models.
            let result = try await client.speech.synthesize(
                modelId: runtimeModelID,
                text: trimmed,
                voice: QvacVoiceOptions()
            )
            let sampleRate = result.sampleRate ?? 44_100
            let normalized = Self.normalizeSignedInt16Doubles(result.samples)
            return TTSAudioChunk(
                samples: normalized,
                sampleRate: sampleRate,
                channels: 1,
                isFinal: true
            )
        } catch {
            let mapped = QvacErrorMapper.map(error, context: .synthesis)
            await runtimeActor.recordError(mapped.localizedDescription)
            throw mapped
        }
    }

    public func startStreamingSession(
        voice: SupertonicVoice,
        speed: Double,
        accumulateSentences: Bool
    ) async throws -> any TTSStreamingSessionProtocol {
        let runtimeModelID = try await ensureLoadedRuntimeModelID(preferredVoice: voice, speed: speed)
        let client = try await runtimeActor.ensureClient()

        // Supertonic 3 configures `voice` and `ttsSpeed` in `modelConfig` at load time.
        let session = client.speech.synthesizeSession(
            modelId: runtimeModelID,
            voice: QvacVoiceOptions(),
            accumulateSentences: accumulateSentences,
            sentenceDelimiterPreset: .latin
        )

        return QvacTTSStreamingSession(
            session: session,
            runtimeActor: runtimeActor
        )
    }

    // MARK: - Internal Helpers

    private func ensureLoadedRuntimeModelID(preferredVoice: SupertonicVoice, speed: Double) async throws -> String {
        let clampedSpeed = min(1.4, max(0.75, speed))
        if let loadedRuntimeModelID,
           loadedVoice == preferredVoice,
           abs(loadedSpeed - clampedSpeed) < 0.02
        {
            return loadedRuntimeModelID
        }
        let targetModel = loadedCatalogModelID.flatMap { ModelCatalog.model(id: $0) } ?? ModelCatalog.defaultTTSModel
        try await loadTTSModel(targetModel, voice: preferredVoice, speed: clampedSpeed)
        guard let runtimeModelID = loadedRuntimeModelID else {
            throw SalkRuntimeError.modelNotInstalled(modelID: targetModel.id)
        }
        return runtimeModelID
    }

    static func pace(forSpeed speed: Double) -> TextToSpeechRequestPace? {
        if speed < 0.9 {
            return .slow
        } else if speed > 1.15 {
            return .fast
        } else {
            return .moderate
        }
    }

    /// Converts QVAC `TextToSpeech` signed 16-bit integer values stored as `[Double]`
    /// (`-32768.0 ... 32767.0`) into normalized mono `Float32` PCM samples in `[-1.0, 1.0]`.
    static func normalizeSignedInt16Doubles(_ samples: [Double]) -> [Float] {
        guard !samples.isEmpty else { return [] }
        var output: [Float] = []
        output.reserveCapacity(samples.count)
        for sample in samples {
            let scaled = Float(sample / 32768.0)
            output.append(min(1.0, max(-1.0, scaled)))
        }
        return output
    }
}

// MARK: - Duplex Streaming TTS Session

private final class QvacTTSStreamingSession: TTSStreamingSessionProtocol, Sendable {
    let audioChunks: AsyncThrowingStream<TTSAudioChunk, Error>

    private let session: QvacStreamSession<TextToSpeechStreamResponse, TextToSpeechResponseStats>
    private let runtimeActor: QvacRuntimeActor
    private let pumpTask: Task<Void, Never>

    init(
        session: QvacStreamSession<TextToSpeechStreamResponse, TextToSpeechResponseStats>,
        runtimeActor: QvacRuntimeActor
    ) {
        self.session = session
        self.runtimeActor = runtimeActor

        let (stream, continuation) = AsyncThrowingStream.makeStream(
            of: TTSAudioChunk.self,
            throwing: Error.self
        )
        self.audioChunks = stream

        let pump = Task {
            var activeSampleRate = 44_100

            do {
                for try await frame in session {
                    if Task.isCancelled {
                        continuation.finish()
                        return
                    }

                    if let frameRate = frame.sampleRate, frameRate > 0 {
                        activeSampleRate = frameRate
                    }

                    let isFinalFrame = frame.done || (frame.isLast == true)

                    if let pcmBase64 = frame.pcm, !pcmBase64.isEmpty,
                       let pcmData = Data(base64Encoded: pcmBase64), !pcmData.isEmpty
                    {
                        continuation.yield(
                            TTSAudioChunk(
                                pcmInt16Data: pcmData,
                                sampleRate: activeSampleRate,
                                channels: 1,
                                isFinal: isFinalFrame
                            )
                        )
                    } else if !frame.buffer.isEmpty || isFinalFrame {
                        let normalized = QvacTTSService.normalizeSignedInt16Doubles(frame.buffer)
                        continuation.yield(
                            TTSAudioChunk(
                                samples: normalized,
                                sampleRate: activeSampleRate,
                                channels: 1,
                                isFinal: isFinalFrame
                            )
                        )
                    }

                    if frame.stopReason == .cancelled {
                        continuation.finish()
                        return
                    }
                }
                continuation.finish()
            } catch is CancellationError {
                continuation.finish()
            } catch {
                let mapped = QvacErrorMapper.map(error, context: .synthesis)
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

    func writeText(_ delta: String) async throws {
        guard !delta.isEmpty else { return }
        do {
            try session.write(delta)
        } catch {
            throw QvacErrorMapper.map(error, context: .synthesis)
        }
    }

    func finishText() async throws {
        session.end()
    }

    func cancel() async {
        session.close()
        pumpTask.cancel()
        _ = try? await runtimeActor.cancel(requestId: session.requestId, clearCache: false)
    }
}
