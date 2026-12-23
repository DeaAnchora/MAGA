package io.maga.hyperos.pageblur.xposed

import android.app.WallpaperManager.FLAG_SYSTEM
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.view.SurfaceHolder
import java.io.File
import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

internal class WallpaperAbiMismatchException(
    val missingSymbols: List<String>,
    cause: Throwable? = null,
) : IllegalStateException(
    "Missing core wallpaper ABI symbols (${missingSymbols.size}): ${missingSymbols.joinToString(", ")}",
    cause,
)

internal class WallpaperAbi(
    private val loader: ClassLoader,
    val symbols: WallpaperSymbolMap = WallpaperSymbolMap(),
    val resolutionSource: String = "reflection",
    val scanMs: Long = 0L,
    private val allowLegacyFallback: Boolean = (resolutionSource == "reflection"),
) {
    private val core: CoreSchema = resolveCoreSchema(loader)

    val outer: Class<*> = core.outer
    val engine: Class<*> = core.engine
    val desktop: Class<*> = core.desktop
    val app: Class<*> = core.app
    val engineService: Class<*> = core.engineService
    val image: Class<*> = core.image
    val impl: Class<*> = core.impl
    val renderer: Class<*> = core.renderer
    val rendererBase: Class<*> = core.rendererBase
    val animatorBase: Class<*> = core.animatorBase
    val animator: Class<*> = core.animator
    val glass: Class<*> = core.glass
    val up: Class<*> = core.up
    val holderClass: Class<*> = SurfaceHolder::class.java

    // Optional classes (missing class degrades only dependent optional features).
    val system: Class<*>? = optionalType("utils.SystemSettingUtils")
    private val build: Class<*>? = optionalType("utils.SystemBuildUtil")
    private val controller: Class<*>? = optionalType("manager.WallpaperServiceController")
    private val managerService: Class<*>? = optionalType("server.MiuiWallpaperManagerService")

    val offsetsTypes = arrayOf(
        Float::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!,
        Float::class.javaPrimitiveType!!, Float::class.javaPrimitiveType!!,
        Int::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
    )

    // Core unobfuscated lifecycle & rendering methods (validated upfront with exact missing reporting).
    val appOnCreate: Method
    val engineOnCreate: Method
    val engineOnSurfaceCreated: Method
    val engineOnSurfaceDestroyed: Method
    val engineOnDestroy: Method
    val engineOnVisibilityChanged: Method
    val offsets: Method
    val makeAnimator: Method
    val draw: Method
    val rendererDraw: Method
    val setRadius: Method
    val setShadow: Method
    val getRadius: Method
    val refresh: Method
    val effectType: Method

    // Core obfuscated entry points (validated upfront; engineInstall falls back to all matching signatures).
    internal val exactEngineInstallMethod: Method?
    val engineInstallMethods: List<Method>
    val desktopFactoryMethod: Method

    init {
        val missing = mutableListOf<String>()
        fun req(owner: Class<*>, name: String, vararg args: Class<*>): Method? =
            findMethod(owner, name, *args).also {
                if (it == null) {
                    missing += "${owner.simpleName}.$name(${args.joinToString(",") { a -> a.simpleName }})"
                }
            }

        val mAppOnCreate = req(app, "onCreate")
        val mEngineOnCreate = req(engine, "onCreate", holderClass)
        val mEngineOnSurfaceCreated = req(engine, "onSurfaceCreated", holderClass)
        val mEngineOnSurfaceDestroyed = req(engine, "onSurfaceDestroyed", holderClass)
        val mEngineOnDestroy = req(engine, "onDestroy")
        val mEngineOnVisibilityChanged = req(engine, "onVisibilityChanged", Boolean::class.javaPrimitiveType!!)
        val mOffsets = req(engine, "onOffsetsChanged", *offsetsTypes)
        val mMakeAnimator = req(renderer, "getAnimatorProgram", Context::class.java)
        val mDraw = req(
            glass, "commonDraw",
            Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!, Boolean::class.javaPrimitiveType!!,
        )
        val mRendererDraw = req(rendererBase, "onDrawFrame")
        val mSetRadius = req(glass, "setRadius", Float::class.javaPrimitiveType!!)
        val mSetShadow = req(glass, "setShadowRatio", Float::class.javaPrimitiveType!!)
        val mGetRadius = req(glass, "getBlurRadius")
        val mRefresh = req(animatorBase, "refresh")
        val mEffectType = req(animatorBase, "getEffectType")

        val resolvedInstall = resolveDeclaredMethod(
            owner = engine,
            candidateName = symbols.engineInstallMethod,
            legacyName = null, // Fallback to all matching signatures below is strictly safer across devices.
            isStatic = false,
            returnType = Void.TYPE,
            allowUniqueFallback = true,
            params = arrayOf(String::class.java, Int::class.javaPrimitiveType!!, engineService),
        )
        val allInstallCandidates = engine.declaredMethods.filter { m ->
            !Modifier.isStatic(m.modifiers) &&
                m.returnType == Void.TYPE &&
                m.parameterTypes.contentEquals(
                    arrayOf(String::class.java, Int::class.javaPrimitiveType!!, engineService),
                )
        }.onEach { it.isAccessible = true }
        val finalInstalls = if (resolvedInstall != null) listOf(resolvedInstall) else allInstallCandidates
        if (finalInstalls.isEmpty()) {
            missing += "UniversalEngine.<install>(String,int,EngineService)"
        }

        val resolvedFactory = resolveDeclaredMethod(
            owner = desktop,
            candidateName = symbols.desktopFactoryMethod,
            legacyName = "b",
            isStatic = false,
            returnType = engineService,
            allowUniqueFallback = true,
            params = emptyArray(),
        )
        if (resolvedFactory == null) {
            missing += "DesktopEngine.<factory>()EngineService"
        }

        if (missing.isNotEmpty()) {
            throw WallpaperAbiMismatchException(missing)
        }

        appOnCreate = mAppOnCreate!!
        engineOnCreate = mEngineOnCreate!!
        engineOnSurfaceCreated = mEngineOnSurfaceCreated!!
        engineOnSurfaceDestroyed = mEngineOnSurfaceDestroyed!!
        engineOnDestroy = mEngineOnDestroy!!
        engineOnVisibilityChanged = mEngineOnVisibilityChanged!!
        offsets = mOffsets!!
        makeAnimator = mMakeAnimator!!
        draw = mDraw!!
        rendererDraw = mRendererDraw!!
        setRadius = mSetRadius!!
        setShadow = mSetShadow!!
        getRadius = mGetRadius!!
        refresh = mRefresh!!
        effectType = mEffectType!!
        exactEngineInstallMethod = resolvedInstall
        engineInstallMethods = finalInstalls
        desktopFactoryMethod = resolvedFactory!!
    }

    // Optional unobfuscated hooks.
    val desktopCtor: Constructor<*>? = runCatching {
        impl.getDeclaredConstructor(outer).apply { isAccessible = true }
    }.getOrNull()

    val updateImage: Method? = optionalInstanceVoid(
        impl, "onWallpaperUpdate", String::class.java, Int::class.javaPrimitiveType!!,
    )

    val onCommand: Method? = runCatching {
        val int = Int::class.javaPrimitiveType!!
        findMethod(engine, "onCommand", String::class.java, int, int, int, Bundle::class.java,
            Boolean::class.javaPrimitiveType!!)?.also {
            check(it.returnType == Bundle::class.java && !Modifier.isStatic(it.modifiers))
        }
    }.getOrNull()

    val onAmbientModeChanged: Method? = optionalInstanceVoid(
        engine, "onAmbientModeChanged", Boolean::class.javaPrimitiveType!!, Long::class.javaPrimitiveType!!,
    )

    // WallpaperServiceController calls hideKeyguardWallpaper() on shared bitmap reloads
    // even while locked in AOD. The no-argument overload is not an unlock signal.
    val hideKeyguardAnim: Method? = optionalInstanceVoid(
        impl, "hideKeyguardWallpaper", Boolean::class.javaPrimitiveType!!, Int::class.javaPrimitiveType!!,
    )

    val showUnlockAnim: Method? = optionalInstanceVoid(impl, "showWallpaperUnlockAnim")

    val onSurfaceChanged: Method? = optionalInstanceVoid(
        engine, "onSurfaceChanged", holderClass, Integer.TYPE, Integer.TYPE, Integer.TYPE,
    )

    val onConfigChanged: Method? = optionalInstanceVoid(
        image, "onConfigurationChanged", Configuration::class.java,
    )

    // All non-static (int, String) -> void replacement methods on DesktopEngine (discovered via signature reflection).
    val desktopReplacements: List<Method> = desktop.declaredMethods.filter { m ->
        !Modifier.isStatic(m.modifiers) &&
            m.returnType == Void.TYPE &&
            m.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType!!, String::class.java))
    }.onEach { it.isAccessible = true }

    // Optional obfuscated members (strictly nullable for graceful degradation).
    val suppressOffsets: Method? = build?.let { cls ->
        resolveDeclaredMethod(
            owner = cls,
            candidateName = symbols.suppressOffsetsMethod,
            legacyName = "e",
            isStatic = true,
            returnType = Boolean::class.javaPrimitiveType!!,
            allowUniqueFallback = true,
            params = emptyArray(),
        )
    }

    val getEffect: Method? = system?.let { cls ->
        resolveDeclaredMethod(
            owner = cls,
            candidateName = symbols.getEffectMethod,
            legacyName = "i",
            isStatic = true,
            returnType = Int::class.javaPrimitiveType!!,
            allowUniqueFallback = true,
            params = arrayOf(Int::class.javaPrimitiveType!!),
        )
    }

    val scrollSetting: Method? = system?.let { cls ->
        resolveDeclaredMethod(
            owner = cls,
            candidateName = symbols.scrollSettingMethod,
            legacyName = "p",
            isStatic = true,
            returnType = Boolean::class.javaPrimitiveType!!,
            allowUniqueFallback = true,
            params = emptyArray(),
        )
    }

    val setScrollSpan: Method? = system?.let { cls ->
        resolveDeclaredMethod(
            owner = cls,
            candidateName = symbols.setScrollSpanMethod,
            legacyName = "y",
            isStatic = true,
            returnType = Void.TYPE,
            allowUniqueFallback = true,
            params = arrayOf(Int::class.javaPrimitiveType!!),
        )
    }

    val imageUpdateJob: Class<*>? = resolveRunnableClass(
        candidateName = symbols.imageUpdateJobClass,
        legacyName = "com.miui.miwallpaper.utils.f",
    )

    val imageUpdateJobRun: Method? = imageUpdateJob?.let { cls ->
        runCatching {
            cls.getDeclaredMethod("run").takeIf {
                !Modifier.isStatic(it.modifiers) &&
                    !Modifier.isAbstract(it.modifiers) &&
                    it.returnType == Void.TYPE
            }?.apply { isAccessible = true }
        }.getOrNull()
    }

    val imageSource: Field? = resolveDeclaredField(
        owner = impl,
        candidateName = symbols.imageSourceField,
        legacyName = "C",
        isStatic = false,
        exactType = String::class.java,
        allowUniqueFallback = true,
    )

    val panCheck: Method? = resolveDeclaredMethod(
        owner = impl,
        candidateName = symbols.panCheckMethod,
        legacyName = "c0",
        isStatic = false,
        returnType = Boolean::class.javaPrimitiveType!!,
        allowUniqueFallback = true,
        params = emptyArray(),
    )

    val cropStepCalc: Method? = resolveDeclaredMethod(
        owner = impl,
        candidateName = symbols.cropStepCalcMethod,
        legacyName = "e0",
        isStatic = false,
        returnType = Void.TYPE,
        allowUniqueFallback = true,
        params = emptyArray(),
    )

    val pages: Field? = resolveDeclaredField(
        owner = impl,
        candidateName = symbols.pagesField,
        legacyName = "A",
        isStatic = false,
        exactType = Int::class.javaPrimitiveType!!,
        allowUniqueFallback = true,
    )

    val cropStep: Field? = resolveDeclaredField(
        owner = impl,
        candidateName = symbols.cropStepField,
        legacyName = "z",
        isStatic = false,
        exactType = Float::class.javaPrimitiveType!!,
        allowUniqueFallback = true,
    )

    val drawFrameMethod: Method? = resolveDeclaredMethod(
        owner = image,
        candidateName = symbols.drawFrameMethod,
        legacyName = "M",
        isStatic = false,
        returnType = Void.TYPE,
        allowUniqueFallback = true,
        params = arrayOf(Boolean::class.javaPrimitiveType!!),
    )

    internal val idleTeardownField: Field? = resolveRunnableField(
        owner = image,
        candidateName = symbols.idleTeardownField,
        legacyName = "p",
        excludeName = null,
    )

    internal val cacheReleaseField: Field? = resolveRunnableField(
        owner = image,
        candidateName = symbols.cacheReleaseField,
        legacyName = "v",
        excludeName = idleTeardownField?.name,
    )

    val idleTeardownRun: Method? = concreteRunMethod(idleTeardownField?.type)

    val idleRunnableHooks: List<Method> = listOfNotNull(
        idleTeardownRun,
        concreteRunMethod(cacheReleaseField?.type),
    ).distinct()

    val setKeyguardLocked: Method? = controller?.let { cls ->
        resolveDeclaredMethod(
            owner = cls,
            candidateName = symbols.setKeyguardLockedMethod,
            legacyName = "M",
            isStatic = false,
            returnType = Void.TYPE,
            allowUniqueFallback = true,
            params = arrayOf(Boolean::class.javaPrimitiveType!!),
        )
    }

    internal val shaderInstanceMethod: Method? = managerService?.let { cls ->
        resolveDeclaredMethod(
            owner = cls,
            candidateName = symbols.shaderInstanceMethod,
            legacyName = "p",
            isStatic = true,
            returnType = cls,
            allowUniqueFallback = true,
            params = emptyArray(),
        )
    }

    internal val shaderIdMethod: Method? = managerService?.let { cls ->
        resolveDeclaredMethod(
            owner = cls,
            candidateName = symbols.shaderIdMethod,
            legacyName = "y",
            isStatic = false,
            returnType = Int::class.javaPrimitiveType!!,
            allowUniqueFallback = true,
            params = arrayOf(Int::class.javaPrimitiveType!!),
        )
    }

    val shaderLookup: Pair<Method, Method>? =
        if (shaderInstanceMethod != null && shaderIdMethod != null) {
            shaderInstanceMethod to shaderIdMethod
        } else null

    // Structural fields (resolved dynamically by declared type so R8 field renaming cannot break binding).
    private val serviceField = Ref("f", engineService, impl)
    private val rendererField = Ref("H", renderer, renderer)
    private val animatorField = Ref("mAnimator", animatorBase, animatorBase)
    private val glassField = Ref("mBlurGlassAnimGLProgram", glass, glass)
    private val upField = Ref("mUpSamplingAnimGLProgram", up, up)
    private val workerHandlerField: Field? = image.declaredFields
        .filter { !Modifier.isStatic(it.modifiers) && Handler::class.java.isAssignableFrom(it.type) }
        .singleOrNull()?.apply { isAccessible = true }
    private val handlerFallbackField = Ref("f", Handler::class.java, Handler::class.java)
    private val shadowField: Field? = runCatching {
        up.getDeclaredField("mShadowRatio").takeIf {
            !Modifier.isStatic(it.modifiers) && it.type == Float::class.javaPrimitiveType
        }?.apply { isAccessible = true }
    }.getOrNull()

    private val implHolderFields = ConcurrentHashMap<Class<*>, List<Field>>()
    private val named = ConcurrentHashMap<Pair<Class<*>, String>, List<Field>>()

    // Resolution tracking for diagnostics & tests.
    private val trackedCapabilities: List<Pair<String, Boolean>> = listOf(
        WallpaperSymbolMap.KEY_ENGINE_INSTALL to (exactEngineInstallMethod != null),
        WallpaperSymbolMap.KEY_DESKTOP_FACTORY to true,
        WallpaperSymbolMap.KEY_GET_EFFECT to (getEffect != null),
        WallpaperSymbolMap.KEY_SCROLL_SETTING to (scrollSetting != null),
        WallpaperSymbolMap.KEY_SET_SCROLL_SPAN to (setScrollSpan != null),
        WallpaperSymbolMap.KEY_SUPPRESS_OFFSETS to (suppressOffsets != null),
        WallpaperSymbolMap.KEY_IMAGE_UPDATE_JOB to (imageUpdateJobRun != null),
        WallpaperSymbolMap.KEY_IMAGE_SOURCE to (imageSource != null),
        WallpaperSymbolMap.KEY_PAN_CHECK to (panCheck != null),
        WallpaperSymbolMap.KEY_CROP_STEP_CALC to (cropStepCalc != null),
        WallpaperSymbolMap.KEY_CROP_STEP to (cropStep != null),
        WallpaperSymbolMap.KEY_PAGES to (pages != null),
        WallpaperSymbolMap.KEY_DRAW_FRAME to (drawFrameMethod != null),
        WallpaperSymbolMap.KEY_IDLE_TEARDOWN to (idleTeardownField != null && idleTeardownRun != null),
        WallpaperSymbolMap.KEY_CACHE_RELEASE to (cacheReleaseField != null),
        WallpaperSymbolMap.KEY_SET_KEYGUARD_LOCKED to (setKeyguardLocked != null),
        WallpaperSymbolMap.KEY_SHADER_INSTANCE to (shaderInstanceMethod != null),
        WallpaperSymbolMap.KEY_SHADER_ID to (shaderIdMethod != null),
    )

    val totalTrackedSymbols: Int = trackedCapabilities.size
    val resolvedTrackedSymbols: Int = trackedCapabilities.count { it.second }
    val degradedSymbols: List<String> = trackedCapabilities.filter { !it.second }.map { it.first }

    fun summary(): String =
        "source=$resolutionSource, scanMs=$scanMs, resolved=$resolvedTrackedSymbols/$totalTrackedSymbols, " +
            "degraded=[${degradedSymbols.joinToString(",")}]"

    internal fun matchesCachedSymbols(cached: WallpaperSymbolMap): Boolean {
        if (cached.isEmpty()) return false
        fun ok(expected: String?, actual: String?): Boolean = expected == null || expected == actual
        return ok(cached.engineInstallMethod, exactEngineInstallMethod?.name) &&
            ok(cached.desktopFactoryMethod, desktopFactoryMethod.name) &&
            ok(cached.getEffectMethod, getEffect?.name) &&
            ok(cached.scrollSettingMethod, scrollSetting?.name) &&
            ok(cached.setScrollSpanMethod, setScrollSpan?.name) &&
            ok(cached.suppressOffsetsMethod, suppressOffsets?.name) &&
            ok(cached.imageUpdateJobClass, if (imageUpdateJobRun != null) imageUpdateJob?.name else null) &&
            ok(cached.imageSourceField, imageSource?.name) &&
            ok(cached.panCheckMethod, panCheck?.name) &&
            ok(cached.cropStepCalcMethod, cropStepCalc?.name) &&
            ok(cached.cropStepField, cropStep?.name) &&
            ok(cached.pagesField, pages?.name) &&
            ok(cached.drawFrameMethod, drawFrameMethod?.name) &&
            ok(cached.idleTeardownField, idleTeardownField?.name) &&
            ok(cached.cacheReleaseField, cacheReleaseField?.name) &&
            ok(cached.setKeyguardLockedMethod, setKeyguardLocked?.name) &&
            ok(cached.shaderInstanceMethod, shaderInstanceMethod?.name) &&
            ok(cached.shaderIdMethod, shaderIdMethod?.name)
    }

    fun shaderIdOf(which: Int): Int = runCatching {
        val (instance, shader) = shaderLookup ?: return -1
        val service = instance.invoke(null) ?: return -1
        shader.invoke(service, which) as? Int ?: -1
    }.getOrDefault(-1)

    fun nativeSuppressesOffsets(): Boolean = suppressOffsets?.let {
        runCatching { it.invoke(null) == true }.getOrDefault(true)
    } ?: true

    fun rendererPanCandidate(effectOverride: Int? = null): Boolean {
        if (effectOverride != null && effectOverride >= 0) return effectOverride == 0 || effectOverride == 3
        val getter = getEffect ?: return true
        return runCatching { getter.invoke(null, FLAG_SYSTEM).let { it == 0 || it == 3 } }.getOrDefault(true)
    }

    fun cacheReleaseOf(impl: Any): Runnable? = runCatching {
        cacheReleaseField?.get(impl) as? Runnable
    }.getOrNull()

    fun idleTeardownOf(impl: Any): Runnable? = runCatching {
        idleTeardownField?.get(impl) as? Runnable
    }.getOrNull()

    fun jobImpl(job: Any): Any? = findImplFieldOwner(job)

    fun idleTeardownImpl(runnable: Any): Any? = findImplFieldOwner(runnable)

    private fun findImplFieldOwner(holder: Any): Any? = runCatching {
        val fields = implHolderFields.getOrPut(holder.javaClass) {
            val all = generateSequence(holder.javaClass as Class<*>?) { it.superclass }
                .takeWhile { it != Any::class.java }
                .flatMap { it.declaredFields.asSequence() }
                .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive && it.type.isAssignableFrom(impl) }
                .mapNotNull { runCatching { it.apply { isAccessible = true } }.getOrNull() }
                .toList()
            // Prefer more specific typed fields (DesktopImageEngineImpl / ImageEngineImpl) over Object.
            all.sortedByDescending { image.isAssignableFrom(it.type) }
        }
        for (field in fields) {
            val value = field.get(holder)
            if (value != null && value.javaClass == impl) return@runCatching value
        }
        null
    }.getOrNull()

    fun implOf(owner: Any): Any? = serviceField.read(owner)?.takeIf { it.javaClass == impl }
    fun rendererOf(owner: Any) = rendererField.read(owner)
    fun animatorOf(owner: Any) = animatorField.read(owner)
    fun glassOf(owner: Any) = glassField.read(owner)

    fun handlerOf(owner: Any): Handler? = runCatching {
        workerHandlerField?.get(owner) as? Handler
    }.getOrNull() ?: (handlerFallbackField.read(owner) as? Handler)

    fun initialShadow(owner: Any): Float = runCatching {
        val field = shadowField ?: return 0f
        upField.read(owner)?.let { field.getFloat(it) } ?: 0f
    }.getOrDefault(0f)

    private fun read(obj: Any?, name: String): Any? {
        obj ?: return null
        val fields = named.getOrPut(obj.javaClass to name) {
            generateSequence(obj.javaClass as Class<*>?) { it.superclass }.mapNotNull {
                runCatching { it.getDeclaredField(name).apply { isAccessible = true } }.getOrNull()
            }.take(1).toList()
        }
        return fields.firstOrNull()?.get(obj)
    }

    fun surfaceSize(renderer: Any) = runCatching {
        (read(renderer, "mSurfaceSize") as? android.graphics.Rect)?.takeUnless { it.isEmpty }
    }.getOrNull()

    fun systemTexture(renderer: Any, animator: Any?, glass: Any?, w: Int, h: Int) = runCatching {
        val id = (read(glass, "mMainTextureId") as? Int)?.takeIf { it > 0 } ?: sequenceOf(
            glass, animator, read(animator, "mAnimImageGLProgram"), read(animator, "mGLProgram"),
            read(renderer, "mAnimImageGLProgram"),
        ).filterNotNull().firstNotNullOfOrNull { program ->
            (read(read(program, "mAnimImageGLWallpaper"), "mTextureId") as? Int)?.takeIf { it > 0 }
        } ?: return@runCatching null
        val size = runCatching dimensions@{
            val tex = read(renderer, "mTexture") ?: return@dimensions null
            generateSequence(tex.javaClass as Class<*>?) { it.superclass }.firstNotNullOfOrNull {
                runCatching { method(it, "getTextureDimensions").invoke(tex) as? android.graphics.Rect }.getOrNull()
            }
        }.getOrNull()?.takeUnless { it.isEmpty }
        io.maga.hyperos.dualwallpaper.WallpaperTexture(id, size?.width() ?: w, size?.height() ?: h)
    }.getOrNull()

    fun method(owner: Class<*>, name: String, vararg args: Class<*>): Method =
        owner.getDeclaredMethod(name, *args).apply { isAccessible = true }

    private fun optionalType(suffix: String): Class<*>? = runCatching {
        Class.forName("com.miui.miwallpaper.$suffix", false, loader)
    }.getOrNull()

    private fun optionalInstanceVoid(owner: Class<*>, name: String, vararg parameters: Class<*>): Method? =
        runCatching {
            findMethod(owner, name, *parameters)?.takeIf {
                !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE
            }
        }.getOrNull()

    private fun findMethod(owner: Class<*>, name: String, vararg args: Class<*>): Method? {
        for (cls in generateSequence(owner as Class<*>?) { it.superclass }.takeWhile { it != Any::class.java }) {
            val found = runCatching { cls.getDeclaredMethod(name, *args).apply { isAccessible = true } }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private fun resolveDeclaredMethod(
        owner: Class<*>,
        candidateName: String?,
        legacyName: String?,
        isStatic: Boolean,
        returnType: Class<*>,
        allowUniqueFallback: Boolean,
        params: Array<Class<*>>,
    ): Method? {
        fun validate(name: String): Method? = runCatching {
            val m = owner.getDeclaredMethod(name, *params)
            if (Modifier.isStatic(m.modifiers) == isStatic && m.returnType == returnType) {
                m.apply { isAccessible = true }
            } else null
        }.getOrNull()

        candidateName?.let(::validate)?.let { return it }

        if (allowUniqueFallback) {
            val matching = owner.declaredMethods.filter { m ->
                Modifier.isStatic(m.modifiers) == isStatic &&
                    m.returnType == returnType &&
                    m.parameterTypes.contentEquals(params)
            }
            if (matching.size == 1) return matching[0].apply { isAccessible = true }
        }

        if (allowLegacyFallback && legacyName != null) {
            validate(legacyName)?.let { return it }
        }
        return null
    }

    private fun resolveDeclaredField(
        owner: Class<*>,
        candidateName: String?,
        legacyName: String?,
        isStatic: Boolean,
        exactType: Class<*>,
        allowUniqueFallback: Boolean,
    ): Field? {
        fun validate(name: String): Field? = runCatching {
            val f = owner.getDeclaredField(name)
            if (Modifier.isStatic(f.modifiers) == isStatic && f.type == exactType) {
                f.apply { isAccessible = true }
            } else null
        }.getOrNull()

        candidateName?.let(::validate)?.let { return it }

        if (allowUniqueFallback) {
            val matching = owner.declaredFields.filter { f ->
                Modifier.isStatic(f.modifiers) == isStatic && f.type == exactType
            }
            if (matching.size == 1) return matching[0].apply { isAccessible = true }
        }

        if (allowLegacyFallback && legacyName != null) {
            validate(legacyName)?.let { return it }
        }
        return null
    }

    private fun resolveRunnableField(
        owner: Class<*>,
        candidateName: String?,
        legacyName: String?,
        excludeName: String?,
    ): Field? {
        fun validate(name: String): Field? {
            if (name == excludeName) return null
            return runCatching {
                val f = owner.getDeclaredField(name)
                if (!Modifier.isStatic(f.modifiers) && Runnable::class.java.isAssignableFrom(f.type)) {
                    f.apply { isAccessible = true }
                } else null
            }.getOrNull()
        }

        candidateName?.let(::validate)?.let { return it }
        if (allowLegacyFallback && legacyName != null) {
            validate(legacyName)?.let { return it }
        }
        return null
    }

    private fun resolveRunnableClass(candidateName: String?, legacyName: String?): Class<*>? {
        fun validate(name: String): Class<*>? = runCatching {
            val cls = Class.forName(name, false, loader)
            if (!cls.isInterface && !Modifier.isAbstract(cls.modifiers) && Runnable::class.java.isAssignableFrom(cls)) {
                cls
            } else null
        }.getOrNull()

        candidateName?.let(::validate)?.let { return it }
        if (allowLegacyFallback && legacyName != null) {
            validate(legacyName)?.let { return it }
        }
        return null
    }

    private fun concreteRunMethod(type: Class<*>?): Method? {
        if (type == null || type.isInterface || Modifier.isAbstract(type.modifiers)) return null
        return runCatching {
            type.getDeclaredMethod("run").takeIf {
                !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) && it.returnType == Void.TYPE
            }?.apply { isAccessible = true }
        }.getOrNull()
    }

    private class Ref(val preferred: String, val declared: Class<*>, val actual: Class<*>) {
        private val cache = ConcurrentHashMap<Class<*>, List<Field>>()
        fun read(owner: Any): Any? {
            val fields = cache.getOrPut(owner.javaClass) {
                generateSequence(owner.javaClass as Class<*>?) { it.superclass }
                    .flatMap { it.declaredFields.asSequence() }
                    .filter {
                        !Modifier.isStatic(it.modifiers) &&
                            (declared.isAssignableFrom(it.type) || actual.isAssignableFrom(it.type))
                    }
                    .mapNotNull { runCatching { it.apply { isAccessible = true } }.getOrNull() }
                    .toList()
            }
            val named = fields.firstOrNull { it.name == preferred }
            named?.get(owner)?.takeIf(actual::isInstance)?.let { return it }
            var match: Any? = null
            for (field in fields) {
                val value = field.get(owner)?.takeIf(actual::isInstance) ?: continue
                if (match != null && match !== value) return null
                match = value
            }
            return match
        }
    }

    private class CoreSchema(
        val outer: Class<*>,
        val engine: Class<*>,
        val desktop: Class<*>,
        val app: Class<*>,
        val engineService: Class<*>,
        val image: Class<*>,
        val impl: Class<*>,
        val renderer: Class<*>,
        val rendererBase: Class<*>,
        val animatorBase: Class<*>,
        val animator: Class<*>,
        val glass: Class<*>,
        val up: Class<*>,
    )

    companion object {
        fun create(loader: ClassLoader, appInfo: ApplicationInfo?): WallpaperAbi {
            val apkFile = appInfo?.sourceDir?.takeIf { it.isNotBlank() }?.let(::File)
            val splitFiles = appInfo?.splitSourceDirs?.mapNotNull { path ->
                path?.takeIf { it.isNotBlank() }?.let(::File)
            }.orEmpty()
            val cacheFile = WallpaperAbiCache.cacheFileFor(appInfo?.deviceProtectedDataDir)
            return resolve(loader, apkFile, splitFiles, cacheFile)
        }

        internal fun resolve(
            loader: ClassLoader,
            apkFile: File?,
            splitFiles: List<File> = emptyList(),
            cacheFile: File? = null,
            scanner: (File, List<File>) -> WallpaperSymbolMap? = WallpaperDexScanner::scanApk,
        ): WallpaperAbi {
            val fingerprint = apkFile?.let { WallpaperAbiCache.fingerprintFor(it, splitFiles) }

            // 1. Try validated persistent DE cache first.
            if (cacheFile != null && fingerprint != null) {
                val cached = WallpaperAbiCache.read(cacheFile, fingerprint)
                if (cached != null) {
                    val cachedAbi = runCatching {
                        WallpaperAbi(
                            loader = loader,
                            symbols = cached,
                            resolutionSource = "cache",
                            scanMs = 0L,
                            allowLegacyFallback = false,
                        )
                    }.getOrNull()
                    if (cachedAbi != null && cachedAbi.matchesCachedSymbols(cached)) {
                        return cachedAbi
                    }
                    // Stale or corrupt cache entry: invalidate and rescan from DEX once.
                    WallpaperAbiCache.invalidate(cacheFile)
                }
            }

            // 2. Targeted DEX/VDEX scan (and persist cache).
            if (apkFile != null && apkFile.isFile) {
                val startNs = System.nanoTime()
                val scanned = runCatching { scanner(apkFile, splitFiles) }.getOrNull()
                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                if (scanned != null && !scanned.isEmpty()) {
                    if (cacheFile != null && fingerprint != null) {
                        WallpaperAbiCache.write(cacheFile, fingerprint, scanned)
                    }
                    return WallpaperAbi(
                        loader = loader,
                        symbols = scanned,
                        resolutionSource = "dex",
                        scanMs = elapsedMs,
                        allowLegacyFallback = false,
                    )
                }
            }

            // 3 & 4. Pure signature-based reflection + validated legacy fallback + graceful null degradation.
            return WallpaperAbi(
                loader = loader,
                symbols = WallpaperSymbolMap(),
                resolutionSource = "reflection",
                scanMs = 0L,
                allowLegacyFallback = true,
            )
        }

        private fun resolveCoreSchema(loader: ClassLoader): CoreSchema {
            val missing = mutableListOf<String>()
            fun req(suffix: String): Class<*>? = runCatching {
                Class.forName("com.miui.miwallpaper.$suffix", false, loader)
            }.onFailure { missing += "com.miui.miwallpaper.$suffix" }.getOrNull()

            val outer = req("wallpaperservice.UniversalWallpaper")
            val engine = req("wallpaperservice.UniversalWallpaper\$UniversalEngine")
            val desktop = req("wallpaperservice.ImageWallpaper\$DesktopEngine")
            val app = req("MiWallpaperApplication")
            val engineService = req("wallpaperservice.service.EngineService")
            val image = req("wallpaperservice.impl.ImageEngineImpl")
            val impl = req("wallpaperservice.impl.desktop.DesktopImageEngineImpl")
            val renderer = req("container.openGL.DesktopAnimImageWallpaperRenderer")
            val rendererBase = req("opengl.ImageWallpaperRenderer")
            val animatorBase = req("opengl.ordinary.AnimatorProgram")
            val animator = req("opengl.guass.BlurGlassAnimatorProgram")
            val glass = req("opengl.guass.BlurGlassAnimGLProgram")
            val up = req("opengl.guass.UpSamplingAnimGLProgram")

            if (missing.isNotEmpty()) {
                throw WallpaperAbiMismatchException(missing)
            }
            return CoreSchema(
                outer = outer!!,
                engine = engine!!,
                desktop = desktop!!,
                app = app!!,
                engineService = engineService!!,
                image = image!!,
                impl = impl!!,
                renderer = renderer!!,
                rendererBase = rendererBase!!,
                animatorBase = animatorBase!!,
                animator = animator!!,
                glass = glass!!,
                up = up!!,
            )
        }
    }
}
