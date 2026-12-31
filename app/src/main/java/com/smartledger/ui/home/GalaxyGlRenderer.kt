package com.smartledger.ui.home

import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES30.*
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.TextureView
import com.smartledger.ui.home.GalaxyGlShaders as Shaders
import com.smartledger.ui.home.GalaxyParticleField as Field
import com.smartledger.ui.home.GalaxyRenderConfig as Config
import com.smartledger.ui.home.GalaxyRenderConfig.Layer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.min

private const val TAG = "GalaxyGL"
private const val EGL_OPENGL_ES3_BIT_KHR = 0x0040

/** Release the native window exactly once, after both TextureView and EGL are done with it. */
internal class TextureHandoff(private val release: () -> Unit) {
    private val finished = AtomicInteger()
    private val both = 1 or 2

    fun viewDetached() = finish(1)
    fun eglDetached() = finish(2)

    private fun finish(owner: Int) {
        val previous = finished.getAndUpdate { it or owner }
        if (previous != both && (previous or owner) == both) release()
    }
}

/** UI and sensor writers never wait on rendering. One EGL owner per SurfaceTexture. */
internal class GalaxyGlRenderer(private val onFailure: () -> Unit) : TextureView.SurfaceTextureListener {
    @Volatile var galaxyPhase = 0f
    @Volatile var ambientTimeSec = 0f
    @Volatile var coreBoost = 0f
    @Volatile var sunCenterX = 0f
    @Volatile var sunCenterY = 0f
    @Volatile var sunRadiusPx = 0f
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
    ) : HandlerThread("SmartLedger Galaxy"), Choreographer.FrameCallback {
        private lateinit var handler: Handler
        private lateinit var vsync: Choreographer
        private var display = EGL_NO_DISPLAY
        private var context = EGL_NO_CONTEXT
        private var surface = EGL_NO_SURFACE
        private var pipeline: Pipeline? = null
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
                    Log.e(TAG, "Galaxy rendering failed, using Canvas", failure)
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
            pipeline = Pipeline()
            pipeline!!.initialize()
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (stopping || !isResumed || width <= 0 || height <= 0) return
            if (pipeline == null) initialize()
            if (stopping || !isResumed) return
            pipeline!!.draw(width, height, this@GalaxyGlRenderer)
            if (!stopping && isResumed) {
                eglCheck(eglSwapBuffers(display, surface), "eglSwapBuffers")
                if (!stopping && isResumed) vsync.postFrameCallback(this)
            }
        }
    }
}

private class Program(label: String, vertex: String, fragment: String) {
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

/** Scene plus the four progressively smaller bloom targets, all with the same format. */
private class Targets {
    private val textures = IntArray(Config.LEVELS + 1)
    private val framebuffers = IntArray(textures.size)
    private var width = 0
    private var height = 0
    var hdr = false
        private set

    fun resize(w: Int, h: Int) {
        if (width == w && height == h) return
        release()
        width = w
        height = h
        // RGBA16F is linearly filterable in ES 3.0. Color rendering also needs
        // driver support, so probe every attachment (including the smaller ones).
        hdr = allocate(true)
        if (!hdr) {
            Log.w(TAG, "RGBA16F unavailable, switching scene and bloom to RGBA8")
            release()
            check(allocate(false)) { "RGBA8 scene/bloom framebuffer incomplete" }
        }
    }

    private fun allocate(half: Boolean): Boolean {
        glGenTextures(textures.size, textures, 0)
        glGenFramebuffers(framebuffers.size, framebuffers, 0)
        for (i in textures.indices) {
            glBindTexture(GL_TEXTURE_2D, textures[i])
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glTexImage2D(GL_TEXTURE_2D, 0, if (half) GL_RGBA16F else GL_RGBA8,
                (width shr i).coerceAtLeast(1), (height shr i).coerceAtLeast(1), 0,
                GL_RGBA, if (half) GL_HALF_FLOAT else GL_UNSIGNED_BYTE, null)
            glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[i])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, textures[i], 0)
            val status = glCheckFramebufferStatus(GL_FRAMEBUFFER)
            val error = glGetError()
            if (status != GL_FRAMEBUFFER_COMPLETE || error != GL_NO_ERROR) {
                Log.w(TAG, "FBO level $i status 0x${status.toString(16)}, GL error 0x${error.toString(16)}")
                return false
            }
        }
        return true
    }

    fun bind(level: Int) {
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffers[level])
        glViewport(0, 0, (width shr level).coerceAtLeast(1), (height shr level).coerceAtLeast(1))
    }

    fun sample(level: Int, unit: Int = 0) {
        glActiveTexture(GL_TEXTURE0 + unit)
        glBindTexture(GL_TEXTURE_2D, textures[level])
    }

    fun release() {
        glDeleteFramebuffers(framebuffers.size, framebuffers, 0)
        glDeleteTextures(textures.size, textures, 0)
        framebuffers.fill(0)
        textures.fill(0)
    }
}

/** Confined to the EGL owner thread. No particle data is read back or streamed per frame. */
private class Pipeline {
    private val targets = Targets()
    private val vbos = IntArray(2)
    private val vaos = IntArray(2)
    private val programs = mutableListOf<Program>()
    private val layers = arrayOfNulls<Program>(Layer.entries.size)
    private lateinit var down: Program
    private lateinit var up: Program
    private lateinit var composite: Program
    private val projection = FloatArray(16)
    private val view = FloatArray(16)
    private var maxPointSize = Config.MAX_POINT_SIZE

    private fun program(label: String, vertex: String, fragment: String) =
        Program(label, vertex, fragment).also { programs.add(it) }

    fun initialize() {
        for (layer in Layer.entries) {
            val vertex = if (layer == Layer.CORE) Shaders.CORE_VERTEX else Shaders.PARTICLE_VERTEX
            val fragment = when (layer) {
                Layer.STAR -> Shaders.STAR_FRAGMENT
                Layer.HERO -> Shaders.HERO_FRAGMENT
                Layer.CORE -> Shaders.CORE_FRAGMENT
                Layer.ABSORPTION -> Shaders.DUST_FRAGMENT
                Layer.WISP -> Shaders.WISP_FRAGMENT
            }
            layers[layer.ordinal] = program(layer.name, vertex, fragment)
        }
        down = program("Bloom extraction/down", Shaders.SCREEN_VERTEX, Shaders.DOWNSAMPLE_FRAGMENT)
        up = program("Bloom up", Shaders.SCREEN_VERTEX, Shaders.UPSAMPLE_FRAGMENT)
        composite = program("ACES composite", Shaders.SCREEN_VERTEX, Shaders.COMPOSITE_FRAGMENT)

        val range = FloatArray(2)
        glGetFloatv(GL_ALIASED_POINT_SIZE_RANGE, range, 0)
        maxPointSize = min(range[1], Config.MAX_POINT_SIZE)
        glDisable(GL_DEPTH_TEST)
        glDepthMask(false)
        glDisable(GL_DITHER)
        glGenBuffers(2, vbos, 0)
        glGenVertexArrays(2, vaos, 0)
        val field = Field.cached()
        upload(0, field.stars)
        upload(1, field.dust)
        glBindVertexArray(0)
        glBindBuffer(GL_ARRAY_BUFFER, 0)
        checkGl("initialization")
    }

    private fun upload(index: Int, values: FloatArray) {
        val bytes = values.size * Float.SIZE_BYTES
        val data = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).asFloatBuffer()
        data.put(values).position(0)
        glBindVertexArray(vaos[index])
        glBindBuffer(GL_ARRAY_BUFFER, vbos[index])
        glBufferData(GL_ARRAY_BUFFER, bytes, data, GL_STATIC_DRAW)
        fun attribute(location: Int, components: Int, offset: Int) {
            glEnableVertexAttribArray(location)
            glVertexAttribPointer(location, components, GL_FLOAT, false,
                Field.STRIDE_FLOATS * Float.SIZE_BYTES, offset * Float.SIZE_BYTES)
        }
        attribute(0, 4, Field.ORBIT_OFFSET)
        attribute(1, 4, Field.COLOR_SIZE_OFFSET)
        attribute(2, 1, Field.PHASE_OFFSET)
        attribute(3, 1, Field.KIND_OFFSET)
    }

    fun draw(width: Int, height: Int, state: GalaxyGlRenderer) {
        targets.resize(width, height)
        val time = state.ambientTimeSec
        val phase = state.galaxyPhase
        val boost = state.coreBoost.coerceIn(0f, 1f)
        val radius = state.sunRadiusPx * Config.CORE_RADIUS
        val pixelScale = min(width, height) * Config.POINT_SCALE
        val starLimit = (min(width, height) * Config.STAR_SIZE_LIMIT).coerceIn(1.3f, maxPointSize)
        Config.projection(projection, width, height, state.sunCenterX, state.sunCenterY)
        Config.view(view, state.gyroYawRad, state.gyroPitchRad)
        targets.bind(0)
        glClearColor(Config.CLEAR_R, Config.CLEAR_G, Config.CLEAR_B, 1f)
        glClear(GL_COLOR_BUFFER_BIT)
        glEnable(GL_BLEND)
        for (pass in Config.passes) {
            val program = layers[pass.layer.ordinal]!!
            glUseProgram(program.id)
            if (pass.layer == Layer.CORE || pass.layer == Layer.WISP) {
                glUniform1f(program["uSceneStep"], if (targets.hdr) 0f else Config.LDR_STEP)
            }
            if (pass.additive) glBlendFunc(GL_ONE, GL_ONE)
            else glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
            if (pass.layer == Layer.CORE) {
                glBindVertexArray(0)
                glUniform2f(program["uCenter"], -projection[8], -projection[9])
                glUniform2f(program["uRadius"], 2f * radius / width, 2f * radius / height)
                glUniform1f(program["uCoreIntensity"], Config.CORE_INTENSITY * (1f + 0.34f * boost))
                glDrawArrays(GL_TRIANGLE_STRIP, pass.first, pass.count)
            } else {
                glBindVertexArray(vaos[if (pass.dust) 1 else 0])
                glUniformMatrix4fv(program["uView"], 1, false, view, 0)
                glUniformMatrix4fv(program["uProjection"], 1, false, projection, 0)
                glUniform1f(program["uCoreViewZ"], view[14])
                glUniform1f(program["uDepthSide"], pass.side)
                glUniform1f(program["uGalaxyPhase"], phase)
                glUniform1f(program["uTime"], time)
                glUniform1f(program["uPixelScale"], pixelScale)
                glUniform1f(program["uMaxPointSize"], if (pass.layer == Layer.STAR) starLimit else maxPointSize)
                glDrawArrays(GL_POINTS, pass.first, pass.count)
            }
        }
        glBindVertexArray(0)
        glDisable(GL_BLEND)
        bloom()
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        glViewport(0, 0, width, height)
        glUseProgram(composite.id)
        targets.sample(0)
        targets.sample(1, 1)
        glUniform1i(composite["uScene"], 0)
        glUniform1i(composite["uBloom"], 1)
        glUniform1f(composite["uExposure"], Config.EXPOSURE)
        glUniform1f(composite["uBloomIntensity"], Config.BLOOM_INTENSITY * (1f + 0.22f * boost))
        glDrawArrays(GL_TRIANGLES, 0, 3)
        checkGl("frame")
    }

    private fun bloom() {
        glUseProgram(down.id)
        glUniform1i(down["uSource"], 0)
        glUniform1f(down["uKnee"], Config.KNEE)
        val threshold = if (targets.hdr) Config.THRESHOLD else Config.LDR_THRESHOLD
        for (i in 1..Config.LEVELS) {
            targets.bind(i)
            targets.sample(i - 1)
            glUniform1f(down["uThreshold"], if (i == 1) threshold else 0f)
            glDrawArrays(GL_TRIANGLES, 0, 3)
        }
        // Accumulate into the previous level, never sampling the output attachment.
        glEnable(GL_BLEND)
        glBlendFunc(GL_ONE, GL_ONE)
        glUseProgram(up.id)
        glUniform1i(up["uSource"], 0)
        for (i in Config.LEVELS downTo 2) {
            targets.bind(i - 1)
            targets.sample(i)
            glDrawArrays(GL_TRIANGLES, 0, 3)
        }
        glDisable(GL_BLEND)
    }

    private fun checkGl(stage: String) {
        val error = glGetError()
        check(error == GL_NO_ERROR) { "GL error 0x${error.toString(16)} during $stage" }
    }

    fun release() {
        glUseProgram(0)
        glBindVertexArray(0)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)
        targets.release()
        glDeleteVertexArrays(vaos.size, vaos, 0)
        glDeleteBuffers(vbos.size, vbos, 0)
        for (program in programs) glDeleteProgram(program.id)
    }
}
