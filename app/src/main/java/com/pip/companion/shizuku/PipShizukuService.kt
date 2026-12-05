package com.pip.companion.shizuku

import android.content.Context
import androidx.annotation.Keep
import java.io.File
import kotlin.system.exitProcess

@Keep
class PipShizukuService : IPipShizukuService.Stub {

    @Keep
    constructor() : super()

    @Keep
    constructor(context: Context) : super()

    override fun destroy() {
        exitProcess(0)
    }

    override fun findRecentRomHint(packageName: String?): String? {
        if (packageName.isNullOrBlank()) return null

        // Special fast path for RetroArch history playlist
        if (packageName.contains("retroarch", ignoreCase = true)) {
            val historyCandidates = listOf(
                File("/storage/emulated/0/RetroArch/content_history.lpl"),
                File("/storage/emulated/0/Android/data/$packageName/files/content_history.lpl")
            )
            for (file in historyCandidates) {
                if (file.exists() && file.canRead()) {
                    val hint = parseRetroArchHistory(file)
                    if (!hint.isNullOrBlank()) return hint
                }
            }
        }

        val dataRoot = File("/storage/emulated/0/Android/data/$packageName")
        if (!dataRoot.exists() || !dataRoot.isDirectory) return null

        val validExtensions = setOf(
            "srm", "sav", "state", "eep", "fla", "mpk", "sra", "mcr", "mcd", "ps2",
            "gci", "dsv", "z64", "n64", "v64", "sfc", "smc", "gba", "gbc", "gb",
            "nds", "3ds", "cia", "nsp", "xci", "chd", "rvz", "iso", "cso", "bin", "pbp", "m64p"
        )
        val ignoredNames = setOf("default", "config", "settings", "global", "cache", "shader", "log", "temp")

        var bestFile: File? = null
        var bestModified = 0L
        var visited = 0

        val queue = ArrayDeque<Pair<File, Int>>()
        queue.add(dataRoot to 0)

        while (queue.isNotEmpty() && visited < 650) {
            val (dir, depth) = queue.removeFirst()
            val children = dir.listFiles() ?: continue
            for (child in children) {
                visited++
                if (visited >= 650) break
                val nameLower = child.name.lowercase()
                if (child.isDirectory) {
                    if (depth < 4 && !nameLower.contains("cache") && !nameLower.contains("shader")) {
                        queue.add(child to (depth + 1))
                    }
                } else {
                    val ext = child.extension.lowercase()
                    val stem = child.nameWithoutExtension
                    if (ext in validExtensions &&
                        stem.length >= 3 &&
                        ignoredNames.none { stem.lowercase().contains(it) }
                    ) {
                        val mod = child.lastModified()
                        if (mod > bestModified) {
                            bestModified = mod
                            bestFile = child
                        }
                    }
                }
            }
        }

        return bestFile?.nameWithoutExtension
            ?.replace(Regex("\\s*\\([^)]*\\)"), "")
            ?.replace(Regex("\\s*\\[[^]]*]"), "")
            ?.replace('_', ' ')
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    override fun grantBasicPermissions(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        return try {
            val cmd = "appops set $packageName SYSTEM_ALERT_WINDOW allow; pm grant $packageName android.permission.RECORD_AUDIO"
            val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
            proc.waitFor() == 0
        } catch (_: Throwable) {
            false
        }
    }

    private fun parseRetroArchHistory(file: File): String? {
        return try {
            val text = file.bufferedReader().use { reader ->
                val buf = CharArray(4096)
                val count = reader.read(buf)
                if (count > 0) String(buf, 0, count) else ""
            }
            val labelMatch = Regex("\"label\"\\s*:\\s*\"([^\"]+)\"").find(text)
            if (labelMatch != null && labelMatch.groupValues[1].isNotBlank()) {
                return labelMatch.groupValues[1]
            }
            val pathMatch = Regex("\"path\"\\s*:\\s*\"([^\"]+)\"").find(text)
            pathMatch?.groupValues?.get(1)?.substringAfterLast('/')?.substringBeforeLast('.')
        } catch (_: Throwable) {
            null
        }
    }
}