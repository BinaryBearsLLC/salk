import Foundation
import SalkCore

/// Looks for downloaded models on the disk. What is really there decides what Salk calls installed, never a note
/// saying that it should be.
struct ModelFiles: Sendable {
    /// The engine's folder. Models are looked for by name and exact size anywhere inside it,
    /// so a later engine may arrange its folders differently.
    let home: URL

    /// Every file of `model`, by path inside `home`, or nil if its main file is missing or incomplete.
    /// The engine gives a file its final name only once its checksum is right, so name and size are enough.
    func files(of model: ModelDescriptor) -> [String: Int64]? {
        guard let main = candidates(for: model, includingApps: false).first(where: { size(of: $0) == model.expectedSize })
        else { return nil }
        var found = [path(of: main): model.expectedSize]
        // A model made of several files has a folder of its own, where the main one keeps its plain name.
        if main.lastPathComponent == model.modelId {
            for url in regularFiles(in: main.deletingLastPathComponent()) where !url.lastPathComponent.hasSuffix(".part") {
                found[path(of: url)] = size(of: url)
            }
        }
        return found
    }

    /// The files of `model` when all of them are here, even if nobody wrote down that they were downloaded.
    func completeFiles(of model: ModelDescriptor) -> [String: Int64]? {
        guard let found = files(of: model), found.values.reduce(0, +) >= model.downloadSize else { return nil }
        return found
    }

    /// Whether everything that was downloaded is still here, whole.
    func hold(_ record: InstalledModelRecord, of model: ModelDescriptor) -> Bool {
        guard let files = record.files, files.values.contains(model.expectedSize) else {
            return completeFiles(of: model) != nil
        }
        // Next to the model the engine writes small notes of its own, and may rewrite them after an iOS update.
        // They must never make gigabytes look missing, and it replaces a small file by itself when it needs one.
        return files.filter { $0.value >= 1_000_000 }.allSatisfy {
            size(of: home.appendingPathComponent($0.key)) == $0.value
        }
    }

    /// Whether anything finished is left of `model`, whole or not.
    func containAnything(of model: ModelDescriptor) -> Bool {
        !candidates(for: model, includingApps: true).isEmpty
    }

    /// Removes whatever the engine left behind.
    func remove(_ model: ModelDescriptor) {
        for url in candidates(for: model, includingApps: true) {
            let folder = url.deletingLastPathComponent()
            let hasOwnFolder = url.lastPathComponent == model.modelId && model.companionSize > 0
            try? FileManager.default.removeItem(at: hasOwnFolder ? folder : url)
        }
    }

    // MARK: - Disk

    /// The engine also keeps, for each app, a second name for the same file, which takes no room.
    private func candidates(for model: ModelDescriptor, includingApps: Bool) -> [URL] {
        regularFiles(in: home, includingApps: includingApps).filter {
            $0.lastPathComponent == model.modelId || $0.lastPathComponent.hasSuffix("_" + model.modelId)
        }
    }

    private func regularFiles(in folder: URL, includingApps: Bool = true) -> [URL] {
        guard let enumerator = FileManager.default.enumerator(at: folder, includingPropertiesForKeys: [.isRegularFileKey])
        else { return [] }
        var urls: [URL] = []
        for case let url as URL in enumerator {
            if ["registry-corestore", ".locks"].contains(url.lastPathComponent)
                || (!includingApps && url.lastPathComponent == "apps") {
                enumerator.skipDescendants()
            } else if (try? url.resourceValues(forKeys: [.isRegularFileKey]))?.isRegularFile == true {
                urls.append(url)
            }
        }
        return urls
    }

    /// Always asks the disk: `URL` remembers old sizes.
    private func size(of url: URL) -> Int64? {
        (try? FileManager.default.attributesOfItem(atPath: url.path))?[.size] as? Int64
    }

    /// Relative, because iOS may move the app's folder.
    private func path(of url: URL) -> String {
        let root = home.resolvingSymlinksInPath().path + "/"
        let full = url.resolvingSymlinksInPath().path
        return full.hasPrefix(root) ? String(full.dropFirst(root.count)) : full
    }
}
