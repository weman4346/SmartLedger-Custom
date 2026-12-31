package com.smartledger.ui.home

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Shared by GLES and the JVM preview exporter. All offsets are in floats, screen Y goes down. */
internal object GalaxyRenderConfig {
    internal const val FOV_DEG = 48f
    internal const val TILT_DEG = 66f
    internal const val ROLL_DEG = -28f
    internal const val DISTANCE = 3.45f
    internal const val NEAR = 0.2f
    internal const val FAR = 40f
    internal const val CLEAR_R = 0.0036f
    internal const val CLEAR_G = 0.0066f
    internal const val CLEAR_B = 0.020f
    internal const val SUN_X = 0.5f
    internal const val SUN_Y = 0.34f
    internal const val SUN_RADIUS_DP = 68f
    internal const val POINT_SCALE = DISTANCE / 1080f
    internal const val MAX_POINT_SIZE = 256f
    internal const val STAR_SIZE_LIMIT = 12f / 1080f
    internal const val LDR_STEP = 1f / 255f
    internal const val CORE_INTENSITY = 0.78f
    internal const val CORE_RADIUS = 2.65f
    internal const val LEVELS = 4
    internal const val THRESHOLD = 0.62f
    internal const val LDR_THRESHOLD = 0.45f
    internal const val KNEE = 0.24f
    internal const val BLOOM_INTENSITY = 0.22f
    internal const val EXPOSURE = 0.90f

    enum class Layer { STAR, HERO, CORE, ABSORPTION, WISP }
    class Pass(val layer: Layer, val first: Int, val count: Int, val side: Float) {
        val dust = layer == Layer.WISP || layer == Layer.ABSORPTION
        val additive = layer != Layer.ABSORPTION
    }

    // Back to front. Only the core and the bulge bypass the view-space split.
    val passes = with(GalaxyParticleField) {
        val disk = DISK_COUNT + ARM_COUNT + HALO_COUNT
        arrayOf(
            Pass(Layer.STAR, BULGE_COUNT, disk, -1f),
            Pass(Layer.HERO, BULGE_COUNT + disk, HERO_COUNT, -1f),
            Pass(Layer.WISP, ABSORPTION_COUNT, WISP_COUNT, -1f),
            Pass(Layer.CORE, 0, 4, 0f),
            Pass(Layer.STAR, 0, BULGE_COUNT, 0f),
            Pass(Layer.WISP, ABSORPTION_COUNT, WISP_COUNT, 1f),
            Pass(Layer.ABSORPTION, 0, ABSORPTION_COUNT, 1f),
            Pass(Layer.STAR, BULGE_COUNT, disk, 1f),
            Pass(Layer.HERO, BULGE_COUNT + disk, HERO_COUNT, 1f)
        )
    }

    // Column-major right-handed view. Roll the camera basis around the sight line,
    // leaving the origin exactly at (0, 0, -DISTANCE) for every sensor sample.
    fun view(out: FloatArray, yaw: Float, pitch: Float) {
        val tilt = TILT_DEG * PI / 180.0 + pitch
        val roll = ROLL_DEG * PI / 180.0
        val st = sin(tilt).toFloat()
        val ct = cos(tilt).toFloat()
        val cr = cos(roll).toFloat()
        val sr = sin(roll).toFloat()
        val cy = cos(yaw)
        val sy = sin(yaw)
        out[0] = cr * cy + sr * ct * sy
        out[1] = sr * cy - cr * ct * sy
        out[2] = st * sy
        out[3] = 0f
        out[4] = -sr * st
        out[5] = cr * st
        out[6] = ct
        out[7] = 0f
        out[8] = -cr * sy + sr * ct * cy
        out[9] = -sr * sy - cr * ct * cy
        out[10] = st * cy
        out[11] = 0f
        out[12] = 0f
        out[13] = 0f
        out[14] = -DISTANCE
        out[15] = 1f
    }

    fun projection(out: FloatArray, width: Int, height: Int, xPx: Float, yPx: Float) {
        val f = (1.0 / tan(FOV_DEG * PI / 360.0)).toFloat()
        out.fill(0f)
        out[0] = f * height / width
        out[5] = f
        // clip.w = -view.z, hence the negative NDC offsets.
        out[8] = -(2f * xPx / width - 1f)
        out[9] = -(1f - 2f * yPx / height)
        out[10] = (FAR + NEAR) / (NEAR - FAR)
        out[11] = -1f
        out[14] = 2f * FAR * NEAR / (NEAR - FAR)
    }
}

/*
 * Density waves inspired by dgreenheck/webgpu-galaxy (MIT License) and
 * logarithmic spiral blackbody starfield models. Four-level Dual-Kawase
 * bloom follows Marius Bjørge / ARM (SIGGRAPH 2015, open algorithm).
 * ACES Filmic uses Krzysztof Narkowicz's 2015 public-domain fit.
 */
internal object GalaxyGlShaders {
    internal const val PARTICLE_VERTEX = """#version 300 es
precision highp float;
layout(location=0) in vec4 aOrbit;
layout(location=1) in vec4 aColorSize;
layout(location=2) in float aPhase;
layout(location=3) in float aKind;
uniform mat4 uView, uProjection;
uniform float uCoreViewZ, uDepthSide, uGalaxyPhase, uTime, uPixelScale, uMaxPointSize;
out vec3 vColor;
out float vOpacity;
out vec2 vAxis;
out float vSeed;

void main() {
    float angle = aOrbit.y + uGalaxyPhase * aOrbit.w;
    vec2 radial = vec2(cos(angle), sin(angle));
    vec3 worldPos = vec3(aOrbit.x * radial.x, aOrbit.z, aOrbit.x * radial.y);
    vec4 viewPos = uView * vec4(worldPos, 1.0);
    if ((uDepthSide < 0.0 && viewPos.z >= uCoreViewZ) ||
        (uDepthSide > 0.0 && viewPos.z < uCoreViewZ)) {
        gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
        gl_PointSize = 0.0;
        return;
    }
    gl_Position = uProjection * viewPos;
    float diameter = aColorSize.a * uPixelScale / max(-viewPos.z, 0.45);
    gl_PointSize = clamp(diameter, 1.3, uMaxPointSize);
    vOpacity = aPhase;
    vColor = aColorSize.rgb;
    // Projected distance from the pinned origin, in units at the core plane.
    float apron = length(viewPos.xy) * (-uCoreViewZ) / max(-viewPos.z, 0.2);
    if (aKind < 1.5) {
        // Integer cycles in the clock's 240 second period.
        float cycles = 27.0 + floor(49.0 * aPhase);
        vColor *= 0.91 + 0.09 * sin(6.2831853 * (aPhase + uTime * cycles / 240.0));
        // Leave headroom for the warm continuum under the balance text.
        float resolved = smoothstep(0.07, 0.28, apron);
        float glare = max(vColor.r, vColor.b) * (1.0 - smoothstep(0.115, 0.265, apron));
        vColor *= mix(vec3(0.095, 0.04, 0.015), vec3(1.0), resolved) / (1.0 + 1.65 * glare);
    } else {
        // Differentiate the sheared logarithmic spiral. Equatorial strands follow
        // circular orbits instead, so their long axis stays tangent to the apron.
        bool ribbon = aKind < 2.5 && gl_VertexID < ${GalaxyParticleField.RIBBON_COUNT};
        float slope = ${GalaxyParticleField.WINDING} * aOrbit.x / (aOrbit.x + ${GalaxyParticleField.ROOT_OFFSET})
                    + ${GalaxyParticleField.SPEED_EXPONENT} * uGalaxyPhase * aOrbit.w
                    * (1.0 - ${GalaxyParticleField.SPEED_OFFSET} * aOrbit.w);
        vec2 tangent = vec2(-radial.y, radial.x) - radial * (ribbon ? 0.0 : 1.0 / slope);
        vec3 dv = mat3(uView) * vec3(tangent.x, 0.0, tangent.y);
        vec2 screen = dv.xy * (-viewPos.z) + dv.z * viewPos.xy;
        vAxis = screen * inversesqrt(max(dot(screen, screen), 0.000001));
        vSeed = aOrbit.y * 13.0 + aOrbit.x * 31.0;
        if (aKind > 2.5) {
            float lower = 1.0 - smoothstep(-0.65, 0.12, gl_Position.y / gl_Position.w);
            vOpacity *= 1.0 - 0.36 * lower;
            vOpacity *= smoothstep(0.06, 0.25, apron);
            // Recover some of the area lost when a nearby cloud hits the ES point limit.
            float compression = max(1.0, diameter / uMaxPointSize);
            vColor *= min(compression * compression, 2.5);
        }
    }
}
"""

    internal const val STAR_FRAGMENT = """#version 300 es
precision highp float;
in vec3 vColor;
out vec4 fragColor;
void main() {
    vec2 p = 2.0 * gl_PointCoord - 1.0;
    float d2 = dot(p, p);
    float light = exp(-d2 * 18.0) + exp(-d2 * 4.5) * 0.35;
    fragColor = vec4(vColor * light * (1.0 - smoothstep(0.70, 1.0, d2)), 0.0);
}
"""

    internal const val HERO_FRAGMENT = """#version 300 es
precision highp float;
in vec3 vColor;
out vec4 fragColor;
void main() {
    vec2 p = 2.0 * gl_PointCoord - 1.0;
    float d2 = dot(p, p);
    float r = sqrt(d2);
    float z = sqrt(max(0.0, 1.0 - d2 * 69.44));
    float sphere = (0.45 + 0.68 * z) * (1.0 - smoothstep(0.085, 0.14, r));
    float corona = 0.31 * exp(-d2 * 32.0) + 0.061 * exp(-d2 * 5.6);
    float axis = min(abs(p.x), abs(p.y));
    float spikes = 0.24 * exp(-axis * 47.0 - 3.2 * r);
    fragColor = vec4(vColor * (sphere + corona + spikes) * (1.0 - smoothstep(0.72, 1.0, r)), 0.0);
}
"""

    internal const val DUST_FRAGMENT = """#version 300 es
precision highp float;
in vec3 vColor;
in vec2 vAxis;
in float vOpacity;
in float vSeed;
out vec4 fragColor;
void main() {
    vec2 p = (gl_PointCoord - 0.5) * vec2(2.0, -2.0);
    vec2 q = vec2(dot(p, vAxis), dot(p, vec2(-vAxis.y, vAxis.x)));
    q.y += 0.041 * sin(6.0 * q.x + vSeed) + 0.016 * sin(15.0 * q.x - vSeed);
    float fiber = sin(51.0 * q.y + 3.0 * q.x + vSeed);
    float lane = exp(-2.8 * q.x * q.x - 53.0 * q.y * q.y);
    float veil = exp(-3.8 * q.x * q.x - 12.0 * q.y * q.y);
    float density = lane * (0.83 + 0.23 * fiber) + 0.17 * veil;
    fragColor = vec4(vColor, vOpacity * density * (1.0 - smoothstep(0.52, 1.0, dot(p,p))));
}
"""

    internal const val WISP_FRAGMENT = """#version 300 es
precision highp float;
in vec3 vColor;
in vec2 vAxis;
in float vOpacity;
in float vSeed;
uniform float uSceneStep;
out vec4 fragColor;
void main() {
    vec2 p = (gl_PointCoord - 0.5) * vec2(2.0, -2.0);
    vec2 q = vec2(dot(p, vAxis), dot(p, vec2(-vAxis.y, vAxis.x)));
    q.y += 0.069 * sin(4.7 * q.x + vSeed) + 0.027 * sin(11.0 * q.x - vSeed);
    float fiber = sin(26.0 * q.y + 2.5 * q.x + vSeed);
    float w = exp(-3.0 * q.x * q.x - 9.0 * q.y * q.y) * (0.89 + 0.17 * fiber);
    vec3 light = vColor * vOpacity * w * (1.0 - smoothstep(0.54, 1.0, dot(p,p)));
    float grain = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    fragColor = vec4(max(light + (grain - 0.5) * uSceneStep, 0.0), 0.0);
}
"""

    internal const val CORE_VERTEX = """#version 300 es
precision highp float;
uniform vec2 uCenter, uRadius;
out vec2 vLocal;
void main() {
    vLocal = 2.0 * vec2(gl_VertexID & 1, gl_VertexID >> 1) - 1.0;
    gl_Position = vec4(uCenter + vLocal * uRadius, 0.0, 1.0);
}
"""

    internal const val CORE_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vLocal;
uniform float uCoreIntensity, uSceneStep;
out vec4 fragColor;
void main() {
    const float roll = radians(${GalaxyRenderConfig.ROLL_DEG});
    vec2 p = mat2(cos(roll), -sin(roll), sin(roll), cos(roll)) * vLocal;
    float d2 = dot(p*p, vec2(1.0, 1.76));
    vec3 heart = vec3(3.25, 0.74, 0.154) * exp(-22.0 * d2);
    vec3 veil = vec3(0.32, 0.116, 0.022) * exp(-4.1 * d2);
    // In RGBA8, smooth low-energy light must be dithered before storage.
    // The final display dither cannot recover precision already lost here.
    vec3 light = (heart + veil) * uCoreIntensity * (1.0 - smoothstep(0.72, 1.0, d2));
    float grain = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    fragColor = vec4(max(light + (grain - 0.5) * uSceneStep, 0.0), 0.0);
}
"""

    internal const val SCREEN_VERTEX = """#version 300 es
precision highp float;
out vec2 vUv;
void main() {
    vUv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(vUv * 2.0 - 1.0, 0.0, 1.0);
}
"""

    internal const val DOWNSAMPLE_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vUv;
uniform highp sampler2D uSource;
uniform float uThreshold, uKnee;
out vec4 fragColor;
vec3 tap(vec2 uv) {
    vec3 c = texture(uSource, uv).rgb;
    if (uThreshold <= 0.0) return c;
    float l = max(c.r, max(c.g, c.b));
    float soft = clamp(l - uThreshold + uKnee, 0.0, 2.0 * uKnee);
    soft = soft * soft / (4.0 * uKnee);
    return c * (max(soft, l - uThreshold) / max(l, 0.00001));
}
void main() {
    vec2 d = 0.5 / vec2(textureSize(uSource, 0));
    vec3 sum = tap(vUv) * 4.0;
    sum += tap(vUv - d) + tap(vUv + d);
    sum += tap(vUv + vec2(d.x, -d.y)) + tap(vUv + vec2(-d.x, d.y));
    fragColor = vec4(sum / 8.0, 0.0);
}
"""

    internal const val UPSAMPLE_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vUv;
uniform highp sampler2D uSource;
out vec4 fragColor;
vec3 tap(vec2 offset) {
    return texture(uSource, vUv + offset * 0.5 / vec2(textureSize(uSource, 0))).rgb;
}
void main() {
    vec3 sum = tap(vec2(-2,0)) + tap(vec2(2,0)) + tap(vec2(0,2)) + tap(vec2(0,-2));
    sum += 2.0 * (tap(vec2(-1,1)) + tap(vec2(1,1)) + tap(vec2(1,-1)) + tap(vec2(-1,-1)));
    fragColor = vec4(sum / 12.0, 0.0);
}
"""

    internal const val COMPOSITE_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vUv;
uniform highp sampler2D uScene, uBloom;
uniform float uExposure, uBloomIntensity;
out vec4 fragColor;
vec3 ACESFilm(vec3 x) {
    return clamp((x*(2.51*x+0.03))/(x*(2.43*x+0.59)+0.14), 0.0, 1.0);
}
float noise(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}
void main() {
    vec3 scene = texture(uScene, vUv).rgb;
    vec3 bloom = texture(uBloom, vUv).rgb;
    vec3 linearColor = scene * uExposure + bloom * uBloomIntensity;
    vec2 p = vUv - 0.5;
    linearColor *= 1.0 - 0.17 * dot(p, p);
    vec3 mapped = pow(ACESFilm(linearColor), vec3(1.0 / 2.2));
    float dither = (noise(gl_FragCoord.xy) - noise(gl_FragCoord.yx + 17.0)) * (0.5 / 255.0);
    fragColor = vec4(mapped + dither, 1.0);
}
"""
}
