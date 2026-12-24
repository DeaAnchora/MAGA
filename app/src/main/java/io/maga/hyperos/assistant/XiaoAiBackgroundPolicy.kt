package io.maga.hyperos.assistant

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

const val PKG_VOICE_TRIGGER = "com.miui.voicetrigger"
const val PKG_VOICE_ASSIST_PROXY = "com.miui.voiceassistProxy"
const val PKG_MIBRAIN_SPEECH = "com.xiaomi.mibrain.speech"
const val PKG_GOOGLE_SEARCH = "com.google.android.googlequicksearchbox"
const val PKG_GEMINI_SHELL = "com.google.android.apps.bard"

const val KEY_VOICE_TRIGGER_ENABLED = "voice_trigger_enabled"
const val KEY_GLOBAL_VOICE_TRIGGER_ENABLED = "global_voice_trigger_enabled"
const val KEY_DISABLE_VOICETRIGGER = "disable_voicetrigger"

const val OP_RUN_IN_BACKGROUND = "RUN_IN_BACKGROUND"
const val OP_RUN_ANY_IN_BACKGROUND = "RUN_ANY_IN_BACKGROUND"
const val OP_MIUI_AUTO_START = "10008"
const val OP_RECORD_AUDIO_HOTWORD = "RECORD_AUDIO_HOTWORD"

const val XIAOAI_APPLY_DONE_MARKER = "MAGA_XIAOAI_APPLY_DONE"
const val XIAOAI_RESTORE_DONE_MARKER = "MAGA_XIAOAI_RESTORE_DONE"

data class PackagePolicyState(
    val packageName: String,
    val inDeviceIdleWhitelist: Boolean,
    val standbyBucket: Int,
    val runInBackgroundMode: String,
    val runAnyInBackgroundMode: String,
    val autoStartMode: String,
    val hotwordMode: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("packageName", packageName)
        .put("inDeviceIdleWhitelist", inDeviceIdleWhitelist)
        .put("standbyBucket", standbyBucket)
        .put("runInBackgroundMode", runInBackgroundMode)
        .put("runAnyInBackgroundMode", runAnyInBackgroundMode)
        .put("autoStartMode", autoStartMode)
        .put("hotwordMode", hotwordMode ?: JSONObject.NULL)

    companion object {
        fun fromJson(obj: JSONObject): PackagePolicyState {
            val pkg = requireNotNull(obj.opt("packageName") as? String) { "packageName must be string" }
            require(XiaoAiBackgroundPolicy.isSafePackageName(pkg)) { "Invalid packageName: $pkg" }
            val inWhitelist = requireNotNull(obj.opt("inDeviceIdleWhitelist") as? Boolean) {
                "inDeviceIdleWhitelist must be boolean"
            }
            val bucketRaw = obj.opt("standbyBucket")
            require(bucketRaw is Int || bucketRaw is Long) { "standbyBucket must be int" }
            val runInBg = XiaoAiBackgroundPolicy.sanitizeAppOpMode(obj.opt("runInBackgroundMode") as? String)
            val runAnyBg = XiaoAiBackgroundPolicy.sanitizeAppOpMode(obj.opt("runAnyInBackgroundMode") as? String)
            val autoStart = XiaoAiBackgroundPolicy.sanitizeAppOpMode(obj.opt("autoStartMode") as? String)
            val hotword = if (!obj.has("hotwordMode") || obj.isNull("hotwordMode")) {
                null
            } else {
                XiaoAiBackgroundPolicy.sanitizeAppOpMode(obj.opt("hotwordMode") as? String)
            }
            return PackagePolicyState(
                packageName = pkg,
                inDeviceIdleWhitelist = inWhitelist,
                standbyBucket = (bucketRaw as Number).toInt(),
                runInBackgroundMode = runInBg,
                runAnyInBackgroundMode = runAnyBg,
                autoStartMode = autoStart,
                hotwordMode = hotword,
            )
        }
    }
}

data class VoiceTriggerSettingsState(
    val voiceTriggerEnabled: String? = null,
    val globalVoiceTriggerEnabled: String? = null,
    val disableVoiceTrigger: String? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("voiceTriggerEnabled", voiceTriggerEnabled ?: JSONObject.NULL)
        .put("globalVoiceTriggerEnabled", globalVoiceTriggerEnabled ?: JSONObject.NULL)
        .put("disableVoiceTrigger", disableVoiceTrigger ?: JSONObject.NULL)

    companion object {
        fun fromJson(obj: JSONObject): VoiceTriggerSettingsState {
            fun optNullable(key: String): String? =
                if (!obj.has(key) || obj.isNull(key)) null else obj.opt(key) as? String

            return VoiceTriggerSettingsState(
                voiceTriggerEnabled = optNullable("voiceTriggerEnabled"),
                globalVoiceTriggerEnabled = optNullable("globalVoiceTriggerEnabled"),
                disableVoiceTrigger = optNullable("disableVoiceTrigger"),
            )
        }
    }
}

data class XiaoAiBackgroundSnapshot(
    val version: Int = SNAPSHOT_VERSION,
    val capturedAtMs: Long,
    val voiceTriggerSettings: VoiceTriggerSettingsState,
    val xiaoAiPackages: List<PackagePolicyState>,
    val protectedAssistantPackage: String? = null,
    val protectedAssistantState: PackagePolicyState? = null,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", version)
        .put("capturedAtMs", capturedAtMs)
        .put("voiceTriggerSettings", voiceTriggerSettings.toJson())
        .put("xiaoAiPackages", JSONArray().apply { xiaoAiPackages.forEach { put(it.toJson()) } })
        .put("protectedAssistantPackage", protectedAssistantPackage ?: JSONObject.NULL)
        .put("protectedAssistantState", protectedAssistantState?.toJson() ?: JSONObject.NULL)

    companion object {
        const val SNAPSHOT_VERSION = 1

        fun decode(raw: String?): XiaoAiBackgroundSnapshot? {
            if (raw.isNullOrBlank()) return null
            return runCatching { fromJson(JSONObject(raw)) }.getOrNull()
        }

        fun fromJson(obj: JSONObject): XiaoAiBackgroundSnapshot {
            val versionRaw = obj.opt("version")
            require(versionRaw is Int || versionRaw is Long) { "version must be int" }
            val version = (versionRaw as Number).toInt()
            require(version == SNAPSHOT_VERSION) { "Unsupported snapshot version: $version" }
            val capturedRaw = obj.opt("capturedAtMs")
            require(capturedRaw is Int || capturedRaw is Long) { "capturedAtMs must be long" }
            val settings = VoiceTriggerSettingsState.fromJson(obj.getJSONObject("voiceTriggerSettings"))
            val packagesArr = obj.getJSONArray("xiaoAiPackages")
            val packages = buildList {
                for (i in 0 until packagesArr.length()) {
                    val state = PackagePolicyState.fromJson(packagesArr.getJSONObject(i))
                    if (state.packageName in XiaoAiBackgroundPolicy.XIAOAI_PACKAGES) {
                        add(state)
                    }
                }
            }
            val protectedPkgRaw = if (!obj.has("protectedAssistantPackage") || obj.isNull("protectedAssistantPackage")) {
                null
            } else {
                obj.opt("protectedAssistantPackage") as? String
            }
            val protectedPkg = XiaoAiBackgroundPolicy.extractProtectedAssistantPackage(protectedPkgRaw)
            val protectedState = if (
                protectedPkg != null &&
                obj.has("protectedAssistantState") &&
                !obj.isNull("protectedAssistantState")
            ) {
                PackagePolicyState.fromJson(obj.getJSONObject("protectedAssistantState"))
                    .takeIf { it.packageName == protectedPkg }
            } else {
                null
            }
            return XiaoAiBackgroundSnapshot(
                version = version,
                capturedAtMs = (capturedRaw as Number).toLong(),
                voiceTriggerSettings = settings,
                xiaoAiPackages = packages,
                protectedAssistantPackage = protectedPkg,
                protectedAssistantState = protectedState,
            )
        }
    }
}

data class RunningProcessSummary(
    val processCount: Int = 0,
    val totalRssMb: Int = 0,
    val processNames: List<String> = emptyList(),
)

data class XiaoAiBackgroundStatus(
    val hasRoot: Boolean,
    val hasSnapshot: Boolean = false,
    val installedXiaoAiPackages: Set<String> = emptySet(),
    val xiaoAiStates: Map<String, PackagePolicyState> = emptyMap(),
    val runningProcesses: RunningProcessSummary = RunningProcessSummary(),
    val voiceTriggerSettings: VoiceTriggerSettingsState = VoiceTriggerSettingsState(),
    val protectedAssistantPackage: String? = null,
    val protectedAssistantState: PackagePolicyState? = null,
    val error: String? = null,
) {
    val voiceAssistState: PackagePolicyState?
        get() = xiaoAiStates[PKG_VOICE_ASSIST]

    val voiceTriggerState: PackagePolicyState?
        get() = xiaoAiStates[PKG_VOICE_TRIGGER]

    val voiceTriggersDisabled: Boolean
        get() = voiceTriggerSettings.voiceTriggerEnabled == "0" &&
            voiceTriggerSettings.disableVoiceTrigger == "1"

    val voiceAssistRestricted: Boolean
        get() = hasRoot && (voiceAssistState?.let {
            it.runAnyInBackgroundMode == "ignore" &&
                it.autoStartMode == "ignore" &&
                !it.inDeviceIdleWhitelist
        } ?: false)

    val xiaoAiFullyRestricted: Boolean
        get() = voiceAssistRestricted && voiceTriggersDisabled

    val protectedAssistantInstalled: Boolean
        get() = protectedAssistantPackage != null && protectedAssistantState != null

    val protectedAssistantGuarded: Boolean
        get() = hasRoot &&
            protectedAssistantState != null &&
            protectedAssistantState.autoStartMode == "allow" &&
            protectedAssistantState.inDeviceIdleWhitelist

    val needsRecalibration: Boolean
        get() = hasRoot && (
            !xiaoAiFullyRestricted ||
                runningProcesses.processCount > 0 ||
                (protectedAssistantInstalled && !protectedAssistantGuarded)
            )

    fun toSnapshot(capturedAtMs: Long): XiaoAiBackgroundSnapshot = XiaoAiBackgroundSnapshot(
        capturedAtMs = capturedAtMs,
        voiceTriggerSettings = voiceTriggerSettings,
        xiaoAiPackages = XiaoAiBackgroundPolicy.XIAOAI_PACKAGES.mapNotNull { xiaoAiStates[it] },
        protectedAssistantPackage = protectedAssistantPackage?.takeIf { protectedAssistantState != null },
        protectedAssistantState = protectedAssistantState,
    )
}

object XiaoAiBackgroundPolicy {
    val XIAOAI_PACKAGES: List<String> = listOf(
        PKG_VOICE_ASSIST,
        PKG_VOICE_TRIGGER,
        PKG_VOICE_ASSIST_PROXY,
        PKG_MIBRAIN_SPEECH,
    )

    private val SAFE_PACKAGE_REGEX = Regex("^[a-zA-Z0-9._]+$")
    private val SAFE_SETTING_VALUE_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    private val WHITELIST_TYPE_REGEX = Regex("^[a-zA-Z_-]+$")
    private val VALID_APPOP_MODES = setOf("allow", "ignore", "deny", "default", "foreground")

    private const val SECTION_UID = "===UID==="
    private const val SECTION_SETTINGS = "===SETTINGS==="
    private const val SECTION_WHITELIST = "===WHITELIST==="
    private const val SECTION_PS = "===PS==="
    private const val SECTION_PACKAGES = "===PACKAGES==="
    private const val PKG_HEADER_PREFIX = "---PKG:"
    private const val PKG_HEADER_SUFFIX = "---"
    private const val PKG_FOOTER = "---ENDPKG---"
    private const val MARKER_BUCKET = "BUCKET:"
    private const val MARKER_RUN_IN_BG = "OP_RUN_IN_BG_BEGIN"
    private const val MARKER_RUN_ANY_BG = "OP_RUN_ANY_BG_BEGIN"
    private const val MARKER_AUTOSTART = "OP_AUTOSTART_BEGIN"
    private const val MARKER_HOTWORD = "OP_HOTWORD_BEGIN"

    fun isSafePackageName(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        if (pkg == "." || pkg == ".." || pkg.startsWith(".") || pkg.endsWith(".") || pkg.contains("..")) {
            return false
        }
        return SAFE_PACKAGE_REGEX.matches(pkg)
    }

    fun extractProtectedAssistantPackage(assistantComponentOrPackage: String?): String? {
        val raw = assistantComponentOrPackage?.trim().orEmpty()
        if (raw.isEmpty()) return null
        val pkg = raw.substringBefore('/').trim()
        if (!isSafePackageName(pkg)) return null
        if (pkg in XIAOAI_PACKAGES) return null
        if (pkg == PKG_GEMINI_SHELL) return null
        return pkg
    }

    fun sanitizeAppOpMode(raw: String?): String {
        val normalized = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (normalized in VALID_APPOP_MODES) normalized else "default"
    }

    fun parseSettingValue(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        return if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) null else trimmed
    }

    fun parseDeviceIdleWhitelist(output: String): Set<String> {
        val result = linkedSetOf<String>()
        for (line in output.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || !trimmed.contains(',')) continue
            val parts = trimmed.split(',')
            if (parts.size < 2) continue
            val prefix = parts[0].trim()
            val pkg = parts[1].trim()
            if (WHITELIST_TYPE_REGEX.matches(prefix) && isSafePackageName(pkg)) {
                result.add(pkg)
            }
        }
        return result
    }

    fun isInDeviceIdleWhitelist(output: String, packageName: String): Boolean =
        isSafePackageName(packageName) && packageName in parseDeviceIdleWhitelist(output)

    fun parseAppOpMode(output: String): String {
        var packageNonDefault: String? = null
        var uidNonDefault: String? = null
        var sawValidMode = false

        for (rawLine in output.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty() || trimmed.equals("No operations.", ignoreCase = true)) continue
            val head = trimmed.substringBefore(';').trim()
            if (head.startsWith("Default mode:", ignoreCase = true)) {
                sawValidMode = true
                continue
            }
            val lastColon = head.lastIndexOf(':')
            if (lastColon < 0 || lastColon == head.lastIndex) continue
            val token = head.substring(lastColon + 1).trim()
                .substringBefore(' ')
                .lowercase(Locale.ROOT)
            if (token !in VALID_APPOP_MODES) continue
            sawValidMode = true
            val isUidMode = head.startsWith("Uid mode:", ignoreCase = true)
            if (token != "default") {
                if (!isUidMode && packageNonDefault == null) {
                    packageNonDefault = token
                } else if (isUidMode && uidNonDefault == null) {
                    uidNonDefault = token
                }
            }
        }
        return packageNonDefault ?: uidNonDefault ?: if (sawValidMode) "default" else "default"
    }

    fun parseStandbyBucket(output: String): Int {
        for (rawLine in output.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            trimmed.toIntOrNull()?.let { return it }
            val afterColon = trimmed.substringAfterLast(':', "").trim()
            afterColon.toIntOrNull()?.let { return it }
        }
        return -1
    }

    fun standbyBucketIntToName(bucket: Int, fallback: String = "rare"): String = when {
        bucket in 1..10 -> "active"
        bucket in 11..20 -> "working_set"
        bucket in 21..30 -> "frequent"
        bucket in 31..40 -> "rare"
        bucket in 41..50 -> "restricted"
        else -> fallback
    }

    fun parseRunningXiaoAiProcesses(psOutput: String): RunningProcessSummary {
        var count = 0
        var totalRssKb = 0L
        val names = mutableListOf<String>()

        for (rawLine in psOutput.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.split(Regex("\\s+"), limit = 3)
            if (parts.size < 2) continue
            val rssKb = parts[0].toLongOrNull() ?: continue
            val procName = parts[1].trim()
            if (isXiaoAiProcessName(procName)) {
                count++
                totalRssKb += rssKb.coerceAtLeast(0L)
                names.add(procName)
            }
        }
        val totalMb = when {
            count == 0 -> 0
            totalRssKb <= 0L -> 0
            else -> ((totalRssKb + 512L) / 1024L).toInt().coerceAtLeast(1)
        }
        return RunningProcessSummary(
            processCount = count,
            totalRssMb = totalMb,
            processNames = names,
        )
    }

    private fun isXiaoAiProcessName(procName: String): Boolean =
        XIAOAI_PACKAGES.any { pkg -> procName == pkg || procName.startsWith("$pkg:") }

    fun buildInspectScript(protectedAssistantComponentOrPkg: String?): String {
        val safeAssistant = extractProtectedAssistantPackage(protectedAssistantComponentOrPkg)
        val targets = buildList {
            addAll(XIAOAI_PACKAGES)
            if (safeAssistant != null) add(safeAssistant)
        }
        return buildString {
            appendLine("echo '$SECTION_UID'")
            appendLine("id -u")
            appendLine("echo '$SECTION_SETTINGS'")
            appendLine("echo 'global/$KEY_VOICE_TRIGGER_ENABLED='\"\$(settings get global $KEY_VOICE_TRIGGER_ENABLED 2>/dev/null)\"")
            appendLine("echo 'secure/$KEY_GLOBAL_VOICE_TRIGGER_ENABLED='\"\$(settings get secure $KEY_GLOBAL_VOICE_TRIGGER_ENABLED 2>/dev/null)\"")
            appendLine("echo 'secure/$KEY_DISABLE_VOICETRIGGER='\"\$(settings get secure $KEY_DISABLE_VOICETRIGGER 2>/dev/null)\"")
            appendLine("echo '$SECTION_WHITELIST'")
            appendLine("dumpsys deviceidle whitelist 2>/dev/null")
            appendLine("echo '$SECTION_PS'")
            appendLine("ps -A -o RSS,NAME 2>/dev/null")
            appendLine("echo '$SECTION_PACKAGES'")
            appendLine("for p in ${targets.joinToString(" ")}; do")
            appendLine("  if pm path \"\$p\" >/dev/null 2>&1; then")
            appendLine("    echo \"$PKG_HEADER_PREFIX\$p$PKG_HEADER_SUFFIX\"")
            appendLine("    echo \"$MARKER_BUCKET\$(am get-standby-bucket \"\$p\" 2>/dev/null)\"")
            appendLine("    echo '$MARKER_RUN_IN_BG'")
            appendLine("    cmd appops get \"\$p\" $OP_RUN_IN_BACKGROUND 2>/dev/null")
            appendLine("    echo '$MARKER_RUN_ANY_BG'")
            appendLine("    cmd appops get \"\$p\" $OP_RUN_ANY_IN_BACKGROUND 2>/dev/null")
            appendLine("    echo '$MARKER_AUTOSTART'")
            appendLine("    cmd appops get \"\$p\" $OP_MIUI_AUTO_START 2>/dev/null")
            appendLine("    if [ \"\$p\" = \"$PKG_VOICE_TRIGGER\" ]; then")
            appendLine("      echo '$MARKER_HOTWORD'")
            appendLine("      cmd appops get \"\$p\" $OP_RECORD_AUDIO_HOTWORD 2>/dev/null")
            appendLine("    fi")
            appendLine("    echo '$PKG_FOOTER'")
            appendLine("  fi")
            appendLine("done")
        }.trimEnd()
    }

    fun parseInspectOutput(
        output: String,
        protectedAssistantComponentOrPkg: String?,
        hasSnapshot: Boolean = false,
    ): XiaoAiBackgroundStatus {
        val safeAssistant = extractProtectedAssistantPackage(protectedAssistantComponentOrPkg)
        val sections = mutableMapOf<String, MutableList<String>>()
        var currentSection: String? = null
        for (line in output.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed in setOf(SECTION_UID, SECTION_SETTINGS, SECTION_WHITELIST, SECTION_PS, SECTION_PACKAGES)) {
                currentSection = trimmed
                sections.getOrPut(trimmed) { mutableListOf() }
            } else if (currentSection != null) {
                sections.getValue(currentSection).add(line)
            }
        }

        val uid = sections[SECTION_UID].orEmpty()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?.toIntOrNull()
        if (uid != 0) {
            return XiaoAiBackgroundStatus(
                hasRoot = false,
                hasSnapshot = hasSnapshot,
                protectedAssistantPackage = safeAssistant,
                error = "未获取 Root 权限",
            )
        }

        val settingsMap = mutableMapOf<String, String?>()
        for (line in sections[SECTION_SETTINGS].orEmpty()) {
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            val key = line.substring(0, idx).trim()
            val value = parseSettingValue(line.substring(idx + 1))
            settingsMap[key] = value
        }
        val voiceTriggerSettings = VoiceTriggerSettingsState(
            voiceTriggerEnabled = settingsMap["global/$KEY_VOICE_TRIGGER_ENABLED"],
            globalVoiceTriggerEnabled = settingsMap["secure/$KEY_GLOBAL_VOICE_TRIGGER_ENABLED"],
            disableVoiceTrigger = settingsMap["secure/$KEY_DISABLE_VOICETRIGGER"],
        )

        val whitelist = parseDeviceIdleWhitelist(sections[SECTION_WHITELIST].orEmpty().joinToString("\n"))
        val runningProcesses = parseRunningXiaoAiProcesses(sections[SECTION_PS].orEmpty().joinToString("\n"))

        val parsedPackages = parsePackagesSection(sections[SECTION_PACKAGES].orEmpty(), whitelist)
        val xiaoAiStates = linkedMapOf<String, PackagePolicyState>()
        for (pkg in XIAOAI_PACKAGES) {
            parsedPackages[pkg]?.let { xiaoAiStates[pkg] = it }
        }
        val protectedState = safeAssistant?.let { parsedPackages[it] }

        return XiaoAiBackgroundStatus(
            hasRoot = true,
            hasSnapshot = hasSnapshot,
            installedXiaoAiPackages = xiaoAiStates.keys.toSet(),
            xiaoAiStates = xiaoAiStates,
            runningProcesses = runningProcesses,
            voiceTriggerSettings = voiceTriggerSettings,
            protectedAssistantPackage = safeAssistant,
            protectedAssistantState = protectedState,
        )
    }

    private fun parsePackagesSection(
        lines: List<String>,
        whitelist: Set<String>,
    ): Map<String, PackagePolicyState> {
        val result = linkedMapOf<String, PackagePolicyState>()
        var currentPkg: String? = null
        var bucket = -1
        var currentOpBlock: String? = null
        val opBuffers = mutableMapOf<String, StringBuilder>()

        fun flushPackage() {
            val pkg = currentPkg ?: return
            if (isSafePackageName(pkg)) {
                result[pkg] = PackagePolicyState(
                    packageName = pkg,
                    inDeviceIdleWhitelist = pkg in whitelist,
                    standbyBucket = bucket,
                    runInBackgroundMode = parseAppOpMode(opBuffers[MARKER_RUN_IN_BG]?.toString().orEmpty()),
                    runAnyInBackgroundMode = parseAppOpMode(opBuffers[MARKER_RUN_ANY_BG]?.toString().orEmpty()),
                    autoStartMode = parseAppOpMode(opBuffers[MARKER_AUTOSTART]?.toString().orEmpty()),
                    hotwordMode = if (pkg == PKG_VOICE_TRIGGER) {
                        parseAppOpMode(opBuffers[MARKER_HOTWORD]?.toString().orEmpty())
                    } else {
                        null
                    },
                )
            }
            currentPkg = null
            bucket = -1
            currentOpBlock = null
            opBuffers.clear()
        }

        for (rawLine in lines) {
            val trimmed = rawLine.trim()
            when {
                trimmed.startsWith(PKG_HEADER_PREFIX) && trimmed.endsWith(PKG_HEADER_SUFFIX) -> {
                    flushPackage()
                    currentPkg = trimmed.removePrefix(PKG_HEADER_PREFIX).removeSuffix(PKG_HEADER_SUFFIX).trim()
                }
                trimmed == PKG_FOOTER -> flushPackage()
                currentPkg == null -> Unit
                trimmed.startsWith(MARKER_BUCKET) -> {
                    bucket = parseStandbyBucket(trimmed.removePrefix(MARKER_BUCKET))
                }
                trimmed == MARKER_RUN_IN_BG ||
                    trimmed == MARKER_RUN_ANY_BG ||
                    trimmed == MARKER_AUTOSTART ||
                    trimmed == MARKER_HOTWORD -> {
                    currentOpBlock = trimmed
                    opBuffers.getOrPut(trimmed) { StringBuilder() }
                }
                currentOpBlock != null -> {
                    opBuffers.getOrPut(currentOpBlock!!) { StringBuilder() }.appendLine(rawLine)
                }
            }
        }
        flushPackage()
        return result
    }

    fun buildApplyScript(
        installedXiaoAiPackages: Collection<String>,
        protectedAssistantComponentOrPkg: String?,
    ): String {
        val xiaoAiTargets = XIAOAI_PACKAGES.filter { it in installedXiaoAiPackages }
        val safeAssistant = extractProtectedAssistantPackage(protectedAssistantComponentOrPkg)
        return buildString {
            appendLine("if [ \"\$(id -u)\" != \"0\" ]; then exit 126; fi")
            appendLine("settings put global $KEY_VOICE_TRIGGER_ENABLED 0")
            appendLine("settings put secure $KEY_GLOBAL_VOICE_TRIGGER_ENABLED 0")
            appendLine("settings put secure $KEY_DISABLE_VOICETRIGGER 1")
            for (pkg in xiaoAiTargets) {
                appendLine("dumpsys deviceidle whitelist -$pkg >/dev/null 2>&1 || true")
                appendLine("cmd appops set $pkg $OP_RUN_IN_BACKGROUND ignore")
                appendLine("cmd appops set $pkg $OP_RUN_ANY_IN_BACKGROUND ignore")
                appendLine("cmd appops set $pkg $OP_MIUI_AUTO_START ignore")
                if (pkg == PKG_VOICE_TRIGGER) {
                    appendLine("cmd appops set $pkg $OP_RECORD_AUDIO_HOTWORD ignore")
                }
                appendLine("am set-standby-bucket $pkg restricted >/dev/null 2>&1 || am set-standby-bucket $pkg rare >/dev/null 2>&1 || true")
                appendLine("am force-stop $pkg")
            }
            if (safeAssistant != null) {
                appendLine("dumpsys deviceidle whitelist +$safeAssistant >/dev/null 2>&1 || true")
                appendLine("cmd appops set $safeAssistant $OP_RUN_IN_BACKGROUND allow")
                appendLine("cmd appops set $safeAssistant $OP_RUN_ANY_IN_BACKGROUND allow")
                appendLine("cmd appops set $safeAssistant $OP_MIUI_AUTO_START allow")
                appendLine("am set-standby-bucket $safeAssistant active >/dev/null 2>&1 || true")
            }
            appendLine("echo '$XIAOAI_APPLY_DONE_MARKER'")
        }.trimEnd()
    }

    fun buildRestoreScript(
        snapshot: XiaoAiBackgroundSnapshot?,
        installedXiaoAiPackages: Collection<String> = XIAOAI_PACKAGES,
    ): String = if (snapshot != null) {
        buildSnapshotRestoreScript(snapshot)
    } else {
        buildFallbackRestoreScript(installedXiaoAiPackages)
    }

    private fun buildSnapshotRestoreScript(snapshot: XiaoAiBackgroundSnapshot): String = buildString {
        appendLine("if [ \"\$(id -u)\" != \"0\" ]; then exit 126; fi")
        appendSettingRestore("global", KEY_VOICE_TRIGGER_ENABLED, snapshot.voiceTriggerSettings.voiceTriggerEnabled)
        appendSettingRestore("secure", KEY_GLOBAL_VOICE_TRIGGER_ENABLED, snapshot.voiceTriggerSettings.globalVoiceTriggerEnabled)
        appendSettingRestore("secure", KEY_DISABLE_VOICETRIGGER, snapshot.voiceTriggerSettings.disableVoiceTrigger)

        for (state in snapshot.xiaoAiPackages) {
            if (state.packageName !in XIAOAI_PACKAGES) continue
            appendPackageStateRestore(state)
        }

        val safeAssistant = extractProtectedAssistantPackage(snapshot.protectedAssistantPackage)
        val assistantState = snapshot.protectedAssistantState?.takeIf { it.packageName == safeAssistant }
        if (assistantState != null) {
            appendPackageStateRestore(assistantState)
        }
        appendLine("echo '$XIAOAI_RESTORE_DONE_MARKER'")
    }.trimEnd()

    private fun buildFallbackRestoreScript(installedXiaoAiPackages: Collection<String>): String {
        val xiaoAiTargets = XIAOAI_PACKAGES.filter { it in installedXiaoAiPackages }
        return buildString {
            appendLine("if [ \"\$(id -u)\" != \"0\" ]; then exit 126; fi")
            appendLine("settings put secure $KEY_DISABLE_VOICETRIGGER 0")
            for (pkg in xiaoAiTargets) {
                appendLine("cmd appops set $pkg $OP_RUN_IN_BACKGROUND default")
                appendLine("cmd appops set $pkg $OP_RUN_ANY_IN_BACKGROUND default")
                appendLine("cmd appops set $pkg $OP_MIUI_AUTO_START default")
                if (pkg == PKG_VOICE_TRIGGER) {
                    appendLine("cmd appops set $pkg $OP_RECORD_AUDIO_HOTWORD default")
                }
                if (pkg == PKG_VOICE_ASSIST) {
                    appendLine("dumpsys deviceidle whitelist +$pkg >/dev/null 2>&1 || true")
                    appendLine("am set-standby-bucket $pkg active >/dev/null 2>&1 || true")
                } else {
                    appendLine("am set-standby-bucket $pkg rare >/dev/null 2>&1 || true")
                }
            }
            appendLine("echo '$XIAOAI_RESTORE_DONE_MARKER'")
        }.trimEnd()
    }

    private fun StringBuilder.appendSettingRestore(namespace: String, key: String, savedValue: String?) {
        val trimmed = savedValue?.trim()
        if (trimmed.isNullOrEmpty() || trimmed.equals("null", ignoreCase = true)) {
            appendLine("settings delete $namespace $key >/dev/null 2>&1 || true")
        } else if (SAFE_SETTING_VALUE_REGEX.matches(trimmed)) {
            appendLine("settings put $namespace $key $trimmed")
        }
    }

    private fun StringBuilder.appendPackageStateRestore(state: PackagePolicyState) {
        val pkg = state.packageName
        if (!isSafePackageName(pkg)) return
        val wlSign = if (state.inDeviceIdleWhitelist) "+" else "-"
        appendLine("dumpsys deviceidle whitelist $wlSign$pkg >/dev/null 2>&1 || true")
        appendLine("cmd appops set $pkg $OP_RUN_IN_BACKGROUND ${sanitizeAppOpMode(state.runInBackgroundMode)}")
        appendLine("cmd appops set $pkg $OP_RUN_ANY_IN_BACKGROUND ${sanitizeAppOpMode(state.runAnyInBackgroundMode)}")
        appendLine("cmd appops set $pkg $OP_MIUI_AUTO_START ${sanitizeAppOpMode(state.autoStartMode)}")
        if (pkg == PKG_VOICE_TRIGGER) {
            appendLine("cmd appops set $pkg $OP_RECORD_AUDIO_HOTWORD ${sanitizeAppOpMode(state.hotwordMode)}")
        }
        if (state.standbyBucket > 0) {
            val bucketName = standbyBucketIntToName(
                state.standbyBucket,
                fallback = if (pkg == PKG_VOICE_ASSIST) "active" else "rare",
            )
            appendLine("am set-standby-bucket $pkg $bucketName >/dev/null 2>&1 || true")
        }
    }
}
