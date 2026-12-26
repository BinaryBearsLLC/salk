import SalkCore
import SwiftData
import SwiftUI

/// Entry point for Salk — Free, Private, Offline AI for iPhone.
///
/// Wires strictly local SwiftData persistence (`cloudKitDatabase: .none`),
/// the in-process `SalkRuntimeContainer` (`QvacClient` `.allInOne` profile),
/// `AppViewModel`, `RootView`, and SwiftUI `scenePhase` pause/resume hygiene.
@main
@MainActor
struct SalkApp: App {
    @Environment(\.scenePhase) private var scenePhase

    private let isRunningUnitTests: Bool
    private let modelContainer: ModelContainer
    private let runtimeContainer: SalkRuntimeContainer?
    @State private var appViewModel: AppViewModel?

    init() {
        let runningTests = ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil
        self.isRunningUnitTests = runningTests

        let container: ModelContainer
        if runningTests {
            do {
                container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
            } catch {
                fatalError("Failed to initialize in-memory SwiftData container for SalkTests: \(error)")
            }
            self.modelContainer = container
            self.runtimeContainer = nil
            self._appViewModel = State(initialValue: nil)
        } else if let demo = SalkDemo.makeFromEnvironment() {
            self.modelContainer = demo.container
            self.runtimeContainer = nil
            self._appViewModel = State(initialValue: demo.appViewModel)
        } else {
            do {
                container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: false)
            } catch {
                // Fallback to local in-memory container if on-disk store cannot be opened,
                // ensuring the app remains launchable without ever using remote storage.
                do {
                    container = try SalkModelContainerFactory.makeContainer(isStoredInMemoryOnly: true)
                } catch {
                    fatalError("Failed to initialize local SwiftData container: \(error)")
                }
            }

            let runtime = SalkRuntimeContainer(startMemoryMonitoring: true)
            let viewModel = AppViewModel(
                llmRuntime: runtime.llm,
                sttRuntime: runtime.stt,
                ttsRuntime: runtime.tts,
                downloadRuntime: runtime.downloads,
                audioPipeline: runtime.audio,
                lifecycleRuntime: runtime.lifecycle,
                webSearchRuntime: runtime.webSearch,
                knowledgeRuntime: runtime.knowledge,
                knowledgeFileImporter: { url in try await runtime.knowledgeService.importFileURL(url) },
                knowledgeShareExporter: { packId in try await runtime.knowledgeService.exportPackToTempFileURL(packId: packId) },
                deviceBenchmarkRunner: { await runtime.deviceBenchmarkService.runBenchmark() },
                customModelManager: runtime.customModelManager,
                modelContainer: container,
                preferencesStore: SalkPreferencesStore(),
                startSystemObservers: true
            )

            self.modelContainer = container
            self.runtimeContainer = runtime
            self._appViewModel = State(initialValue: viewModel)
        }
    }

    var body: some Scene {
        WindowGroup {
            if isRunningUnitTests {
                Color.clear
            } else if let appViewModel {
                RootView(appViewModel: appViewModel)
                    .onChange(of: scenePhase) { _, newPhase in
                        Task {
                            await appViewModel.handleScenePhase(newPhase)
                        }
                    }
            }
        }
        .modelContainer(modelContainer)
    }
}
