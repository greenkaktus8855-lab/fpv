package com.fpvvision.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Surface
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.core.content.ContextCompat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.random.Random

/** Сырой кадр, считанный из OpenGL (RGBA, строки снизу вверх). */
class RawFrame(val width: Int, val height: Int, val pixels: ByteBuffer)

/**
 * GLSurfaceView, который принимает кадры CameraX как внешнюю OES-текстуру
 * и рисует их через шейдер, имитирующий аналоговую FPV-камеру.
 */
class FpvGlView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : GLSurfaceView(context, attrs) {

    private val renderer = FpvRenderer()

    /** Вызывается, если GL-контекст был потерян и камеру нужно подключить заново. */
    var onContextRecreated: (() -> Unit)? = null

    /** Передаётся в Preview.setSurfaceProvider(). */
    val surfaceProvider: Preview.SurfaceProvider = Preview.SurfaceProvider { request ->
        queueEvent { renderer.handleRequest(request) }
    }

    init {
        setEGLContextClientVersion(2)
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    fun setMirror(mirror: Boolean) {
        renderer.mirror = mirror
    }

    fun setParams(effectsOn: Boolean, intensity: Float, brightness: Float, contrast: Float) {
        renderer.intensity = if (effectsOn) intensity else 0f
        renderer.brightness = brightness
        renderer.contrast = contrast
    }

    /** Запрашивает снимок следующего отрисованного кадра (с эффектами). */
    fun capture(callback: (RawFrame) -> Unit) {
        renderer.captureCallback = callback
    }

    private inner class FpvRenderer : GLSurfaceView.Renderer {

        @Volatile var intensity = 0.6f
        @Volatile var brightness = 0f
        @Volatile var contrast = 1f
        @Volatile var mirror = false
        @Volatile var rotationDeg = 0
        @Volatile var captureCallback: ((RawFrame) -> Unit)? = null

        private var program = 0
        private var aPos = 0
        private var uTex = 0
        private var uTransform = 0
        private var uRes = 0
        private var uTime = 0
        private var uIntensity = 0
        private var uBrightness = 0
        private var uContrast = 0
        private var uGlitch = 0
        private var uSeed = 0
        private var uHasFrame = 0

        private var texId = 0
        private var surfaceTexture: SurfaceTexture? = null
        private var pendingRequest: SurfaceRequest? = null
        private var glReady = false
        private var hasFrame = false
        private val frameAvailable = AtomicBoolean(false)

        private var viewW = 1
        private var viewH = 1
        private var bufW = 1280
        private var bufH = 720

        private val texMatrix = FloatArray(16)
        private val cropM = FloatArray(16)
        private val mirrorM = FloatArray(16)
        private val rotM = FloatArray(16)
        private val tmp1 = FloatArray(16)
        private val tmp2 = FloatArray(16)
        private val total = FloatArray(16)

        private val startMs = SystemClock.elapsedRealtime()
        private var nextGlitchAt = startMs + 1500L
        private var glitchStart = 0L
        private var glitchDur = 0L
        private var glitchStrength = 0f
        private var glitchSeed = 0f

        private val quad: FloatBuffer = ByteBuffer.allocateDirect(8 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
                position(0)
            }

        init {
            Matrix.setIdentityM(texMatrix, 0)
        }

        // ---------- запросы поверхности от CameraX (GL-поток) ----------

        fun handleRequest(request: SurfaceRequest) {
            pendingRequest?.willNotProvideSurface()
            pendingRequest = request
            if (glReady) fulfillRequest()
        }

        private fun fulfillRequest() {
            val request = pendingRequest ?: return
            pendingRequest = null

            val size = request.resolution
            bufW = size.width
            bufH = size.height

            surfaceTexture?.let {
                try {
                    it.setOnFrameAvailableListener(null)
                    it.release()
                } catch (_: Exception) {
                }
            }

            val st = SurfaceTexture(texId)
            st.setDefaultBufferSize(size.width, size.height)
            st.setOnFrameAvailableListener { frameAvailable.set(true) }
            surfaceTexture = st
            hasFrame = false
            frameAvailable.set(false)
            rotationDeg = 0

            val surface = Surface(st)
            val executor = ContextCompat.getMainExecutor(context)
            request.setTransformationInfoListener(executor) { info ->
                rotationDeg = info.rotationDegrees
            }
            request.provideSurface(surface, executor) { surface.release() }
        }

        // ---------- Renderer ----------

        override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
            val hadCamera = surfaceTexture != null
            surfaceTexture = null
            hasFrame = false
            frameAvailable.set(false)

            val vs = compile(GLES20.GL_VERTEX_SHADER, VERTEX_SHADER)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, FRAGMENT_SHADER)
            program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            val linked = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
            if (linked[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(program)
                throw RuntimeException("Program link failed: $log")
            }

            aPos = GLES20.glGetAttribLocation(program, "aPos")
            uTex = GLES20.glGetUniformLocation(program, "uTex")
            uTransform = GLES20.glGetUniformLocation(program, "uTransform")
            uRes = GLES20.glGetUniformLocation(program, "uRes")
            uTime = GLES20.glGetUniformLocation(program, "uTime")
            uIntensity = GLES20.glGetUniformLocation(program, "uIntensity")
            uBrightness = GLES20.glGetUniformLocation(program, "uBrightness")
            uContrast = GLES20.glGetUniformLocation(program, "uContrast")
            uGlitch = GLES20.glGetUniformLocation(program, "uGlitch")
            uSeed = GLES20.glGetUniformLocation(program, "uSeed")
            uHasFrame = GLES20.glGetUniformLocation(program, "uHasFrame")

            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            texId = tex[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE
            )
            GLES20.glTexParameteri(
                GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE
            )

            glReady = true
            if (pendingRequest != null) {
                fulfillRequest()
            } else if (hadCamera) {
                // Контекст пересоздан, а камера писала в старую текстуру: подключаем камеру заново.
                this@FpvGlView.post { onContextRecreated?.invoke() }
            }
        }

        override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
            GLES20.glViewport(0, 0, width, height)
            viewW = maxOf(width, 1)
            viewH = maxOf(height, 1)
        }

        override fun onDrawFrame(gl: GL10?) {
            val st = surfaceTexture
            if (st != null && frameAvailable.getAndSet(false)) {
                try {
                    st.updateTexImage()
                    st.getTransformMatrix(texMatrix)
                    hasFrame = true
                } catch (_: RuntimeException) {
                    // SurfaceTexture уже освобождена, ждём новый запрос от CameraX.
                }
            }

            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

            val now = SystemClock.elapsedRealtime()
            val time = ((now - startMs) / 1000f) % 1000f
            val glitch = updateGlitch(now, intensity)

            buildTransform()

            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texId)
            GLES20.glUniform1i(uTex, 0)
            GLES20.glUniformMatrix4fv(uTransform, 1, false, total, 0)
            GLES20.glUniform2f(uRes, viewW.toFloat(), viewH.toFloat())
            GLES20.glUniform1f(uTime, time)
            GLES20.glUniform1f(uIntensity, intensity)
            GLES20.glUniform1f(uBrightness, brightness)
            GLES20.glUniform1f(uContrast, contrast)
            GLES20.glUniform1f(uGlitch, glitch)
            GLES20.glUniform1f(uSeed, glitchSeed)
            GLES20.glUniform1f(uHasFrame, if (hasFrame) 1f else 0f)

            quad.position(0)
            GLES20.glEnableVertexAttribArray(aPos)
            GLES20.glVertexAttribPointer(aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GLES20.glDisableVertexAttribArray(aPos)

            val cb = captureCallback
            if (cb != null) {
                captureCallback = null
                cb(readFrame())
            }
        }

        /** texMatrix * rotation * mirror * crop(center-crop под размер экрана). */
        private fun buildTransform() {
            val rot = ((rotationDeg % 360) + 360) % 360
            val contentAspect =
                if (rot % 180 == 0) bufW.toFloat() / bufH else bufH.toFloat() / bufW
            val viewAspect = viewW.toFloat() / viewH
            var sx = 1f
            var sy = 1f
            if (contentAspect > viewAspect) sx = viewAspect / contentAspect
            else sy = contentAspect / viewAspect

            Matrix.setIdentityM(cropM, 0)
            Matrix.translateM(cropM, 0, 0.5f, 0.5f, 0f)
            Matrix.scaleM(cropM, 0, sx, sy, 1f)
            Matrix.translateM(cropM, 0, -0.5f, -0.5f, 0f)

            Matrix.setIdentityM(mirrorM, 0)
            if (mirror) {
                Matrix.translateM(mirrorM, 0, 0.5f, 0.5f, 0f)
                Matrix.scaleM(mirrorM, 0, -1f, 1f, 1f)
                Matrix.translateM(mirrorM, 0, -0.5f, -0.5f, 0f)
            }

            Matrix.setIdentityM(rotM, 0)
            Matrix.translateM(rotM, 0, 0.5f, 0.5f, 0f)
            Matrix.rotateM(rotM, 0, rot.toFloat(), 0f, 0f, 1f)
            Matrix.translateM(rotM, 0, -0.5f, -0.5f, 0f)

            Matrix.multiplyMM(tmp1, 0, mirrorM, 0, cropM, 0)
            Matrix.multiplyMM(tmp2, 0, rotM, 0, tmp1, 0)
            Matrix.multiplyMM(total, 0, texMatrix, 0, tmp2, 0)
        }

        /** Случайные кратковременные сбои сигнала. Возвращает силу сбоя 0..1. */
        private fun updateGlitch(now: Long, level: Float): Float {
            if (level <= 0.01f) {
                glitchDur = 0L
                return 0f
            }
            if (glitchDur == 0L && now >= nextGlitchAt) {
                glitchStart = now
                glitchDur = Random.nextLong(70L, 420L)
                glitchStrength = 0.35f + Random.nextFloat() * 0.65f
                glitchSeed = Random.nextFloat() * 10f
            }
            if (glitchDur > 0L) {
                val p = (now - glitchStart).toFloat() / glitchDur
                if (p >= 1f) {
                    glitchDur = 0L
                    val base = 4200f - 3600f * level
                    nextGlitchAt = now + (base * (0.4f + Random.nextFloat() * 1.2f)).toLong()
                    return 0f
                }
                val env = if (p < 0.15f) p / 0.15f else 1f - (p - 0.15f) / 0.85f * 0.6f
                return glitchStrength * env * (0.4f + 0.6f * level)
            }
            return 0f
        }

        private fun readFrame(): RawFrame {
            val w = viewW
            val h = viewH
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
            GLES20.glPixelStorei(GLES20.GL_PACK_ALIGNMENT, 1)
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
            buf.rewind()
            return RawFrame(w, h, buf)
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val status = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(shader)
                GLES20.glDeleteShader(shader)
                throw RuntimeException("Shader compile failed: $log")
            }
            return shader
        }
    }

    private companion object {
        const val VERTEX_SHADER = """
attribute vec2 aPos;
varying vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        const val FRAGMENT_SHADER = """
#extension GL_OES_EGL_image_external : require
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif

uniform samplerExternalOES uTex;
uniform mat4 uTransform;
uniform vec2 uRes;
uniform float uTime;
uniform float uIntensity;
uniform float uBrightness;
uniform float uContrast;
uniform float uGlitch;
uniform float uSeed;
uniform float uHasFrame;
varying vec2 vUv;

float hash11(float p) {
    p = fract(p * 0.1031);
    p *= p + 33.33;
    p *= p + p;
    return fract(p);
}

float hash21(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 cam(vec2 uv) {
    vec2 t = (uTransform * vec4(clamp(uv, 0.0, 1.0), 0.0, 1.0)).xy;
    return texture2D(uTex, t).rgb;
}

void main() {
    float I = uIntensity;
    float G = uGlitch;
    float ft = floor(uTime * 30.0);
    vec2 uv = vUv;

    // дрожание строк (потеря синхронизации)
    float line = floor(uv.y * 240.0);
    float jitterOn = step(0.90, hash21(vec2(line + 7.0, ft)));
    uv.x += (hash21(vec2(line, ft)) - 0.5) * 0.010 * I * jitterOn;
    uv.x += sin(uv.y * 14.0 + uTime * 1.9) * 0.0012 * I;

    // бегущая горизонтальная полоса
    float barPos = fract(uTime * 0.08);
    float d = abs(uv.y - barPos);
    d = min(d, 1.0 - d);
    float bar = 1.0 - smoothstep(0.0, 0.12, d);
    uv.x += bar * 0.004 * I * sin(uv.y * 80.0 + uTime * 6.0);

    // кратковременный сбой: смещение горизонтальных полос
    float bandId = floor(uv.y * 16.0);
    float bandOn = step(0.45, hash21(vec2(bandId + uSeed, ft * 0.37)));
    uv.x += (hash21(vec2(bandId, uSeed + ft)) - 0.5) * 0.22 * G * bandOn;
    uv.y += (hash11(ft + uSeed) - 0.5) * 0.04 * G * G;

    // хроматическая аберрация + размытие по горизонтали
    float ca = 0.0012 * I + 0.012 * G;
    vec3 col;
    col.r = cam(vec2(uv.x + ca, uv.y)).r;
    col.g = cam(uv).g;
    col.b = cam(vec2(uv.x - ca, uv.y)).b;
    vec3 smear = cam(vec2(uv.x - 0.0035, uv.y));
    col = mix(col, 0.5 * (col + smear), 0.7 * I);

    if (uHasFrame < 0.5) {
        col = vec3(0.02);
    }

    // яркость и контраст
    col = (col - 0.5) * uContrast + 0.5 + uBrightness;

    // аналоговая цветокоррекция
    float luma = dot(col, vec3(0.299, 0.587, 0.114));
    col = mix(vec3(luma), col, 1.0 - 0.30 * I);
    col *= mix(vec3(1.0), vec3(0.94, 1.04, 0.96), I);
    col += bar * 0.06 * I;

    // scanlines
    float sl = 0.5 + 0.5 * sin(vUv.y * 270.0 * 6.2831853);
    col *= 1.0 - 0.32 * I * (1.0 - sl);

    // шум, полосы шума и "снег"
    vec2 np = floor(vUv * uRes * 0.5);
    float n = hash21(np + ft * 17.13);
    col += (n - 0.5) * 0.28 * I;
    float rowN = hash21(vec2(floor(vUv.y * uRes.y * 0.5), ft));
    float streak = step(0.985, rowN) * hash21(vec2(floor(vUv.x * uRes.x / 8.0), ft + 3.0));
    col += streak * 0.7 * I;
    col += step(1.0 - 0.004 * I, hash21(np * 1.7 + ft * 3.1)) * 0.9;

    // артефакты сбоя
    float blk = hash21(floor(vUv * vec2(uRes.x / 6.0, 70.0)) + ft);
    col += (blk - 0.5) * 0.9 * G * step(0.6, hash21(vec2(bandId, ft + uSeed)));
    float swap = step(0.6, hash11(bandId + uSeed * 3.0 + ft));
    col = mix(col, col.gbr, G * swap);

    // виньетка и мерцание яркости
    vec2 q = vUv - 0.5;
    col *= 1.0 - 0.9 * dot(q, q) * I;
    col *= 1.0 + (hash11(ft) - 0.5) * 0.05 * I;

    gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
    }
}
