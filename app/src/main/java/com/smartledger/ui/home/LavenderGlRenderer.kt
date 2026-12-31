package com.smartledger.ui.home

import android.content.res.Resources
import android.graphics.BitmapFactory
import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES30.*
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.TextureView
import com.smartledger.R
import com.smartledger.ui.home.LavenderGlShaders as Shaders

private const val TAG = "LavenderGL"
private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040

/** Only this skin owns these textures. Pausing removes vsync without destroying EGL. */
internal class LavenderGlRenderer(
    private val resources: Resources, private val onFailure: () -> Unit
) : TextureView.SurfaceTextureListener {
    private val pending = LavenderWindFrame()

    // Only hold the lock for the small fixed-size copies. No GL calls under the lock.
    fun publishWind(frame: LavenderWindFrame) = synchronized(pending) { pending.copyFrom(frame) }

    fun readWind(frame: LavenderWindFrame) = synchronized(pending) { frame.copyFrom(pending) }

    @Volatile var hudReveal = 0f
    @Volatile var gyroYawRad = 0f
    @Volatile var gyroPitchRad = 0f
    @Volatile private var isResumed = false
    private val main = Handler(Looper.getMainLooper())
    private var worker: RenderThread? = null
    private var disposed = false
    var onFrameReady: ((Boolean) -> Unit)? = null
    private var ready = false

    fun setResumed(active: Boolean) {
        if (disposed || isResumed == active) return
        isResumed = active
        worker?.syncPlayback()
    }

    fun release() {
        disposed = true
        isResumed = false
        onFrameReady = null
        worker?.shutdown()
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (disposed) return
        if (worker?.texture === surface) {
            worker?.resize(width, height)
            return
        }
        worker = RenderThread(surface, width, height).also { it.launch() }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
        worker?.takeIf { it.texture === surface }?.resize(width, height)
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        if (!disposed && !ready && worker?.texture === surface) {
            ready = true
            onFrameReady?.invoke(true)
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val thread = worker?.takeIf { it.texture === surface } ?: return true
        ready = false
        onFrameReady?.invoke(false)
        worker = null
        thread.shutdown()
        thread.handoff.viewDetached()
        return false
    }

    private inner class RenderThread(
        val texture: SurfaceTexture, private var width: Int, private var height: Int
    ) : HandlerThread("SmartLedger Lavender"), Choreographer.FrameCallback {
        private lateinit var handler: Handler
        private lateinit var vsync: Choreographer
        private var display = EGL_NO_DISPLAY
        private var context = EGL_NO_CONTEXT
        private var surface = EGL_NO_SURFACE
        private var pipeline: LavenderPipeline? = null
        val handoff = TextureHandoff(texture::release)
        @Volatile private var stopping = false

        fun launch() {
            start()
            handler = Handler(looper)
            handler.post {
                vsync = Choreographer.getInstance()
                schedule()
            }
        }

        fun shutdown() {
            if (stopping) return
            stopping = true
            quitSafely()
        }

        fun resize(w: Int, h: Int) {
            if (!stopping) handler.post {
                if (w == width && h == height) return@post
                width = w
                height = h
                schedule()
            }
        }

        fun syncPlayback() {
            if (!stopping) handler.post { schedule() }
        }

        private fun schedule() {
            vsync.removeFrameCallback(this)
            if (isResumed && !stopping && width > 0 && height > 0) vsync.postFrameCallback(this)
        }

        override fun run() {
            try {
                super.run()
            } catch (failure: RuntimeException) {
                if (!stopping) {
                    Log.e(TAG, "Lavender rendering failed, using Canvas", failure)
                    main.post { if (worker === this && !disposed) onFailure() }
                }
            } finally {
                try {
                    if (::vsync.isInitialized) vsync.removeFrameCallback(this)
                    pipeline?.release()
                } catch (failure: RuntimeException) {
                    Log.w(TAG, "GL resource cleanup failed", failure)
                }
                try {
                    if (display != EGL_NO_DISPLAY) {
                        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
                        if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface)
                        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context)
                        eglTerminate(display)
                    }
                    eglReleaseThread()
                } catch (failure: RuntimeException) {
                    Log.w(TAG, "EGL cleanup failed", failure)
                } finally {
                    handoff.eglDetached()
                }
            }
        }

        private fun eglCheck(ok: Boolean, step: String) {
            check(ok) { "$step failed (EGL 0x${eglGetError().toString(16)})" }
        }

        private fun initialize() {
            display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
            eglCheck(display != EGL_NO_DISPLAY, "eglGetDisplay")
            val version = IntArray(2)
            eglCheck(eglInitialize(display, version, 0, version, 1), "eglInitialize")
            eglCheck(eglBindAPI(EGL_OPENGL_ES_API), "eglBindAPI")
            val attrs = intArrayOf(
                EGL_SURFACE_TYPE, EGL_WINDOW_BIT, EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT_KHR,
                EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            eglCheck(eglChooseConfig(display, attrs, 0, configs, 0, 1, count, 0) && count[0] > 0,
                "ES 3 window config")
            context = eglCreateContext(display, configs[0], EGL_NO_CONTEXT,
                intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
            eglCheck(context != EGL_NO_CONTEXT, "ES 3 context")
            surface = eglCreateWindowSurface(display, configs[0], texture, intArrayOf(EGL_NONE), 0)
            eglCheck(surface != EGL_NO_SURFACE, "TextureView window")
            eglCheck(eglMakeCurrent(display, surface, surface, context), "eglMakeCurrent")
            pipeline = LavenderPipeline(resources)
            pipeline!!.initialize()
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (stopping || !isResumed || width <= 0 || height <= 0) return
            if (pipeline == null) initialize()
            if (stopping || !isResumed) return
            pipeline!!.draw(width, height, this@LavenderGlRenderer)
            if (!stopping && isResumed) {
                eglCheck(eglSwapBuffers(display, surface), "eglSwapBuffers")
                if (!stopping && isResumed) vsync.postFrameCallback(this)
            }
        }
    }
}

private class LavenderProgram(label: String, vertex: String, fragment: String) {
    val id = glCreateProgram()
    private val locations = HashMap<String, Int>()
    operator fun get(name: String): Int = locations.getOrPut(name) { glGetUniformLocation(id, name) }

    init {
        val status = IntArray(1)
        fun attach(type: Int, source: String) {
            val shader = glCreateShader(type)
            try {
                glShaderSource(shader, source)
                glCompileShader(shader)
                glGetShaderiv(shader, GL_COMPILE_STATUS, status, 0)
                check(status[0] != 0) {
                    "$label ${if (type == GL_VERTEX_SHADER) "vertex" else "fragment"}: ${glGetShaderInfoLog(shader)}"
                }
                glAttachShader(id, shader)
            } finally {
                glDeleteShader(shader)
            }
        }
        try {
            attach(GL_VERTEX_SHADER, vertex)
            attach(GL_FRAGMENT_SHADER, fragment)
            glLinkProgram(id)
            glGetProgramiv(id, GL_LINK_STATUS, status, 0)
            check(status[0] != 0) { "$label link: ${glGetProgramInfoLog(id)}" }
        } catch (failure: RuntimeException) {
            glDeleteProgram(id)
            throw failure
        }
    }
}

/** Procedural instancing needs only the default framebuffer and gl_VertexID, with no VBOs. */
private class LavenderPipeline(private val resources: Resources) {
    private val wind = LavenderWindFrame()
    private val textures = IntArray(2)
    private val programs = mutableListOf<LavenderProgram>()
    private lateinit var sky: LavenderProgram
    private lateinit var stalks: LavenderProgram
    private lateinit var drift: LavenderProgram

    private fun link(label: String, vertex: String, fragment: String) =
        LavenderProgram(label, vertex, fragment).also { programs.add(it) }

    fun initialize() {
        sky = link("Castle", Shaders.QUAD, Shaders.SKY)
        stalks = link("Lavender", Shaders.QUAD, Shaders.STALKS)
        drift = link("Breeze", Shaders.DRIFT, Shaders.PETAL)
        glGenTextures(textures.size, textures, 0)
        upload(textures[0], R.drawable.lavender_sky_castle)
        upload(textures[1], R.drawable.lavender_fg_stalks)
        glDisable(GL_DEPTH_TEST)
        glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
        check(glGetError() == GL_NO_ERROR) { "Lavender GL initialization failed" }
    }

    private fun upload(texture: Int, resource: Int) {
        val bitmap = checkNotNull(BitmapFactory.decodeResource(resources, resource,
            BitmapFactory.Options().apply { inScaled = false }))
        try {
            glBindTexture(GL_TEXTURE_2D, texture)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, bitmap, 0)
            glGenerateMipmap(GL_TEXTURE_2D)
        } finally {
            bitmap.recycle()
        }
    }

    fun draw(width: Int, height: Int, state: LavenderGlRenderer) {
        state.readWind(wind)
        val wake = state.hudReveal.coerceIn(0f, 1f)
        val x = (state.gyroYawRad / GyroTiltFilter.MAX_YAW).coerceIn(-1f, 1f) * 0.018f
        val y = (state.gyroPitchRad / GyroTiltFilter.MAX_PITCH).coerceIn(-1f, 1f) * 0.014f
        fun use(program: LavenderProgram) {
            glUseProgram(program.id)
            glUniform2f(program["uTilt"], x, y)
            glUniform1f(program["uPhase"], wind.phase)
            glUniform1f(program["uGust"], wind.bend)
            glUniform4f(program["uWindLR"], wind.rightStrength, wind.rightPhase, wind.leftStrength, wind.leftPhase)
            glUniform1f(program["uWake"], wake)
        }

        glViewport(0, 0, width, height)
        glDisable(GL_BLEND)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D, textures[0])
        use(sky)
        val scale = lavenderCoverScale(width.toFloat(), height.toFloat())
        val coverY = height / (1536f * scale)
        glUniform2f(sky["uCover"], width / (1024f * scale), coverY)
        glUniform1f(sky["uHeight"], 1f)
        glUniform1f(sky["uTime"], wind.seconds)
        val sweeps = wind.sweeps
        glUniform1i(sky["uSweeping"], if (sweeps.active) 1 else 0)
        if (sweeps.active) {
            glUniform4fv(sky["uSweepPos[0]"], sweeps.slots, sweeps.pos, 0)
            glUniform2fv(sky["uSweepDir[0]"], sweeps.slots, sweeps.dir, 0)
        }
        glUniform1f(sky["uWide"], if (width > height) 1f else 0f)
        glUniform1i(sky["uPlate"], 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

        glEnable(GL_BLEND)
        glBindTexture(GL_TEXTURE_2D, textures[1])
        use(stalks)
        val fraction = lavenderStalkHeight(coverY)
        glUniform1f(stalks["uHeight"], fraction)
        glUniform1f(stalks["uSpan"], lavenderStalkSpan(width.toFloat(), height.toFloat(), fraction))
        glUniform1i(stalks["uPlate"], 0)
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)

        use(drift)
        glUniform2f(drift["uSize"], width.toFloat(), height.toFloat())
        glUniform1f(drift["uTime"], wind.seconds)
        glUniform1f(drift["uFieldTop"], lavenderFieldTop(coverY, y, wind.seconds))
        glUniform2f(drift["uAdvection"], wind.driftX, wind.driftY)
        glUniform3f(drift["uBurst"], wind.originX, wind.originY, wind.burst)
        val emitters = wind.emitters
        if (emitters.active) {
            glUniform4fv(drift["uEmitPos[0]"], emitters.slots, emitters.pos, 0)
            glUniform2fv(drift["uEmitDir[0]"], emitters.slots, emitters.dir, 0)
        }
        val count = when {
            emitters.active -> 222 + 12 * emitters.slots
            wind.burst < 1f -> 222
            else -> 204
        }
        glDrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, count)
        check(glGetError() == GL_NO_ERROR) { "Lavender GL frame failed" }
    }

    fun release() {
        glUseProgram(0)
        glBindTexture(GL_TEXTURE_2D, 0)
        glDeleteTextures(textures.size, textures, 0)
        for (program in programs) glDeleteProgram(program.id)
    }
}
