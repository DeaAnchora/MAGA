package io.maga.hyperos.pageblur.xposed

import android.os.Handler
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.URLClassLoader
import java.util.concurrent.atomic.AtomicInteger

class WallpaperAbiResolutionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun resolvesCompletelyScrambledObfuscatedNamesAndDynamicOwnerFields() {
        val loader = compileMockWallpaperClasses("scrambled", includeOptionalClasses = true)
        val symbols = WallpaperSymbolMap(
            engineInstallMethod = "x1",
            desktopFactoryMethod = "k1",
            getEffectMethod = "e1",
            scrollSettingMethod = "s1",
            setScrollSpanMethod = "s2",
            suppressOffsetsMethod = "b1",
            imageUpdateJobClass = "com.miui.miwallpaper.zz.Job99",
            imageSourceField = "src9",
            panCheckMethod = "p1",
            cropStepCalcMethod = "c1",
            cropStepField = "step9",
            pagesField = "pg9",
            drawFrameMethod = "d1",
            idleTeardownField = "t1",
            cacheReleaseField = "t2",
            setKeyguardLockedMethod = "k9",
            shaderInstanceMethod = "m1",
            shaderIdMethod = "m2",
        )

        val abi = WallpaperAbi(
            loader = loader,
            symbols = symbols,
            resolutionSource = "dex",
            scanMs = 12L,
            allowLegacyFallback = false,
        )

        assertEquals(18, abi.totalTrackedSymbols)
        assertEquals(18, abi.resolvedTrackedSymbols)
        assertTrue(abi.degradedSymbols.isEmpty())
        assertEquals("source=dex, scanMs=12, resolved=18/18, degraded=[]", abi.summary())

        assertEquals(listOf("x1"), abi.engineInstallMethods.map { it.name })
        assertEquals("k1", abi.desktopFactoryMethod.name)
        assertEquals(setOf("r1", "r2", "r3"), abi.desktopReplacements.map { it.name }.toSet())
        assertEquals("e1", abi.getEffect?.name)
        assertEquals("s1", abi.scrollSetting?.name)
        assertEquals("s2", abi.setScrollSpan?.name)
        assertEquals("b1", abi.suppressOffsets?.name)
        assertEquals("com.miui.miwallpaper.zz.Job99", abi.imageUpdateJob?.name)
        assertEquals("run", abi.imageUpdateJobRun?.name)
        assertEquals("src9", abi.imageSource?.name)
        assertEquals("p1", abi.panCheck?.name)
        assertEquals("c1", abi.cropStepCalc?.name)
        assertEquals("step9", abi.cropStep?.name)
        assertEquals("pg9", abi.pages?.name)
        assertEquals("d1", abi.drawFrameMethod?.name)
        assertEquals("t1", abi.idleTeardownField?.name)
        assertEquals("t2", abi.cacheReleaseField?.name)
        assertEquals(2, abi.idleRunnableHooks.size)
        assertEquals("k9", abi.setKeyguardLocked?.name)
        assertEquals("m1", abi.shaderInstanceMethod?.name)
        assertEquals("m2", abi.shaderIdMethod?.name)

        // Behavioral verification on live synthetic instances.
        assertFalse(abi.nativeSuppressesOffsets())
        assertTrue(abi.rendererPanCandidate())
        assertEquals(42, abi.shaderIdOf(1))

        val outerInstance = abi.outer.getDeclaredConstructor().newInstance()
        val implInstance = abi.desktopCtor!!.newInstance(outerInstance)

        // jobImpl must dynamically locate DesktopImageEngineImpl in scrambled Object field "q9" (not "b").
        val jobCtor = abi.imageUpdateJob!!.getDeclaredConstructor(Any::class.java, Any::class.java)
        val matchingJob = jobCtor.newInstance("ignored", implInstance)
        val unrelatedJob = jobCtor.newInstance("ignored", "not-an-impl")
        assertSame(implInstance, abi.jobImpl(matchingJob))
        assertNull(abi.jobImpl(unrelatedJob))

        // idleTeardownImpl must dynamically locate DesktopImageEngineImpl in scrambled owner field.
        val teardownRunnable = abi.idleTeardownOf(implInstance)
        val releaseRunnable = abi.cacheReleaseOf(implInstance)
        assertNotNull(teardownRunnable)
        assertNotNull(releaseRunnable)
        assertNotSame(teardownRunnable, releaseRunnable)
        assertSame(implInstance, abi.idleTeardownImpl(teardownRunnable!!))
        assertSame(implInstance, abi.idleTeardownImpl(releaseRunnable!!))

        // handlerOf must pick ImageEngineImpl's worker handler even when DesktopImageEngineImpl has a second Handler field.
        val workerHandlerField = abi.image.getDeclaredField("wH").apply { isAccessible = true }
        val mainHandlerField = abi.impl.getDeclaredField("mH").apply { isAccessible = true }
        val workerHandler = allocateStubHandler()
        val mainHandler = allocateStubHandler()
        workerHandlerField.set(implInstance, workerHandler)
        mainHandlerField.set(implInstance, mainHandler)
        assertSame(workerHandler, abi.handlerOf(implInstance))
    }

    @Test fun signatureReflectionResolvesUniqueMembersAndFallsBackToAllEngineInstallCandidates() {
        val loader = compileMockWallpaperClasses("sigonly", includeOptionalClasses = true)
        val abi = WallpaperAbi(
            loader = loader,
            symbols = WallpaperSymbolMap(),
            resolutionSource = "reflection",
            scanMs = 0L,
            allowLegacyFallback = true,
        )

        // Unique-signature members resolve purely by signature even with completely scrambled names.
        assertEquals("k1", abi.desktopFactoryMethod.name)
        assertEquals(setOf("x1", "q2"), abi.engineInstallMethods.map { it.name }.toSet())
        assertEquals(setOf("r1", "r2", "r3"), abi.desktopReplacements.map { it.name }.toSet())
        assertEquals("e1", abi.getEffect?.name)
        assertEquals("s2", abi.setScrollSpan?.name)
        assertEquals("src9", abi.imageSource?.name)
        assertEquals("m1", abi.shaderInstanceMethod?.name)

        // Ambiguous members without DEX safely degrade to null instead of guessing wrong methods.
        assertNull(abi.scrollSetting)
        assertNull(abi.suppressOffsets)
        assertNull(abi.panCheck)
        assertNull(abi.cropStepCalc)
        assertNull(abi.pages)
        assertNull(abi.cropStep)
        assertNull(abi.drawFrameMethod)
        assertNull(abi.setKeyguardLocked)
        assertNull(abi.shaderIdMethod)
        assertNull(abi.shaderLookup)
    }

    @Test fun gracefullyDegradesWhenOptionalClassesAndPanLockSymbolsAreAbsent() {
        val loader = compileMockWallpaperClasses("degraded", includeOptionalClasses = false)
        val abi = WallpaperAbi(
            loader = loader,
            symbols = WallpaperSymbolMap(engineInstallMethod = "x1", desktopFactoryMethod = "k1"),
            resolutionSource = "dex",
            scanMs = 4L,
            allowLegacyFallback = false,
        )

        assertEquals(listOf("x1"), abi.engineInstallMethods.map { it.name })
        assertEquals("k1", abi.desktopFactoryMethod.name)
        assertNull(abi.system)
        assertNull(abi.getEffect)
        assertNull(abi.scrollSetting)
        assertNull(abi.setScrollSpan)
        assertNull(abi.suppressOffsets)
        assertNull(abi.imageUpdateJob)
        assertNull(abi.imageUpdateJobRun)
        assertNull(abi.panCheck)
        assertNull(abi.cropStepCalc)
        assertNull(abi.pages)
        assertNull(abi.cropStep)
        assertNull(abi.drawFrameMethod)
        assertNull(abi.idleTeardownField)
        assertNull(abi.cacheReleaseField)
        assertNull(abi.setKeyguardLocked)
        assertNull(abi.shaderLookup)

        // Safe defaults when degraded.
        assertTrue("nativeSuppressesOffsets must default to true", abi.nativeSuppressesOffsets())
        assertTrue("rendererPanCandidate without effect must default to true", abi.rendererPanCandidate())
        assertTrue(abi.rendererPanCandidate(0))
        assertTrue(abi.rendererPanCandidate(3))
        assertFalse(abi.rendererPanCandidate(2))
        assertEquals(-1, abi.shaderIdOf(1))

        // Degraded list accurately reports every missing optional symbol (imageSource is unique so resolved).
        assertTrue("panCheck" in abi.degradedSymbols)
        assertTrue("scrollSetting" in abi.degradedSymbols)
        assertTrue("cropStepCalc" in abi.degradedSymbols)
        assertTrue("cropStep" in abi.degradedSymbols)
        assertTrue("pages" in abi.degradedSymbols)
        assertTrue("getEffect" in abi.degradedSymbols)
        assertTrue("suppressOffsets" in abi.degradedSymbols)
        assertFalse("desktopFactory" in abi.degradedSymbols)
        assertFalse("engineInstall" in abi.degradedSymbols)
        assertTrue(abi.summary().contains("degraded=["))
    }

    @Test fun staleCacheFailsValidationTriggersSingleDexRescanAndRewritesCache() {
        val loader = compileMockWallpaperClasses("cacherescan", includeOptionalClasses = true)
        val apkFile = temp.newFile("MiWallpaper.apk").apply { writeText("synthetic-apk") }
        val cacheFile = File(temp.root, "de/no_backup/maga_wallpaper_abi_cache.properties")
        val fp = WallpaperAbiCache.fingerprintFor(apkFile)!!

        val staleSymbols = WallpaperSymbolMap(
            engineInstallMethod = "x1",
            desktopFactoryMethod = "k1",
            panCheckMethod = "stale_nonexistent",
        )
        assertTrue(WallpaperAbiCache.write(cacheFile, fp, staleSymbols))

        val freshSymbols = WallpaperSymbolMap(
            engineInstallMethod = "x1",
            desktopFactoryMethod = "k1",
            panCheckMethod = "p1",
            cropStepCalcMethod = "c1",
            cropStepField = "step9",
            pagesField = "pg9",
        )
        val scanCalls = AtomicInteger(0)
        val scanner: (File, List<File>) -> WallpaperSymbolMap? = { _, _ ->
            scanCalls.incrementAndGet()
            freshSymbols
        }

        // First resolve: cached panCheckMethod fails validation -> invalidates cache -> rescans DEX once.
        val first = WallpaperAbi.resolve(loader, apkFile, cacheFile = cacheFile, scanner = scanner)
        assertEquals("dex", first.resolutionSource)
        assertEquals(1, scanCalls.get())
        assertEquals("p1", first.panCheck?.name)
        assertEquals(freshSymbols, WallpaperAbiCache.read(cacheFile, fp))

        // Second resolve: hits validated cache without invoking DEX scanner again.
        val second = WallpaperAbi.resolve(loader, apkFile, cacheFile = cacheFile, scanner = scanner)
        assertEquals("cache", second.resolutionSource)
        assertEquals(1, scanCalls.get())
        assertEquals("p1", second.panCheck?.name)
        assertEquals("step9", second.cropStep?.name)
    }

    @Test fun missingCoreSymbolsThrowsDescriptiveAbiMismatchException() {
        val loader = compileMockWallpaperClasses("missingcore", includeOptionalClasses = false, omitDesktopFactory = true)
        val err = assertThrows(WallpaperAbiMismatchException::class.java) {
            WallpaperAbi(loader, WallpaperSymbolMap(), resolutionSource = "dex", allowLegacyFallback = false)
        }
        assertTrue(err.missingSymbols.any { it.contains("DesktopEngine.<factory>") })
        assertTrue(err.message!!.contains("DesktopEngine.<factory>"))
    }

    @Test fun ambiguousImageSourceFieldDegradesCleanlyWithoutThrowing() {
        val loader = compileMockWallpaperClasses(
            "ambiguous_src",
            includeOptionalClasses = false,
            extraDesktopStringField = true,
        )
        val abi = WallpaperAbi(
            loader = loader,
            symbols = WallpaperSymbolMap(engineInstallMethod = "x1", desktopFactoryMethod = "k1"),
            resolutionSource = "dex",
            allowLegacyFallback = false,
        )
        assertNull(abi.imageSource)
        assertTrue("imageSource" in abi.degradedSymbols)
    }

    @Test fun legacyFallbackUsedOnlyInReflectionModeAndOverriddenByDexSymbols() {
        val loader = compileMockWallpaperClasses("legacy", includeOptionalClasses = true, includeLegacyNames = true)

        // Reflection mode (DEX unavailable): legacy names resolve after unique-signature reflection.
        val reflAbi = WallpaperAbi(
            loader = loader,
            symbols = WallpaperSymbolMap(),
            resolutionSource = "reflection",
            allowLegacyFallback = true,
        )
        assertEquals("p", reflAbi.scrollSetting?.name)
        assertEquals("e", reflAbi.suppressOffsets?.name)
        assertEquals("c0", reflAbi.panCheck?.name)
        assertEquals("e0", reflAbi.cropStepCalc?.name)
        assertEquals("A", reflAbi.pages?.name)
        assertEquals("z", reflAbi.cropStep?.name)
        assertEquals("M", reflAbi.drawFrameMethod?.name)
        assertEquals("M", reflAbi.setKeyguardLocked?.name)
        assertEquals("y", reflAbi.shaderIdMethod?.name)

        // DEX mode: explicit DEX symbol wins over legacy name, and null DEX symbol does NOT blindly guess legacy name.
        val dexAbi = WallpaperAbi(
            loader = loader,
            symbols = WallpaperSymbolMap(
                engineInstallMethod = "x1",
                desktopFactoryMethod = "k1",
                panCheckMethod = "p1",
                setKeyguardLockedMethod = null,
            ),
            resolutionSource = "dex",
            allowLegacyFallback = false,
        )
        assertEquals("p1", dexAbi.panCheck?.name)
        assertNull("DEX mode must not blindly guess legacy M when DEX returned null", dexAbi.setKeyguardLocked)
    }

    private fun allocateStubHandler(): Handler {
        val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = unsafeField.get(null)
        val alloc = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
        return alloc.invoke(unsafe, Handler::class.java) as Handler
    }

    private fun compileMockWallpaperClasses(
        scenario: String,
        includeOptionalClasses: Boolean,
        omitDesktopFactory: Boolean = false,
        extraDesktopStringField: Boolean = false,
        includeLegacyNames: Boolean = false,
    ): ClassLoader {
        val srcDir = temp.newFolder("src_$scenario")
        val outDir = temp.newFolder("out_$scenario")

        fun writeJava(relPath: String, content: String): File {
            val file = File(srcDir, relPath)
            file.parentFile?.mkdirs()
            file.writeText(content)
            return file
        }

        val files = mutableListOf<File>()
        files += writeJava(
            "com/miui/miwallpaper/MiWallpaperApplication.java",
            """
            package com.miui.miwallpaper;
            public class MiWallpaperApplication {
                public void onCreate() {}
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/wallpaperservice/service/EngineService.java",
            """
            package com.miui.miwallpaper.wallpaperservice.service;
            public class EngineService {}
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/wallpaperservice/UniversalWallpaper.java",
            """
            package com.miui.miwallpaper.wallpaperservice;
            import android.view.SurfaceHolder;
            import com.miui.miwallpaper.wallpaperservice.service.EngineService;
            public class UniversalWallpaper {
                public static class UniversalEngine {
                    public EngineService srv;
                    public void x1(String s, int i, EngineService svc) { srv = svc; }
                    public void q2(String s, int i, EngineService svc) {}
                    public void onCreate(SurfaceHolder h) {}
                    public void onSurfaceCreated(SurfaceHolder h) {}
                    public void onSurfaceDestroyed(SurfaceHolder h) {}
                    public void onDestroy() {}
                    public void onVisibilityChanged(boolean v) {}
                    public void onOffsetsChanged(float a, float b, float c, float d, int e, int f) {}
                }
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/wallpaperservice/ImageWallpaper.java",
            """
            package com.miui.miwallpaper.wallpaperservice;
            import com.miui.miwallpaper.wallpaperservice.service.EngineService;
            public class ImageWallpaper {
                public static class DesktopEngine extends UniversalWallpaper.UniversalEngine {
                    ${if (omitDesktopFactory) "" else "public EngineService k1() { return srv; }"}
                    public void r1(int w, String t) {}
                    public void r2(int w, String t) {}
                    public void r3(int w, String t) {}
                }
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/opengl/ordinary/AnimatorProgram.java",
            """
            package com.miui.miwallpaper.opengl.ordinary;
            public class AnimatorProgram {
                public void refresh() {}
                public int getEffectType() { return 3; }
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/opengl/guass/UpSamplingAnimGLProgram.java",
            """
            package com.miui.miwallpaper.opengl.guass;
            public class UpSamplingAnimGLProgram {
                private float mShadowRatio = 0.5f;
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/opengl/guass/BlurGlassAnimGLProgram.java",
            """
            package com.miui.miwallpaper.opengl.guass;
            public class BlurGlassAnimGLProgram {
                private UpSamplingAnimGLProgram mUpSamplingAnimGLProgram;
                public void commonDraw(boolean a, int b, boolean c) {}
                public void setRadius(float r) {}
                public void setShadowRatio(float s) {}
                public float getBlurRadius() { return 76f; }
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/opengl/guass/BlurGlassAnimatorProgram.java",
            """
            package com.miui.miwallpaper.opengl.guass;
            import com.miui.miwallpaper.opengl.ordinary.AnimatorProgram;
            public class BlurGlassAnimatorProgram extends AnimatorProgram {
                private BlurGlassAnimGLProgram mBlurGlassAnimGLProgram;
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/opengl/ImageWallpaperRenderer.java",
            """
            package com.miui.miwallpaper.opengl;
            import com.miui.miwallpaper.opengl.ordinary.AnimatorProgram;
            public class ImageWallpaperRenderer {
                public AnimatorProgram mAnimator;
                public void onDrawFrame() {}
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/container/openGL/DesktopAnimImageWallpaperRenderer.java",
            """
            package com.miui.miwallpaper.container.openGL;
            import android.content.Context;
            import com.miui.miwallpaper.opengl.ImageWallpaperRenderer;
            import com.miui.miwallpaper.opengl.ordinary.AnimatorProgram;
            public class DesktopAnimImageWallpaperRenderer extends ImageWallpaperRenderer {
                public AnimatorProgram getAnimatorProgram(Context ctx) { return mAnimator; }
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/wallpaperservice/impl/ImageEngineImpl.java",
            """
            package com.miui.miwallpaper.wallpaperservice.impl;
            import android.os.Handler;
            import com.miui.miwallpaper.wallpaperservice.UniversalWallpaper;
            import com.miui.miwallpaper.wallpaperservice.service.EngineService;
            public class ImageEngineImpl extends EngineService {
                public Handler wH;
                public final IdleA t1;
                public final IdleB t2;
                public ImageEngineImpl(UniversalWallpaper outer) {
                    this.t1 = new IdleA(this);
                    this.t2 = new IdleB(this);
                }
                public void d1(boolean keep) {}
                public void d2(boolean keep) {}
                ${if (includeLegacyNames) "public void M(boolean keep) {}" else ""}
                public static final class IdleA implements Runnable {
                    public final Object ownerObj;
                    public IdleA(Object o) { this.ownerObj = o; }
                    public void run() {}
                }
                public static final class IdleB implements Runnable {
                    public final ImageEngineImpl ownerImpl;
                    public IdleB(ImageEngineImpl o) { this.ownerImpl = o; }
                    public void run() {}
                }
            }
            """.trimIndent(),
        )
        files += writeJava(
            "com/miui/miwallpaper/wallpaperservice/impl/desktop/DesktopImageEngineImpl.java",
            """
            package com.miui.miwallpaper.wallpaperservice.impl.desktop;
            import android.os.Handler;
            import com.miui.miwallpaper.container.openGL.DesktopAnimImageWallpaperRenderer;
            import com.miui.miwallpaper.wallpaperservice.UniversalWallpaper;
            import com.miui.miwallpaper.wallpaperservice.impl.ImageEngineImpl;
            public class DesktopImageEngineImpl extends ImageEngineImpl {
                public Handler mH;
                public DesktopAnimImageWallpaperRenderer ren;
                public String src9;
                ${if (extraDesktopStringField) "public String srcExtra;" else ""}
                public int pg9 = 3;
                public int otherInt = 1;
                ${if (includeLegacyNames) "public int A = 3;" else ""}
                public float step9 = 0.25f;
                public float otherFloat = 1.0f;
                ${if (includeLegacyNames) "public float z = 0.25f;" else ""}
                public DesktopImageEngineImpl(UniversalWallpaper outer) { super(outer); }
                public void onWallpaperUpdate(String s, int which) {}
                public boolean p1() { return true; }
                public boolean p2() { return false; }
                ${if (includeLegacyNames) "public boolean c0() { return true; }" else ""}
                public void c1() {}
                public void c2() {}
                ${if (includeLegacyNames) "public void e0() {}" else ""}
            }
            """.trimIndent(),
        )

        if (includeOptionalClasses) {
            files += writeJava(
                "com/miui/miwallpaper/utils/SystemSettingUtils.java",
                """
                package com.miui.miwallpaper.utils;
                public class SystemSettingUtils {
                    public static int e1(int which) { return 3; }
                    public static boolean s1() { return true; }
                    public static boolean sOther() { return false; }
                    ${if (includeLegacyNames) "public static boolean p() { return true; }" else ""}
                    public static void s2(int span) {}
                }
                """.trimIndent(),
            )
            files += writeJava(
                "com/miui/miwallpaper/utils/SystemBuildUtil.java",
                """
                package com.miui.miwallpaper.utils;
                public class SystemBuildUtil {
                    public static boolean b1() { return false; }
                    public static boolean b2() { return true; }
                    ${if (includeLegacyNames) "public static boolean e() { return false; }" else ""}
                }
                """.trimIndent(),
            )
            files += writeJava(
                "com/miui/miwallpaper/zz/Job99.java",
                """
                package com.miui.miwallpaper.zz;
                public final class Job99 implements Runnable {
                    public final Object unrelated;
                    public final Object q9;
                    public Job99(Object unrelated, Object owner) {
                        this.unrelated = unrelated;
                        this.q9 = owner;
                    }
                    public void run() {}
                }
                """.trimIndent(),
            )
            files += writeJava(
                "com/miui/miwallpaper/manager/WallpaperServiceController.java",
                """
                package com.miui.miwallpaper.manager;
                public class WallpaperServiceController {
                    public void k9(boolean locked) {}
                    public void k8(boolean other) {}
                    ${if (includeLegacyNames) "public void M(boolean locked) {}" else ""}
                }
                """.trimIndent(),
            )
            files += writeJava(
                "com/miui/miwallpaper/server/MiuiWallpaperManagerService.java",
                """
                package com.miui.miwallpaper.server;
                public class MiuiWallpaperManagerService {
                    private static final MiuiWallpaperManagerService INSTANCE = new MiuiWallpaperManagerService();
                    public static MiuiWallpaperManagerService m1() { return INSTANCE; }
                    public int m2(int which) { return 42; }
                    public int m3(int which) { return 99; }
                    ${if (includeLegacyNames) "public int y(int which) { return 7; }" else ""}
                }
                """.trimIndent(),
            )
        }

        val toolProvider = Class.forName("javax.tools.ToolProvider")
        val compiler = toolProvider.getMethod("getSystemJavaCompiler").invoke(null)
        assertNotNull("JDK compiler required for synthetic ABI unit tests", compiler)
        val toolInterface = Class.forName("javax.tools.Tool")
        val runMethod = toolInterface.getMethod(
            "run",
            InputStream::class.java,
            OutputStream::class.java,
            OutputStream::class.java,
            Array<String>::class.java,
        )
        val cp = System.getProperty("java.class.path")
        val args = listOf("-classpath", cp, "-d", outDir.absolutePath) + files.map { it.absolutePath }
        val errOut = ByteArrayOutputStream()
        val result = runMethod.invoke(compiler, null, null, errOut, args.toTypedArray()) as Int
        assertEquals("Failed to compile synthetic mock wallpaper classes:\n$errOut", 0, result)
        return URLClassLoader(arrayOf(outDir.toURI().toURL()), this::class.java.classLoader)
    }
}
