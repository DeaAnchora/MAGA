package io.maga.hyperos.dualwallpaper

import android.opengl.EGL14
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.util.Log

internal data class WallpaperTexture(val id: Int, val width: Int, val height: Int)

/** One per surface. Only called by its current GL worker. */
internal class DualWallpaperGlRenderer {
    private var context = EGL14.EGL_NO_CONTEXT
    private var composite: Program? = null
    private var kawase: Program? = null
    private data class Upload(val token: String, val texture: WallpaperTexture)
    private val uploads = mutableMapOf<WallpaperOrientation,Upload>()
    private data class Layer(val fbo: Int, val tex: Int, val w: Int, val h: Int)
    private val pyramid = mutableListOf<Layer>()
    private var failedSize: Pair<Int,Int>? = null
    private val ids = IntArray(1)
    var lastError: String? = null
        private set

    private class Program(fragment: String) {
        val id = glCreateProgram()
        private val uniforms = HashMap<String,Int>()
        private fun loc(name: String) = uniforms.getOrPut(name) { glGetUniformLocation(id,name) }
        fun i(name: String, value: Int) = glUniform1i(loc(name),value)
        fun f(name: String, value: Float) = glUniform1f(loc(name),value)
        fun step(x: Float,y: Float) = glUniform2f(loc("uStep"),x,y)
        fun visibleRect(vis: VisibleSurfaceRect?) {
            val location = loc("uVisibleRect")
            if (vis == null) glUniform4f(location,0f,0f,1f,1f)
            else glUniform4f(location,vis.offsetX,vis.offsetY,vis.scaleX,vis.scaleY)
        }
        fun crop(name: String, uv: UvCrop) = glUniform4f(loc(name),uv.scaleX,uv.scaleY,uv.offsetX,uv.offsetY)
        private fun attach(type: Int, src: String) {
            val shader = glCreateShader(type)
            try {
                glShaderSource(shader,src)
                glCompileShader(shader)
                val result = IntArray(1)
                glGetShaderiv(shader,GL_COMPILE_STATUS,result,0)
                check(result[0] != 0) { glGetShaderInfoLog(shader) }
                glAttachShader(id,shader)
            } finally { glDeleteShader(shader) }
        }
        init {
            try {
                attach(GL_VERTEX_SHADER,DualWallpaperShaders.vertex)
                attach(GL_FRAGMENT_SHADER,fragment)
                glLinkProgram(id)
                val result = IntArray(1)
                glGetProgramiv(id,GL_LINK_STATUS,result,0)
                check(result[0] != 0) { glGetProgramInfoLog(id) }
            } catch (e: Throwable) { glDeleteProgram(id); throw e }
        }
    }

    private fun texture(): Int {
        glGenTextures(1,ids,0)
        check(ids[0] != 0)
        glBindTexture(GL_TEXTURE_2D,ids[0])
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        return ids[0]
    }

    private fun resolve(o: WallpaperOrientation, slot: WallpaperSlot?, system: WallpaperTexture?): WallpaperTexture? {
        if (slot == null) return system?.takeIf { it.id > 0 && glIsTexture(it.id) }
        val old = uploads[o]
        if (old?.token == slot.version) return old.texture
        val id = texture()
        try {
            GLUtils.texImage2D(GL_TEXTURE_2D,0,slot.bitmap,0)
            check(glGetError() == GL_NO_ERROR) { "Texture upload failed" }
        } catch (e: Throwable) { glDeleteTextures(1,intArrayOf(id),0); throw e }
        if (old != null) glDeleteTextures(1,intArrayOf(old.texture.id),0)
        val result = WallpaperTexture(id,slot.width,slot.height)
        uploads[o] = Upload(slot.version,result)
        return result
    }

    private fun releaseLayers() {
        pyramid.forEach {
            glDeleteFramebuffers(1,intArrayOf(it.fbo),0)
            glDeleteTextures(1,intArrayOf(it.tex),0)
        }
        pyramid.clear()
    }

    private fun prepare(w: Int,h: Int): Boolean {
        if (failedSize == w to h) return false
        if (pyramid.firstOrNull()?.let { it.w == w && it.h == h } == true) return true
        releaseLayers()
        return try {
            if (kawase == null) kawase = Program(DualWallpaperShaders.kawase)
            for (level in 0..3) {
                val x = if (level == 0) w else maxOf(16,w shr level)
                val y = if (level == 0) h else maxOf(16,h shr level)
                val tex = texture()
                glGenFramebuffers(1,ids,0)
                pyramid.add(Layer(ids[0],tex,x,y))
                check(ids[0] != 0)
                glTexStorage2D(GL_TEXTURE_2D,1,GL_RGBA8,x,y)
                glBindFramebuffer(GL_FRAMEBUFFER,ids[0])
                glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,tex,0)
                check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE && glGetError() == GL_NO_ERROR)
            }
            true
        } catch (e: Throwable) {
            failedSize = w to h
            releaseLayers()
            drainErrors()
            lastError = "Blur unavailable: $e"
            Log.w(DUAL_TAG,lastError.orEmpty())
            false
        }
    }

    private fun drainErrors() { repeat(8) { if (glGetError() == GL_NO_ERROR) return } }
    private fun bind(unit: Int, id: Int) {
        glActiveTexture(GL_TEXTURE0+unit)
        glBindTexture(GL_TEXTURE_2D,id)
    }
    private fun target(fbo: Int, w: Int, h: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER,fbo)
        glViewport(0,0,w,h)
    }
    private fun blur(radius: Float, shadow: Float, w: Int, h: Int, vis: VisibleSurfaceRect) = requireNotNull(kawase).run {
        glUseProgram(id)
        i("uSource",0); i("uOriginal",1)
        val shadowGain = shadowBrightnessGain(shadow)
        val satGain = shadowSaturationGain(shadow)
        f("uShadow", shadowGain); f("uSaturation", satGain)
        f("uSoft",((radius-.8f)/8).coerceIn(0f,1f))
        val offset = .38f + radius.coerceIn(0f,100f)*.027f
        bind(1,pyramid[0].tex)
        for (pass in 1..6) {
            val up = pass > 3
            val level = if (up) 6-pass else pass
            val src = pyramid[if (up) level+1 else level-1]
            val dst = pyramid[level]
            if (level == 0) target(0,w,h) else target(dst.fbo,dst.w,dst.h)
            visibleRect(if (level == 0) vis else null)
            bind(0,src.tex)
            i("uUp",if (up) 1 else 0); i("uApplyPost",if (level == 0) 1 else 0)
            step(offset/src.w,offset/src.h)
            glDrawArrays(GL_TRIANGLES,0,3)
        }
    }

    fun render(w: Int, h: Int, orientation: WallpaperOrientation, frame: TransitionFrame,
        style: TransitionStyle, shadow: Float, portrait: WallpaperSlot?, landscape: WallpaperSlot?,
        system: WallpaperTexture? = null, displayWidth: Int = w, displayHeight: Int = h): Boolean {
        val current = EGL14.eglGetCurrentContext()
        if (current == EGL14.EGL_NO_CONTEXT || minOf(w,h,displayWidth,displayHeight) <= 0) return false
        val vis = computeVisibleSurfaceRect(w,h,displayWidth,displayHeight)
        if (current != context || composite?.let { !glIsProgram(it.id) } == true) {
            // A recycled numeric name may already belong to the OEM in the new context.
            context = current
            composite = null; kawase = null; uploads.clear(); pyramid.clear(); failedSize = null
        }
        return try {
            drainErrors()
            glBindVertexArray(0)
            glDisable(GL_BLEND); glDisable(GL_DEPTH_TEST); glDisable(GL_SCISSOR_TEST)
            glDisable(GL_CULL_FACE); glDisable(GL_STENCIL_TEST)
            glColorMask(true,true,true,true)
            glActiveTexture(GL_TEXTURE0)
            fun slot(o: WallpaperOrientation) = if (o == WallpaperOrientation.PORTRAIT) portrait else landscape
            val to = resolve(orientation,slot(orientation),system) ?: return false
            val from = if (!frame.active) to else resolve(orientation.opposite(),slot(orientation.opposite()),system) ?: return false
            val program = composite ?: Program(DualWallpaperShaders.composite).also { composite = it }
            val soft = frame.blurRadius >= .8f && prepare(vis.width,vis.height)
            if (soft) target(pyramid.first().fbo,vis.width,vis.height) else target(0,w,h)
            program.run {
                glUseProgram(id)
                visibleRect(if (soft) null else vis)
                bind(0,from.id); bind(1,to.id)
                i("uTexFrom",0); i("uTexTo",1)
                crop("uCropFrom",computeCenterCropUv(from.width,from.height,displayWidth,displayHeight))
                crop("uCropTo",computeCenterCropUv(to.width,to.height,displayWidth,displayHeight))
                f("uMix",frame.mixFactor); f("uFlow",frame.flowStrength)
                f("uChromatic",frame.chromaticStrength); f("uGlow",frame.colorGlow)
                f("uSwirl",frame.swirlAngle); f("uAspect",displayWidth.toFloat()/displayHeight)
                val forward = orientation == WallpaperOrientation.LANDSCAPE
                f("uDirection",if (forward) 1f else -1f)
                f("uTime",if (forward) frame.progress else 1f-frame.progress)
                val shadowGain = shadowBrightnessGain(shadow)
                val satGain = shadowSaturationGain(shadow)
                f("uShadow", shadowGain); f("uSaturation", satGain)
                i("uApplyPost",if (soft) 0 else 1); i("uStyle",style.shaderId)
                glDrawArrays(GL_TRIANGLES,0,3)
            }
            if (soft) blur(frame.blurRadius,shadow,w,h,vis)
            check(glGetError() == GL_NO_ERROR) { "GL draw failed" }
            if (failedSize == null) lastError = null
            true
        } catch (e: Throwable) {
            if (lastError != e.toString()) Log.w(DUAL_TAG,"Draw declined",e)
            lastError = e.toString()
            false
        } finally {
            glBindVertexArray(0)
            target(0,w,h)
            bind(1,0); bind(0,0); glUseProgram(0)
            glDisable(GL_BLEND); glDisable(GL_DEPTH_TEST); glDisable(GL_SCISSOR_TEST)
        }
    }
}
