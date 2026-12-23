package io.maga.hyperos.pageblur.xposed

import java.io.File
import java.util.zip.ZipFile

internal object WallpaperDexScanner {
    private const val DESC_UNIVERSAL_ENGINE =
        "Lcom/miui/miwallpaper/wallpaperservice/UniversalWallpaper\$UniversalEngine;"
    private const val DESC_DESKTOP_ENGINE =
        "Lcom/miui/miwallpaper/wallpaperservice/ImageWallpaper\$DesktopEngine;"
    private const val DESC_ENGINE_SERVICE =
        "Lcom/miui/miwallpaper/wallpaperservice/service/EngineService;"
    private const val DESC_IMAGE_ENGINE_IMPL =
        "Lcom/miui/miwallpaper/wallpaperservice/impl/ImageEngineImpl;"
    private const val DESC_DESKTOP_ENGINE_IMPL =
        "Lcom/miui/miwallpaper/wallpaperservice/impl/desktop/DesktopImageEngineImpl;"
    private const val DESC_RENDERER =
        "Lcom/miui/miwallpaper/container/openGL/DesktopAnimImageWallpaperRenderer;"
    private const val DESC_RENDERER_BASE =
        "Lcom/miui/miwallpaper/opengl/ImageWallpaperRenderer;"
    private const val DESC_ANIMATOR_PROGRAM =
        "Lcom/miui/miwallpaper/opengl/ordinary/AnimatorProgram;"
    private const val DESC_SYSTEM_SETTING_UTILS =
        "Lcom/miui/miwallpaper/utils/SystemSettingUtils;"
    private const val DESC_SYSTEM_BUILD_UTIL =
        "Lcom/miui/miwallpaper/utils/SystemBuildUtil;"
    private const val DESC_CONTROLLER =
        "Lcom/miui/miwallpaper/manager/WallpaperServiceController;"
    private const val DESC_MANAGER_SERVICE =
        "Lcom/miui/miwallpaper/server/MiuiWallpaperManagerService;"
    private const val DESC_RUNNABLE = "Ljava/lang/Runnable;"
    private const val DESC_STRING = "Ljava/lang/String;"
    private const val DESC_WINDOW_MANAGER = "Landroid/view/WindowManager;"
    private const val DESC_WINDOW_METRICS = "Landroid/view/WindowMetrics;"

    private const val ACC_STATIC = 0x0008
    private const val DEX_HEADER_SIZE = 0x70
    private const val DEX_ENDIAN_CONSTANT = 0x12345678
    private const val NO_INDEX = -1

    private val DEX_ENTRY_REGEX = Regex("""^classes(\d*)\.dex$""")

    private val CORE_TARGET_DESCRIPTORS = setOf(
        DESC_UNIVERSAL_ENGINE,
        DESC_DESKTOP_ENGINE,
        DESC_IMAGE_ENGINE_IMPL,
        DESC_DESKTOP_ENGINE_IMPL,
        DESC_RENDERER,
        DESC_SYSTEM_SETTING_UTILS,
        DESC_SYSTEM_BUILD_UTIL,
        DESC_CONTROLLER,
        DESC_MANAGER_SERVICE,
    )

    internal class DexSlice(val data: ByteArray, val offset: Int, val length: Int)

    fun scanApk(apkFile: File, splitFiles: List<File> = emptyList()): WallpaperSymbolMap? = runCatching {
        val slices = mutableListOf<DexSlice>()
        readApkDexEntries(apkFile, slices)
        for (split in splitFiles) {
            if (split.isFile) readApkDexEntries(split, slices)
        }
        if (slices.isEmpty()) {
            for (vdex in findVdexFilesForApk(apkFile)) {
                val bytes = runCatching { vdex.readBytes() }.getOrNull() ?: continue
                slices += extractDexSlicesFromVdex(bytes)
            }
        }
        if (slices.isEmpty()) return null
        scanDexBuffers(slices)
    }.getOrNull()

    fun findVdexFilesForApk(apkFile: File): List<File> {
        val parent = apkFile.absoluteFile.parentFile ?: return emptyList()
        val oatDir = File(parent, "oat")
        if (!oatDir.isDirectory) return emptyList()
        val baseName = apkFile.nameWithoutExtension
        val preferred = mutableListOf<File>()
        val others = mutableListOf<File>()
        val archDirs = oatDir.listFiles { f -> f.isDirectory }?.sortedBy { it.name }.orEmpty()
        for (archDir in archDirs) {
            val vdexFiles = archDir.listFiles { f -> f.isFile && f.name.endsWith(".vdex", ignoreCase = true) }
                ?.sortedBy { it.name }.orEmpty()
            for (file in vdexFiles) {
                if (file.nameWithoutExtension == baseName) preferred += file else others += file
            }
        }
        return if (preferred.isNotEmpty()) preferred else others
    }

    fun extractDexSlicesFromVdex(vdexBytes: ByteArray): List<DexSlice> {
        val result = mutableListOf<DexSlice>()
        val limit = vdexBytes.size - DEX_HEADER_SIZE
        var pos = 0
        while (pos <= limit) {
            if (isValidDexMagic(vdexBytes, pos)) {
                val fileSize = readU32(vdexBytes, pos + 0x20)
                val headerSize = readU32(vdexBytes, pos + 0x24)
                val endianTag = readU32(vdexBytes, pos + 0x28)
                val strOff = readU32(vdexBytes, pos + 0x3C)
                val typeOff = readU32(vdexBytes, pos + 0x44)
                val classDefsOff = readU32(vdexBytes, pos + 0x64)
                val endLong = pos.toLong() + (fileSize.toLong() and 0xFFFFFFFFL)
                if (headerSize == DEX_HEADER_SIZE &&
                    endianTag == DEX_ENDIAN_CONSTANT &&
                    fileSize >= DEX_HEADER_SIZE &&
                    endLong <= vdexBytes.size.toLong() &&
                    strOff in DEX_HEADER_SIZE..fileSize &&
                    typeOff in DEX_HEADER_SIZE..fileSize &&
                    (classDefsOff == 0 || classDefsOff in DEX_HEADER_SIZE..fileSize)
                ) {
                    result += DexSlice(vdexBytes, pos, fileSize)
                    pos += fileSize
                    continue
                }
            }
            pos++
        }
        return result
    }

    fun scanDexBuffers(slices: List<DexSlice>): WallpaperSymbolMap {
        val dexFiles = slices.mapNotNull { DexFile.parse(it) }
        if (dexFiles.isEmpty()) return WallpaperSymbolMap()
        val index = MultiDexIndex(dexFiles)

        val universalEngine = index.findClass(DESC_UNIVERSAL_ENGINE)
        val desktopEngine = index.findClass(DESC_DESKTOP_ENGINE)
        val imageEngineImpl = index.findClass(DESC_IMAGE_ENGINE_IMPL)
        val desktopImpl = index.findClass(DESC_DESKTOP_ENGINE_IMPL)
        val renderer = index.findClass(DESC_RENDERER)
        val systemSetting = index.findClass(DESC_SYSTEM_SETTING_UTILS)
        val controller = index.findClass(DESC_CONTROLLER)
        val managerService = index.findClass(DESC_MANAGER_SERVICE)

        val getAnimatorProgram = renderer?.decodeMethods { m ->
            m.name == "getAnimatorProgram" &&
                m.descriptor == "(Landroid/content/Context;)$DESC_ANIMATOR_PROGRAM"
        }?.firstOrNull()

        // 1. engineInstallMethod in UniversalEngine
        val engineInstallMethod = resolveEngineInstall(universalEngine)

        // 2. desktopFactoryMethod in DesktopEngine
        val desktopFactoryMethod = resolveDesktopFactory(desktopEngine)

        // 4. getEffectMethod in SystemSettingUtils
        val getEffectMethod = resolveGetEffect(systemSetting, getAnimatorProgram)

        // 5. scrollSettingMethod in SystemSettingUtils
        val scrollSettingMethod = resolveScrollSetting(systemSetting, getAnimatorProgram, desktopImpl)

        // 6. setScrollSpanMethod in SystemSettingUtils
        val setScrollSpanMethod = resolveSetScrollSpan(systemSetting, imageEngineImpl)

        // 7. suppressOffsetsMethod in SystemBuildUtil
        val suppressOffsetsMethod = resolveSuppressOffsets(universalEngine)

        // 8. imageUpdateJobClass from DesktopImageEngineImpl.onWallpaperUpdate
        val imageUpdateJobDesc = resolveImageUpdateJob(desktopImpl, index)
        val imageUpdateJobClass = imageUpdateJobDesc?.let(::descriptorToClassName)
        val imageUpdateJobRun = imageUpdateJobDesc?.let { desc ->
            index.findClass(desc)?.decodeMethods { m -> !m.isStatic && m.name == "run" && m.descriptor == "()V" }
                ?.firstOrNull()
        }

        // 9. imageSourceField in DesktopImageEngineImpl
        val imageSourceField = resolveImageSourceField(desktopImpl, imageUpdateJobRun)

        // 10. panCheckMethod in DesktopImageEngineImpl
        val panCheckMethod = resolvePanCheck(desktopImpl, scrollSettingMethod)

        // 11, 12, 13. cropStepCalcMethod, cropStepField, pagesField in DesktopImageEngineImpl
        val (cropStepCalcMethod, cropStepField, pagesField) = resolveCropStepAndPages(desktopImpl)

        // 14. drawFrameMethod in ImageEngineImpl
        val drawFrameMethod = resolveDrawFrame(imageEngineImpl)

        // 15. cacheReleaseField & idleTeardownField in ImageEngineImpl
        val (cacheReleaseField, idleTeardownField) =
            resolveIdleRunnables(imageEngineImpl, drawFrameMethod, index)

        // 16. setKeyguardLockedMethod in WallpaperServiceController
        val setKeyguardLockedMethod = resolveSetKeyguardLocked(controller)

        // 17. shaderInstanceMethod & shaderIdMethod on MiuiWallpaperManagerService
        val shaderInstanceMethod = resolveShaderInstance(managerService, getAnimatorProgram)
        val shaderIdMethod = resolveShaderId(managerService, getAnimatorProgram)

        return WallpaperSymbolMap(
            engineInstallMethod = engineInstallMethod,
            desktopFactoryMethod = desktopFactoryMethod,
            getEffectMethod = getEffectMethod,
            scrollSettingMethod = scrollSettingMethod,
            setScrollSpanMethod = setScrollSpanMethod,
            suppressOffsetsMethod = suppressOffsetsMethod,
            imageUpdateJobClass = imageUpdateJobClass,
            imageSourceField = imageSourceField,
            panCheckMethod = panCheckMethod,
            cropStepCalcMethod = cropStepCalcMethod,
            cropStepField = cropStepField,
            pagesField = pagesField,
            drawFrameMethod = drawFrameMethod,
            idleTeardownField = idleTeardownField,
            cacheReleaseField = cacheReleaseField,
            setKeyguardLockedMethod = setKeyguardLockedMethod,
            shaderInstanceMethod = shaderInstanceMethod,
            shaderIdMethod = shaderIdMethod,
        )
    }

    private fun readApkDexEntries(apkFile: File, out: MutableList<DexSlice>) {
        ZipFile(apkFile).use { zip ->
            val entries = zip.entries().asSequence()
                .mapNotNull { entry ->
                    val match = DEX_ENTRY_REGEX.matchEntire(entry.name) ?: return@mapNotNull null
                    val index = match.groupValues[1].toIntOrNull() ?: 1
                    index to entry
                }
                .sortedBy { it.first }
                .map { it.second }
                .toList()
            for (entry in entries) {
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                if (bytes.size >= DEX_HEADER_SIZE && isValidDexMagic(bytes, 0)) {
                    out += DexSlice(bytes, 0, bytes.size)
                }
            }
        }
    }

    private fun resolveEngineInstall(universalEngine: DexClass?): String? {
        universalEngine ?: return null
        val targetDesc = "($DESC_STRING" + "I$DESC_ENGINE_SERVICE)V"
        val candidates = universalEngine.decodeMethods { !it.isStatic && it.descriptor == targetDesc }
        if (candidates.isEmpty()) return null
        val scored = candidates.map { m ->
            var score = 0
            if (m.ops.any { it is Op.FieldPut && !it.isStatic && it.type == DESC_ENGINE_SERVICE }) score += 4
            if (m.strings.any { it.contains("changeToNewEngineService") }) score += 3
            if (m.strings.any { it.contains("mBbqSurfaceControl") }) score += 2
            m.name to score
        }
        val best = scored.maxByOrNull { it.second } ?: return null
        if (best.second > 0 && scored.count { it.second == best.second } == 1) return best.first
        return candidates.singleOrNull()?.name
    }

    private fun resolveDesktopFactory(desktopEngine: DexClass?): String? {
        desktopEngine ?: return null
        val targetDesc = "()$DESC_ENGINE_SERVICE"
        val candidates = desktopEngine.methodHeaders.filter { !it.isStatic && it.descriptor == targetDesc }
        if (candidates.size == 1) return candidates[0].name
        if (candidates.isEmpty()) return null
        val decoded = desktopEngine.decodeMethods { !it.isStatic && it.descriptor == targetDesc }
        val scored = decoded.map { m ->
            var score = 0
            if (m.invokes.any { it.owner.contains("WallpaperTypeUtils") }) score += 2
            if (m.invokes.any { it.owner == DESC_MANAGER_SERVICE }) score += 1
            m.name to score
        }
        val best = scored.maxByOrNull { it.second } ?: return null
        return if (best.second > 0 && scored.count { it.second == best.second } == 1) best.first else null
    }

    private fun resolveGetEffect(
        systemSetting: DexClass?,
        getAnimatorProgram: DecodedMethod?,
    ): String? {
        val fromRenderer = getAnimatorProgram?.invokes
            ?.firstOrNull { it.owner == DESC_SYSTEM_SETTING_UTILS && it.descriptor == "(I)I" }
            ?.name
        if (systemSetting == null) return fromRenderer
        val candidates = systemSetting.decodeMethods { it.isStatic && it.descriptor == "(I)I" }
        candidates.firstOrNull { m -> m.strings.any { it.contains("wallpaper_effect_type_") } }
            ?.let { return it.name }
        if (fromRenderer != null && candidates.any { it.name == fromRenderer }) return fromRenderer
        return candidates.singleOrNull()?.name
    }

    private fun resolveScrollSetting(
        systemSetting: DexClass?,
        getAnimatorProgram: DecodedMethod?,
        desktopImpl: DexClass?,
    ): String? {
        val fromRenderer = getAnimatorProgram?.invokes
            ?.firstOrNull { it.owner == DESC_SYSTEM_SETTING_UTILS && it.descriptor == "()Z" }
            ?.name
        if (systemSetting != null) {
            val candidates = systemSetting.decodeMethods { it.isStatic && it.descriptor == "()Z" }
            candidates.firstOrNull { m ->
                m.strings.any { it == "pref_key_wallpaper_screen_scrolled_span" }
            }?.let { return it.name }
            if (fromRenderer != null && candidates.any { it.name == fromRenderer }) return fromRenderer
            val dumpCalls = desktopImpl?.decodeMethods { it.name == "dump" }
                ?.flatMap { it.invokes }
                ?.filter { it.owner == DESC_SYSTEM_SETTING_UTILS && it.descriptor == "()Z" }
                ?.map { it.name }?.distinct().orEmpty()
            if (dumpCalls.size == 1 && candidates.any { it.name == dumpCalls[0] }) return dumpCalls[0]
            return candidates.singleOrNull()?.name
        }
        return fromRenderer
    }

    private fun resolveSetScrollSpan(
        systemSetting: DexClass?,
        imageEngineImpl: DexClass?,
    ): String? {
        val fromChangeScroll = imageEngineImpl?.decodeMethods {
            !it.isStatic && it.name == "changeScrollWithScreen" && it.descriptor == "(Z)V"
        }?.firstOrNull()?.invokes
            ?.firstOrNull { it.owner == DESC_SYSTEM_SETTING_UTILS && it.descriptor == "(I)V" }
            ?.name
        if (systemSetting == null) return fromChangeScroll
        val candidates = systemSetting.decodeMethods { it.isStatic && it.descriptor == "(I)V" }
        candidates.firstOrNull { m ->
            m.strings.any { it == "pref_key_wallpaper_screen_scrolled_span" }
        }?.let { return it.name }
        if (fromChangeScroll != null && candidates.any { it.name == fromChangeScroll }) return fromChangeScroll
        return candidates.singleOrNull()?.name
    }

    private fun resolveSuppressOffsets(universalEngine: DexClass?): String? {
        universalEngine ?: return null
        val ctors = universalEngine.decodeMethods { !it.isStatic && it.name == "<init>" }
        for (ctor in ctors) {
            var lastBuildCall: String? = null
            for (inv in ctor.invokes) {
                if (inv.owner == DESC_SYSTEM_BUILD_UTIL && inv.descriptor == "()Z") {
                    lastBuildCall = inv.name
                } else if (inv.name == "setOffsetNotificationsEnabled" && inv.descriptor == "(Z)V" &&
                    lastBuildCall != null
                ) {
                    return lastBuildCall
                }
            }
            val unique = ctor.invokes
                .filter { it.owner == DESC_SYSTEM_BUILD_UTIL && it.descriptor == "()Z" }
                .map { it.name }.distinct()
            if (unique.size == 1) return unique[0]
        }
        return null
    }

    private fun resolveImageUpdateJob(desktopImpl: DexClass?, index: MultiDexIndex): String? {
        desktopImpl ?: return null
        val updateMethod = desktopImpl.decodeMethods {
            !it.isStatic && it.name == "onWallpaperUpdate" && it.descriptor == "($DESC_STRING" + "I)V"
        }.firstOrNull() ?: return null

        val instantiated = LinkedHashSet<String>()
        for (op in updateMethod.ops) {
            when (op) {
                is Op.NewInstance -> instantiated += op.type
                is Op.Invoke -> if (op.name == "<init>") instantiated += op.owner
                else -> Unit
            }
        }
        val runnableCandidates = instantiated.filter { desc ->
            desc != "Ljava/lang/StringBuilder;" && index.implementsRunnable(desc)
        }
        if (runnableCandidates.isEmpty()) return null
        if (runnableCandidates.size == 1) return runnableCandidates[0]

        val scored = runnableCandidates.map { desc ->
            val run = index.findClass(desc)
                ?.decodeMethods { !it.isStatic && it.name == "run" && it.descriptor == "()V" }
                ?.firstOrNull()
            var score = 0
            if (run != null) {
                if (run.strings.any { it.contains("desktopImageUpdate") }) score += 4
                if (run.invokes.any { it.owner == DESC_RENDERER && it.name == "reportSurfaceSize" }) score += 3
                if (run.ops.any {
                        it is Op.FieldPut && !it.isStatic &&
                            it.owner == DESC_DESKTOP_ENGINE_IMPL && it.type == DESC_STRING
                    }) score += 2
            }
            desc to score
        }
        val best = scored.maxByOrNull { it.second } ?: return null
        return if (best.second > 0) best.first else runnableCandidates.first()
    }

    private fun resolveImageSourceField(
        desktopImpl: DexClass?,
        imageUpdateJobRun: DecodedMethod?,
    ): String? {
        desktopImpl ?: return null
        val stringFields = desktopImpl.instanceFields.filter { it.type == DESC_STRING }
        if (stringFields.isEmpty()) return null
        if (stringFields.size == 1) return stringFields[0].name

        val names = stringFields.map { it.name }.toSet()
        imageUpdateJobRun?.ops?.forEach { op ->
            if (op is Op.FieldPut && !op.isStatic && op.owner == DESC_DESKTOP_ENGINE_IMPL &&
                op.type == DESC_STRING && op.name in names
            ) {
                return op.name
            }
        }
        val ctors = desktopImpl.decodeMethods { !it.isStatic && it.name == "<init>" }
        for (ctor in ctors) {
            val written = ctor.ops.mapNotNull { op ->
                if (op is Op.FieldPut && !op.isStatic && op.owner == DESC_DESKTOP_ENGINE_IMPL &&
                    op.type == DESC_STRING && op.name in names
                ) op.name else null
            }.distinct()
            if (written.size == 1) return written[0]
        }
        return null
    }

    private fun resolvePanCheck(desktopImpl: DexClass?, scrollSettingMethod: String?): String? {
        desktopImpl ?: return null
        val callers = desktopImpl.decodeMethods {
            !it.isStatic && (it.name == "showWallpaperUnlockAnim" || it.name == "hideKeyguardWallpaper")
        }
        val calledByUnlock = callers.filter { it.name == "showWallpaperUnlockAnim" }
            .flatMap { it.invokes }
            .filter { it.owner == DESC_DESKTOP_ENGINE_IMPL && it.descriptor == "()Z" }
            .map { it.name }.toSet()
        val calledByHide = callers.filter { it.name == "hideKeyguardWallpaper" }
            .flatMap { it.invokes }
            .filter { it.owner == DESC_DESKTOP_ENGINE_IMPL && it.descriptor == "()Z" }
            .map { it.name }.toSet()

        val candidates = desktopImpl.decodeMethods { !it.isStatic && it.descriptor == "()Z" }
        if (candidates.isEmpty()) return null
        val scored = candidates.map { m ->
            var score = 0
            if (m.name in calledByUnlock) score += 3
            if (m.name in calledByHide) score += 3
            if (scrollSettingMethod != null && m.invokes.any {
                    it.owner == DESC_SYSTEM_SETTING_UTILS && it.name == scrollSettingMethod && it.descriptor == "()Z"
                }) score += 3
            val hasGallery = m.strings.any { it == "gallery" }
            val hasMaml = m.strings.any { it == "maml" }
            if (hasGallery) score += 2
            if (hasMaml) score += 2
            m.name to score
        }
        val best = scored.maxByOrNull { it.second } ?: return null
        return if (best.second >= 3 && scored.count { it.second == best.second } == 1) best.first else null
    }

    private fun resolveCropStepAndPages(desktopImpl: DexClass?): Triple<String?, String?, String?> {
        desktopImpl ?: return Triple(null, null, null)
        val offsetsHelper = desktopImpl.decodeMethods { !it.isStatic && it.descriptor == "(FFFFII)V" }
            .singleOrNull()
        val calledFromOffsets = offsetsHelper?.invokes
            ?.filter { it.owner == DESC_DESKTOP_ENGINE_IMPL && it.descriptor == "()V" }
            ?.map { it.name }?.toSet().orEmpty()

        val voidMethods = desktopImpl.decodeMethods { !it.isStatic && it.descriptor == "()V" }
        val scoredCalc = voidMethods.map { m ->
            var score = 0
            if (m.invokes.any { it.owner == DESC_WINDOW_MANAGER && it.name == "getCurrentWindowMetrics" }) score += 4
            if (m.invokes.any { it.owner == DESC_WINDOW_METRICS && it.name == "getBounds" }) score += 3
            if (m.name in calledFromOffsets) score += 2
            if (m.ops.any { it is Op.DivFloat } && m.ops.any { it is Op.AddIntMinusOne }) score += 2
            m to score
        }
        val bestCalc = scoredCalc.maxByOrNull { it.second }
        val calcMethod = if (bestCalc != null && bestCalc.second >= 4 &&
            scoredCalc.count { it.second == bestCalc.second } == 1
        ) bestCalc.first else null

        var cropStepField: String? = null
        var pagesFromCalc: String? = null
        if (calcMethod != null) {
            var seenDivFloat = false
            var lastFloatPutAfterDiv: String? = null
            var lastFloatPut: String? = null
            var lastIntGet: String? = null
            for (op in calcMethod.ops) {
                when (op) {
                    is Op.DivFloat -> seenDivFloat = true
                    is Op.FieldPut -> if (!op.isStatic && op.owner == DESC_DESKTOP_ENGINE_IMPL && op.type == "F") {
                        lastFloatPut = op.name
                        if (seenDivFloat) lastFloatPutAfterDiv = op.name
                    }
                    is Op.FieldGet -> if (!op.isStatic && op.owner == DESC_DESKTOP_ENGINE_IMPL && op.type == "I") {
                        lastIntGet = op.name
                    }
                    is Op.AddIntMinusOne -> if (lastIntGet != null) {
                        pagesFromCalc = lastIntGet
                    }
                    else -> Unit
                }
            }
            cropStepField = lastFloatPutAfterDiv ?: lastFloatPut
        }

        val pagesFromOffsets = offsetsHelper?.let { helper ->
            val reads = helper.ops.mapNotNull { op ->
                if (op is Op.FieldGet && !op.isStatic && op.owner == DESC_DESKTOP_ENGINE_IMPL && op.type == "I") {
                    op.name
                } else null
            }.toSet()
            val writes = helper.ops.mapNotNull { op ->
                if (op is Op.FieldPut && !op.isStatic && op.owner == DESC_DESKTOP_ENGINE_IMPL && op.type == "I") {
                    op.name
                } else null
            }.toSet()
            reads.intersect(writes).singleOrNull()
        }

        val pagesField = pagesFromCalc ?: pagesFromOffsets
        return Triple(calcMethod?.name, cropStepField, pagesField)
    }

    private fun resolveDrawFrame(imageEngineImpl: DexClass?): String? {
        imageEngineImpl ?: return null
        val candidates = imageEngineImpl.decodeMethods { !it.isStatic && it.descriptor == "(Z)V" }
        if (candidates.isEmpty()) return null
        val scored = candidates.map { m ->
            var score = 0
            if (m.strings.any { it.contains("#requestRender") }) score += 3
            if (m.strings.any { it.contains("drawFrame failed!") }) score += 3
            if (m.invokes.any {
                    it.owner == DESC_RENDERER_BASE && it.name == "onDrawFrame" && it.descriptor == "()V"
                }) score += 3
            m.name to score
        }
        val best = scored.maxByOrNull { it.second } ?: return null
        return if (best.second >= 3 && scored.count { it.second == best.second } == 1) best.first else null
    }

    private fun resolveIdleRunnables(
        imageEngineImpl: DexClass?,
        drawFrameMethodName: String?,
        index: MultiDexIndex,
    ): Pair<String?, String?> {
        imageEngineImpl ?: return null to null
        val runnableFields = imageEngineImpl.instanceFields
            .filter { index.implementsRunnable(it.type) }
            .associateBy { it.name }
        if (runnableFields.isEmpty()) return null to null

        val methods = imageEngineImpl.decodeMethods { !it.isStatic }
        val finishRendering = methods.firstOrNull { m ->
            m.strings.any { it == "ImageWallpaper#finishRendering" }
        }
        val cacheReleaseName = finishRendering?.ops?.firstNotNullOfOrNull { op ->
            if (op is Op.FieldGet && !op.isStatic && op.owner == DESC_IMAGE_ENGINE_IMPL &&
                op.name in runnableFields
            ) op.name else null
        }

        val cacheReleaseType = cacheReleaseName?.let { runnableFields[it]?.type }
        val preRender = methods.firstOrNull { m -> m.strings.any { it == "#preRender" } }
        val drawFrame = drawFrameMethodName?.let { name -> methods.firstOrNull { it.name == name } }

        fun findIdleIn(method: DecodedMethod?): String? {
            method ?: return null
            val gets = method.ops.mapNotNull { op ->
                if (op is Op.FieldGet && !op.isStatic && op.owner == DESC_IMAGE_ENGINE_IMPL &&
                    op.name in runnableFields && op.name != cacheReleaseName
                ) op.name else null
            }.distinct()
            if (cacheReleaseType != null) {
                gets.firstOrNull { runnableFields[it]?.type == cacheReleaseType }?.let { return it }
            }
            return gets.singleOrNull()
        }

        val idleTeardownName = findIdleIn(preRender)
            ?: findIdleIn(drawFrame)
            ?: cacheReleaseType?.let { type ->
                runnableFields.values.filter { it.type == type && it.name != cacheReleaseName }
                    .singleOrNull()?.name
            }

        return cacheReleaseName to idleTeardownName
    }

    private fun resolveSetKeyguardLocked(controller: DexClass?): String? {
        controller ?: return null
        val allMethods = controller.decodeMethods { !it.isStatic }
        val candidates = allMethods.filter { m ->
            m.descriptor == "(Z)V" && m.strings.any { it.contains("setKeyguardLocked") }
        }
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates[0].name

        val animCalls = allMethods
            .filter { m -> m.strings.any { it.contains("updateKeyguardWallpaperStateAnim:") } }
            .flatMap { it.invokes }
            .filter { it.owner == DESC_CONTROLLER && it.descriptor == "(Z)V" }
            .map { it.name }.toSet()

        val lockedReadFields = allMethods
            .filter { m -> m.strings.any { it.contains("mIsKeyguardLocked = ") } }
            .flatMap { it.ops }
            .mapNotNull { op ->
                if (op is Op.FieldGet && !op.isStatic && op.owner == DESC_CONTROLLER && op.type == "Z") {
                    op.name
                } else null
            }.toSet()

        val scored = candidates.map { m ->
            var score = 0
            if (m.name in animCalls) score += 2
            val writesLockedField = m.ops.any { op ->
                op is Op.FieldPut && !op.isStatic && op.owner == DESC_CONTROLLER &&
                    op.type == "Z" && op.name in lockedReadFields
            }
            if (writesLockedField) score += 2
            m.name to score
        }
        val best = scored.maxByOrNull { it.second } ?: return null
        return if (best.second > 0 && scored.count { it.second == best.second } == 1) best.first else null
    }

    private fun resolveShaderInstance(
        managerService: DexClass?,
        getAnimatorProgram: DecodedMethod?,
    ): String? {
        val targetDesc = "()$DESC_MANAGER_SERVICE"
        val fromRenderer = getAnimatorProgram?.invokes
            ?.firstOrNull { it.owner == DESC_MANAGER_SERVICE && it.descriptor == targetDesc }
            ?.name
        if (managerService == null) return fromRenderer
        val candidates = managerService.methodHeaders.filter { it.isStatic && it.descriptor == targetDesc }
        if (candidates.size == 1) return candidates[0].name
        if (fromRenderer != null && candidates.any { it.name == fromRenderer }) return fromRenderer
        return null
    }

    private fun resolveShaderId(
        managerService: DexClass?,
        getAnimatorProgram: DecodedMethod?,
    ): String? {
        val fromRenderer = getAnimatorProgram?.invokes
            ?.firstOrNull { it.owner == DESC_MANAGER_SERVICE && it.descriptor == "(I)I" }
            ?.name
        if (fromRenderer != null) {
            if (managerService == null || managerService.methodHeaders.any {
                    !it.isStatic && it.name == fromRenderer && it.descriptor == "(I)I"
                }
            ) {
                return fromRenderer
            }
        }
        return managerService?.methodHeaders
            ?.filter { !it.isStatic && it.descriptor == "(I)I" }
            ?.singleOrNull()?.name
    }

    private fun descriptorToClassName(descriptor: String): String {
        val trimmed = if (descriptor.startsWith('L') && descriptor.endsWith(';')) {
            descriptor.substring(1, descriptor.length - 1)
        } else descriptor
        return trimmed.replace('/', '.')
    }

    private sealed interface Op {
        data class ConstString(val value: String) : Op
        data class NewInstance(val type: String) : Op
        data class FieldGet(val owner: String, val name: String, val type: String, val isStatic: Boolean) : Op
        data class FieldPut(val owner: String, val name: String, val type: String, val isStatic: Boolean) : Op
        data class Invoke(val owner: String, val name: String, val descriptor: String) : Op
        object AddIntMinusOne : Op
        object DivFloat : Op
    }

    private data class FieldInfo(val name: String, val type: String, val accessFlags: Int) {
        val isStatic: Boolean get() = (accessFlags and ACC_STATIC) != 0
    }

    private data class MethodHeader(
        val name: String,
        val descriptor: String,
        val accessFlags: Int,
        val codeOff: Int,
    ) {
        val isStatic: Boolean get() = (accessFlags and ACC_STATIC) != 0
    }

    private data class DecodedMethod(
        val name: String,
        val descriptor: String,
        val accessFlags: Int,
        val strings: List<String>,
        val invokes: List<Op.Invoke>,
        val ops: List<Op>,
    ) {
        val isStatic: Boolean get() = (accessFlags and ACC_STATIC) != 0
    }

    private class MultiDexIndex(private val dexFiles: List<DexFile>) {
        private val classCache = HashMap<String, DexClass?>()
        private val runnableCache = HashMap<String, Boolean>()

        init {
            // Single pass per DEX to locate all fixed target classes without allocating unrelated Strings.
            val targetMap = CORE_TARGET_DESCRIPTORS.associateWith { it.toByteArray(Charsets.UTF_8) }
            for (dex in dexFiles) {
                for ((desc, classDefOff) in dex.findClassDefsByDescriptors(targetMap)) {
                    if (!classCache.containsKey(desc)) {
                        classCache[desc] = dex.parseClass(desc, classDefOff)
                    }
                }
            }
            for (desc in CORE_TARGET_DESCRIPTORS) {
                classCache.putIfAbsent(desc, null)
            }
        }

        fun findClass(descriptor: String): DexClass? = classCache.getOrPut(descriptor) {
            val utf8 = descriptor.toByteArray(Charsets.UTF_8)
            for (dex in dexFiles) {
                val off = dex.findClassDefByDescriptor(descriptor.length, utf8)
                if (off >= 0) return@getOrPut dex.parseClass(descriptor, off)
            }
            null
        }

        fun implementsRunnable(descriptor: String, depth: Int = 0): Boolean {
            if (descriptor == DESC_RUNNABLE) return true
            if (depth > 3 || !descriptor.startsWith('L') || descriptor.startsWith("Ljava/") ||
                descriptor.startsWith("Landroid/")
            ) {
                return false
            }
            runnableCache[descriptor]?.let { return it }
            val cls = findClass(descriptor)
            val result = if (cls == null) {
                false
            } else {
                DESC_RUNNABLE in cls.interfaces ||
                    (cls.superclass != null && cls.superclass != "Ljava/lang/Object;" &&
                        implementsRunnable(cls.superclass, depth + 1))
            }
            runnableCache[descriptor] = result
            return result
        }
    }

    private class DexClass(
        private val dex: DexFile,
        val superclass: String?,
        val interfaces: List<String>,
        val instanceFields: List<FieldInfo>,
        val methodHeaders: List<MethodHeader>,
    ) {
        fun decodeMethods(predicate: (MethodHeader) -> Boolean): List<DecodedMethod> =
            methodHeaders.filter(predicate).map { header -> dex.decodeMethod(header) }
    }

    private class DexFile(
        private val data: ByteArray,
        private val base: Int,
        private val fileSize: Int,
        private val stringIdsSize: Int,
        private val stringIdsOff: Int,
        private val typeIdsSize: Int,
        private val typeIdsOff: Int,
        private val protoIdsSize: Int,
        private val protoIdsOff: Int,
        private val fieldIdsSize: Int,
        private val fieldIdsOff: Int,
        private val methodIdsSize: Int,
        private val methodIdsOff: Int,
        private val classDefsSize: Int,
        private val classDefsOff: Int,
    ) {
        private val stringCache = HashMap<Int, String>()
        private val protoCache = HashMap<Int, String>()

        fun findClassDefsByDescriptors(targets: Map<String, ByteArray>): Map<String, Int> {
            val remaining = targets.entries.groupBy { it.key.length }.mapValues { it.value.toMutableList() }
                .toMutableMap()
            val found = HashMap<String, Int>(targets.size)
            for (i in 0 until classDefsSize) {
                if (remaining.isEmpty()) break
                val defOff = classDefsOff + i * 32
                val classIdx = u32(defOff)
                val descIdx = typeDescriptorIdx(classIdx) ?: continue
                val strDataOff = stringDataOff(descIdx) ?: continue
                val cursor = Cursor(strDataOff)
                val utf16Len = cursor.readUleb128()
                val bucket = remaining[utf16Len] ?: continue
                val startAbs = base + cursor.pos
                var matchedKey: String? = null
                for (entry in bucket) {
                    val expected = entry.value
                    if (matchesAsciiBytes(startAbs, expected)) {
                        matchedKey = entry.key
                        break
                    }
                }
                if (matchedKey != null) {
                    found[matchedKey] = defOff
                    bucket.removeAll { it.key == matchedKey }
                    if (bucket.isEmpty()) remaining.remove(utf16Len)
                }
            }
            return found
        }

        fun findClassDefByDescriptor(utf16Len: Int, expectedUtf8: ByteArray): Int {
            for (i in 0 until classDefsSize) {
                val defOff = classDefsOff + i * 32
                val classIdx = u32(defOff)
                val descIdx = typeDescriptorIdx(classIdx) ?: continue
                val strDataOff = stringDataOff(descIdx) ?: continue
                val cursor = Cursor(strDataOff)
                if (cursor.readUleb128() != utf16Len) continue
                if (matchesAsciiBytes(base + cursor.pos, expectedUtf8)) return defOff
            }
            return -1
        }

        private fun matchesAsciiBytes(absOff: Int, expected: ByteArray): Boolean {
            if (absOff + expected.size >= base + fileSize) return false
            for (j in expected.indices) {
                if (data[absOff + j] != expected[j]) return false
            }
            return data[absOff + expected.size] == 0.toByte()
        }

        fun parseClass(descriptor: String, classDefOff: Int): DexClass {
            val superIdx = u32(classDefOff + 8)
            val superclass = if (superIdx == NO_INDEX) null else type(superIdx)
            val interfacesOff = u32(classDefOff + 12)
            val interfaces = if (interfacesOff == 0) emptyList() else readTypeList(interfacesOff)
            val classDataOff = u32(classDefOff + 24)
            if (classDataOff == 0 || classDataOff >= fileSize) {
                return DexClass(this, superclass, interfaces, emptyList(), emptyList())
            }

            val c = Cursor(classDataOff)
            val staticFieldsSize = c.readUleb128()
            val instanceFieldsSize = c.readUleb128()
            val directMethodsSize = c.readUleb128()
            val virtualMethodsSize = c.readUleb128()

            var fieldIdx = 0
            for (i in 0 until staticFieldsSize) {
                fieldIdx += c.readUleb128()
                c.readUleb128() // accessFlags
            }

            val instanceFields = ArrayList<FieldInfo>(instanceFieldsSize)
            fieldIdx = 0
            for (i in 0 until instanceFieldsSize) {
                fieldIdx += c.readUleb128()
                val access = c.readUleb128()
                val ref = fieldRef(fieldIdx)
                if (ref != null) {
                    instanceFields += FieldInfo(ref.name, ref.type, access)
                }
            }

            val methods = ArrayList<MethodHeader>(directMethodsSize + virtualMethodsSize)
            var methodIdx = 0
            for (i in 0 until directMethodsSize) {
                methodIdx += c.readUleb128()
                val access = c.readUleb128()
                val codeOff = c.readUleb128()
                val ref = methodRef(methodIdx)
                if (ref != null) {
                    methods += MethodHeader(ref.name, ref.descriptor, access, codeOff)
                }
            }
            methodIdx = 0
            for (i in 0 until virtualMethodsSize) {
                methodIdx += c.readUleb128()
                val access = c.readUleb128()
                val codeOff = c.readUleb128()
                val ref = methodRef(methodIdx)
                if (ref != null) {
                    methods += MethodHeader(ref.name, ref.descriptor, access, codeOff)
                }
            }
            // Keep parameter used for debugging clarity if needed; descriptor uniquely identifies this DexClass.
            check(descriptor.isNotEmpty())
            return DexClass(this, superclass, interfaces, instanceFields, methods)
        }

        fun decodeMethod(header: MethodHeader): DecodedMethod {
            val codeOff = header.codeOff
            if (codeOff <= 0 || codeOff + 16 > fileSize) {
                return DecodedMethod(header.name, header.descriptor, header.accessFlags, emptyList(), emptyList(), emptyList())
            }
            val insnsSize = u32(codeOff + 12)
            val insnsOff = codeOff + 16
            if (insnsSize <= 0 || insnsOff.toLong() + insnsSize.toLong() * 2L > fileSize.toLong()) {
                return DecodedMethod(header.name, header.descriptor, header.accessFlags, emptyList(), emptyList(), emptyList())
            }

            val strings = ArrayList<String>()
            val invokes = ArrayList<Op.Invoke>()
            val ops = ArrayList<Op>()

            var pc = 0
            while (pc < insnsSize) {
                val word0 = codeUnit(insnsOff, pc)
                val opcode = word0 and 0xFF
                val width = instructionWidth(insnsOff, pc, word0, opcode, insnsSize)
                if (width <= 0 || pc + width > insnsSize) break

                when (opcode) {
                    0x1a -> { // const-string vAA, string@BBBB
                        val s = string(codeUnit(insnsOff, pc + 1))
                        strings += s
                        ops += Op.ConstString(s)
                    }
                    0x1b -> { // const-string/jumbo vAA, string@BBBBBBBB
                        val idx = codeUnit(insnsOff, pc + 1) or (codeUnit(insnsOff, pc + 2) shl 16)
                        val s = string(idx)
                        strings += s
                        ops += Op.ConstString(s)
                    }
                    0x22 -> { // new-instance vAA, type@BBBB
                        type(codeUnit(insnsOff, pc + 1))?.let { ops += Op.NewInstance(it) }
                    }
                    in 0x52..0x58 -> { // iget*
                        fieldRef(codeUnit(insnsOff, pc + 1))?.let { ref ->
                            ops += Op.FieldGet(ref.owner, ref.name, ref.type, isStatic = false)
                        }
                    }
                    in 0x59..0x5f -> { // iput*
                        fieldRef(codeUnit(insnsOff, pc + 1))?.let { ref ->
                            ops += Op.FieldPut(ref.owner, ref.name, ref.type, isStatic = false)
                        }
                    }
                    in 0x60..0x66 -> { // sget*
                        fieldRef(codeUnit(insnsOff, pc + 1))?.let { ref ->
                            ops += Op.FieldGet(ref.owner, ref.name, ref.type, isStatic = true)
                        }
                    }
                    in 0x67..0x6d -> { // sput*
                        fieldRef(codeUnit(insnsOff, pc + 1))?.let { ref ->
                            ops += Op.FieldPut(ref.owner, ref.name, ref.type, isStatic = true)
                        }
                    }
                    in 0x6e..0x72, in 0x74..0x78, 0xfa, 0xfb -> { // invoke-*
                        methodRef(codeUnit(insnsOff, pc + 1))?.let { ref ->
                            val inv = Op.Invoke(ref.owner, ref.name, ref.descriptor)
                            invokes += inv
                            ops += inv
                        }
                    }
                    0xab, 0xc9 -> { // div-float, div-float/2addr
                        ops += Op.DivFloat
                    }
                    0xd0 -> { // add-int/lit16 vA, vB, #+CCCC
                        val lit16 = codeUnit(insnsOff, pc + 1).toShort().toInt()
                        if (lit16 == -1) ops += Op.AddIntMinusOne
                    }
                    0xd8 -> { // add-int/lit8 vAA, vBB, #+CC
                        val lit8 = (codeUnit(insnsOff, pc + 1) ushr 8).toByte().toInt()
                        if (lit8 == -1) ops += Op.AddIntMinusOne
                    }
                }
                pc += width
            }

            return DecodedMethod(header.name, header.descriptor, header.accessFlags, strings, invokes, ops)
        }

        private fun instructionWidth(insnsOff: Int, pc: Int, word0: Int, opcode: Int, insnsSize: Int): Int {
            if (opcode == 0x00) {
                return when (word0) {
                    0x0000 -> 1
                    0x0100 -> { // packed-switch-payload: 4 + size * 2
                        if (pc + 1 >= insnsSize) return insnsSize - pc
                        val size = codeUnit(insnsOff, pc + 1)
                        4 + size * 2
                    }
                    0x0200 -> { // sparse-switch-payload: 2 + size * 4
                        if (pc + 1 >= insnsSize) return insnsSize - pc
                        val size = codeUnit(insnsOff, pc + 1)
                        2 + size * 4
                    }
                    0x0300 -> { // fill-array-data-payload: 4 + ceil(size * elementWidth / 2)
                        if (pc + 3 >= insnsSize) return insnsSize - pc
                        val elemWidth = codeUnit(insnsOff, pc + 1).toLong()
                        val elemCount = (codeUnit(insnsOff, pc + 2).toLong() and 0xFFFFL) or
                            ((codeUnit(insnsOff, pc + 3).toLong() and 0xFFFFL) shl 16)
                        val units = 4L + ((elemCount * elemWidth + 1L) ushr 1)
                        units.coerceAtMost((insnsSize - pc).toLong()).toInt()
                    }
                    else -> 1
                }
            }
            return OPCODE_WIDTHS[opcode].toInt()
        }

        private fun codeUnit(insnsOff: Int, pc: Int): Int {
            val abs = base + insnsOff + (pc shl 1)
            return (data[abs].toInt() and 0xFF) or ((data[abs + 1].toInt() and 0xFF) shl 8)
        }

        private fun u16(relOff: Int): Int {
            val abs = base + relOff
            return (data[abs].toInt() and 0xFF) or ((data[abs + 1].toInt() and 0xFF) shl 8)
        }

        private fun u32(relOff: Int): Int = readU32(data, base + relOff)

        private fun typeDescriptorIdx(typeIdx: Int): Int? {
            if (typeIdx < 0 || typeIdx >= typeIdsSize) return null
            return u32(typeIdsOff + typeIdx * 4)
        }

        private fun stringDataOff(stringIdx: Int): Int? {
            if (stringIdx < 0 || stringIdx >= stringIdsSize) return null
            val off = u32(stringIdsOff + stringIdx * 4)
            return if (off in 1 until fileSize) off else null
        }

        private fun string(stringIdx: Int): String = stringCache.getOrPut(stringIdx) {
            val off = stringDataOff(stringIdx) ?: return@getOrPut ""
            val c = Cursor(off)
            val utf16Size = c.readUleb128()
            decodeMutf8(c, utf16Size)
        }

        private fun decodeMutf8(c: Cursor, expectedUtf16: Int): String {
            val chars = CharArray(expectedUtf16.coerceAtLeast(0))
            var out = 0
            while (c.pos < fileSize) {
                val a = data[base + c.pos++].toInt() and 0xFF
                if (a == 0) break
                val ch: Char = when {
                    a < 0x80 -> a.toChar()
                    (a and 0xE0) == 0xC0 -> {
                        if (c.pos >= fileSize) break
                        val b = data[base + c.pos++].toInt() and 0xFF
                        (((a and 0x1F) shl 6) or (b and 0x3F)).toChar()
                    }
                    (a and 0xF0) == 0xE0 -> {
                        if (c.pos + 1 >= fileSize) break
                        val b = data[base + c.pos++].toInt() and 0xFF
                        val d = data[base + c.pos++].toInt() and 0xFF
                        (((a and 0x0F) shl 12) or ((b and 0x3F) shl 6) or (d and 0x3F)).toChar()
                    }
                    else -> '\uFFFD'
                }
                if (out < chars.size) {
                    chars[out++] = ch
                } else {
                    // Fallback if utf16Size header was conservative.
                    val grown = chars.copyOf(out + 16)
                    grown[out++] = ch
                    return buildRemainingMutf8(grown, out, c)
                }
            }
            return String(chars, 0, out)
        }

        private fun buildRemainingMutf8(initial: CharArray, initialLen: Int, c: Cursor): String {
            val sb = StringBuilder(initialLen + 16).append(initial, 0, initialLen)
            while (c.pos < fileSize) {
                val a = data[base + c.pos++].toInt() and 0xFF
                if (a == 0) break
                when {
                    a < 0x80 -> sb.append(a.toChar())
                    (a and 0xE0) == 0xC0 && c.pos < fileSize -> {
                        val b = data[base + c.pos++].toInt() and 0xFF
                        sb.append((((a and 0x1F) shl 6) or (b and 0x3F)).toChar())
                    }
                    (a and 0xF0) == 0xE0 && c.pos + 1 < fileSize -> {
                        val b = data[base + c.pos++].toInt() and 0xFF
                        val d = data[base + c.pos++].toInt() and 0xFF
                        sb.append((((a and 0x0F) shl 12) or ((b and 0x3F) shl 6) or (d and 0x3F)).toChar())
                    }
                    else -> sb.append('\uFFFD')
                }
            }
            return sb.toString()
        }

        private fun type(typeIdx: Int): String? {
            val descIdx = typeDescriptorIdx(typeIdx) ?: return null
            return string(descIdx)
        }

        private fun readTypeList(relOff: Int): List<String> {
            if (relOff <= 0 || relOff + 4 > fileSize) return emptyList()
            val count = u32(relOff)
            if (count <= 0 || relOff.toLong() + 4L + count.toLong() * 2L > fileSize.toLong()) return emptyList()
            val out = ArrayList<String>(count)
            for (i in 0 until count) {
                val tIdx = u16(relOff + 4 + i * 2)
                type(tIdx)?.let { out += it }
            }
            return out
        }

        private fun protoDescriptor(protoIdx: Int): String = protoCache.getOrPut(protoIdx) {
            if (protoIdx < 0 || protoIdx >= protoIdsSize) return@getOrPut ""
            val off = protoIdsOff + protoIdx * 12
            val retType = type(u32(off + 4)) ?: ""
            val paramsOff = u32(off + 8)
            if (paramsOff == 0) {
                "()$retType"
            } else {
                val params = readTypeList(paramsOff)
                buildString {
                    append('(')
                    for (p in params) append(p)
                    append(')')
                    append(retType)
                }
            }
        }

        private data class FieldRef(val owner: String, val type: String, val name: String)
        private data class MethodRef(val owner: String, val descriptor: String, val name: String)

        private fun fieldRef(fieldIdx: Int): FieldRef? {
            if (fieldIdx < 0 || fieldIdx >= fieldIdsSize) return null
            val off = fieldIdsOff + fieldIdx * 8
            val owner = type(u16(off)) ?: return null
            val fieldType = type(u16(off + 2)) ?: return null
            val name = string(u32(off + 4))
            return FieldRef(owner, fieldType, name)
        }

        private fun methodRef(methodIdx: Int): MethodRef? {
            if (methodIdx < 0 || methodIdx >= methodIdsSize) return null
            val off = methodIdsOff + methodIdx * 8
            val owner = type(u16(off)) ?: return null
            val desc = protoDescriptor(u16(off + 2))
            val name = string(u32(off + 4))
            return MethodRef(owner, desc, name)
        }

        private inner class Cursor(var pos: Int) {
            fun readUleb128(): Int {
                var result = 0
                var shift = 0
                while (pos < fileSize && shift <= 28) {
                    val b = data[base + pos++].toInt() and 0xFF
                    result = result or ((b and 0x7F) shl shift)
                    if ((b and 0x80) == 0) break
                    shift += 7
                }
                return result
            }
        }

        companion object {
            fun parse(slice: DexSlice): DexFile? {
                val data = slice.data
                val base = slice.offset
                val len = slice.length
                if (base < 0 || len < DEX_HEADER_SIZE || base + len > data.size) return null
                if (!isValidDexMagic(data, base)) return null
                val fileSize = readU32(data, base + 0x20)
                val headerSize = readU32(data, base + 0x24)
                val endianTag = readU32(data, base + 0x28)
                if (headerSize != DEX_HEADER_SIZE || endianTag != DEX_ENDIAN_CONSTANT) return null
                if (fileSize < DEX_HEADER_SIZE || fileSize > len) return null
                return DexFile(
                    data = data,
                    base = base,
                    fileSize = fileSize,
                    stringIdsSize = readU32(data, base + 0x38),
                    stringIdsOff = readU32(data, base + 0x3C),
                    typeIdsSize = readU32(data, base + 0x40),
                    typeIdsOff = readU32(data, base + 0x44),
                    protoIdsSize = readU32(data, base + 0x48),
                    protoIdsOff = readU32(data, base + 0x4C),
                    fieldIdsSize = readU32(data, base + 0x50),
                    fieldIdsOff = readU32(data, base + 0x54),
                    methodIdsSize = readU32(data, base + 0x58),
                    methodIdsOff = readU32(data, base + 0x5C),
                    classDefsSize = readU32(data, base + 0x60),
                    classDefsOff = readU32(data, base + 0x64),
                )
            }
        }
    }

    private fun isValidDexMagic(bytes: ByteArray, off: Int): Boolean {
        if (off < 0 || off + 8 > bytes.size) return false
        return bytes[off] == 'd'.code.toByte() &&
            bytes[off + 1] == 'e'.code.toByte() &&
            bytes[off + 2] == 'x'.code.toByte() &&
            bytes[off + 3] == '\n'.code.toByte() &&
            bytes[off + 4] == '0'.code.toByte() &&
            bytes[off + 5] in '3'.code.toByte()..'4'.code.toByte() &&
            bytes[off + 6] in '0'.code.toByte()..'9'.code.toByte() &&
            bytes[off + 7] == 0.toByte()
    }

    private fun readU32(bytes: ByteArray, off: Int): Int =
        (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)

    // Standard Dalvik bytecode instruction lengths in 16-bit code units (opcodes 0x00..0xFF).
    private val OPCODE_WIDTHS = byteArrayOf(
        // 0x00..0x0f: nop, move*, move-result*, move-exception, return*
        1, 1, 2, 3, 1, 2, 3, 1, 2, 3, 1, 1, 1, 1, 1, 1,
        // 0x10..0x1f: return-wide/obj, const*, const-string(/jumbo), const-class, monitor*, check-cast
        1, 1, 1, 2, 3, 2, 2, 3, 5, 2, 2, 3, 2, 1, 1, 2,
        // 0x20..0x2f: instance-of, array-length, new-*, filled-new-array*, fill-array-data, throw, goto*, switch*, cmp*
        2, 1, 2, 2, 3, 3, 3, 1, 1, 2, 3, 3, 3, 2, 2, 2,
        // 0x30..0x3f: cmp*, if-*, unused(0x3e..0x3f)
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1,
        // 0x40..0x4f: unused(0x40..0x43), aget*, aput*
        1, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        // 0x50..0x5f: aput-char/short, iget*, iput*
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        // 0x60..0x6f: sget*, sput*, invoke-virtual/super
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 3,
        // 0x70..0x7f: invoke-direct/static/interface, unused(0x73), invoke-*/range, unused(0x79..0x7a), unary(0x7b..0x7f)
        3, 3, 3, 1, 3, 3, 3, 3, 3, 1, 1, 1, 1, 1, 1, 1,
        // 0x80..0x8f: unary conversions
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        // 0x90..0x9f: binary int/long
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        // 0xa0..0xaf: binary long/float/double (0xab = div-float)
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        // 0xb0..0xbf: binary/2addr int/long
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        // 0xc0..0xcf: binary/2addr long/float/double (0xc9 = div-float/2addr)
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        // 0xd0..0xdf: binary/lit16 (0xd0..0xd7), binary/lit8 (0xd8..0xdf)
        2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2,
        // 0xe0..0xef: binary/lit8 (0xe0..0xe2), unused(0xe3..0xef)
        2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1,
        // 0xf0..0xff: unused(0xf0..0xf9), invoke-polymorphic(/range), invoke-custom(/range), const-method-handle/type
        1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 4, 4, 3, 3, 2, 2,
    )
}
