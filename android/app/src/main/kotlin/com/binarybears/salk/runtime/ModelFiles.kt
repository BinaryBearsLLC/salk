package com.binarybears.salk.runtime

import com.binarybears.salk.core.catalog.ModelDescriptor
import com.binarybears.salk.core.protocols.InstalledModelRecord
import java.io.File

/**
 * Looks for downloaded models on the disk. What is really there decides what Salk calls installed,
 * never a note saying that it should be.
 */
class ModelFiles(val home: File) {

    /**
     * Every file of [model], by relative path inside [home], or null if its main file is missing or incomplete.
     * The engine gives a file its final name only once its checksum is right, so name and size are enough.
     */
    fun files(model: ModelDescriptor): Map<String, Long>? {
        val main = candidates(model, includingApps = false)
            .firstOrNull { it.length() == model.expectedSize }
            ?: return null
        val found = LinkedHashMap<String, Long>()
        found[relativePath(main)] = model.expectedSize
        if (main.name == model.modelId) {
            val parent = main.parentFile
            if (parent != null && parent.isDirectory) {
                for (file in regularFiles(parent)) {
                    if (!file.name.endsWith(".part")) {
                        found[relativePath(file)] = file.length()
                    }
                }
            }
        }
        return found
    }

    /** The files of [model] when all of them are here, even if nobody wrote down that they were downloaded. */
    fun completeFiles(model: ModelDescriptor): Map<String, Long>? {
        val found = files(model) ?: return null
        return if (found.values.sum() >= model.downloadSize) found else null
    }

    /** Whether everything that was downloaded is still here, whole. */
    fun hold(record: InstalledModelRecord, model: ModelDescriptor): Boolean {
        val files = record.files
        if (files == null || !files.values.contains(model.expectedSize)) {
            return completeFiles(model) != null
        }
        return files.filterValues { it >= 1_000_000L }.all { (relPath, expectedBytes) ->
            val file = File(home, relPath)
            file.isFile && file.length() == expectedBytes
        }
    }

    /** Whether anything finished is left of [model], whole or not. */
    fun containAnything(model: ModelDescriptor): Boolean =
        candidates(model, includingApps = true).isNotEmpty()

    /** Removes whatever the engine left behind. */
    fun remove(model: ModelDescriptor) {
        for (file in candidates(model, includingApps = true)) {
            val folder = file.parentFile
            val hasOwnFolder = file.name == model.modelId && model.companionSize > 0L
            if (hasOwnFolder && folder != null && folder != home) {
                folder.deleteRecursively()
            } else {
                file.delete()
            }
        }
    }

    private fun candidates(model: ModelDescriptor, includingApps: Boolean): List<File> =
        regularFiles(home, includingApps = includingApps).filter { file ->
            file.name == model.modelId || file.name.endsWith("_${model.modelId}")
        }

    private fun regularFiles(folder: File, includingApps: Boolean = true): List<File> {
        if (!folder.exists() || !folder.isDirectory) return emptyList()
        val out = ArrayList<File>()
        fun walk(dir: File) {
            val children = dir.listFiles() ?: return
            for (child in children) {
                val name = child.name
                if (name == "registry-corestore" || name == ".locks" || (!includingApps && name == "apps")) {
                    continue
                }
                if (child.isDirectory) {
                    walk(child)
                } else if (child.isFile) {
                    out.add(child)
                }
            }
        }
        walk(folder)
        return out
    }

    private fun relativePath(file: File): String {
        val rootPath = runCatching { home.canonicalPath }.getOrDefault(home.absolutePath) + File.separator
        val fullPath = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        return if (fullPath.startsWith(rootPath)) fullPath.removePrefix(rootPath) else fullPath
    }
}
