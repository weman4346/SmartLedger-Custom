package com.smartledger.ui.home

import android.graphics.RuntimeShader
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.platform.LocalInspectionMode

internal const val CELESTIAL_ORB_SHADER = """
    uniform float2 resolution;
    uniform float2 sunDir;
    uniform float3 bodyColor;
    uniform float3 rimColor;
    uniform float reveal;

    half4 main(float2 xy) {
        float radius = max(resolution.x * 0.34, 1.0);
        float2 p = (xy - 0.5 * resolution) / radius;
        float rr = dot(p, p);
        float r = sqrt(rr);
        float z = sqrt(max(0.0, 1.0 - rr));
        float3 normal = float3(p, z);
        float3 light = normalize(float3(sunDir, -0.36));
        float mu = dot(normal, light);
        float day = smoothstep(-0.13, 0.16, mu);
        float lambert = max(0.0, mu);
        float facing = smoothstep(-0.23, 0.98, dot(p, sunDir));
        float fresnel = pow(1.0 - z, 2.4);
        float rayleigh = exp(-abs(mu) * 6.5) * day;
        float3 gold = float3(1.0, 0.94, 0.75);
        float3 night = float3(0.017, 0.029, 0.082) + bodyColor * (0.11 + 0.21 * z);
        float3 plasma = night + bodyColor * (0.22 * day + 0.59 * lambert);
        plasma += rimColor * (0.18 * rayleigh + 0.095 * fresnel + 0.10 * z);
        plasma += gold * facing * (0.24 * lambert + 0.45 * fresnel);
        float litRim = facing * smoothstep(0.84, 0.995, r);
        plasma = mix(plasma, gold, 0.91 * litRim);
        float aa = 0.85 / radius;
        float surface = 1.0 - smoothstep(1.0 - aa, 1.0 + aa, r);
        float atmosphere = exp(-9.2 * max(0.0, r - 1.0)) * (0.14 + 0.54 * facing);
        atmosphere *= 1.0 - smoothstep(1.26, 1.46, r);
        float alpha = mix(atmosphere, 0.87 + 0.12 * day, surface) * smoothstep(0.0, 0.64, reveal);
        float3 color = mix(mix(bodyColor, gold, 0.62 * facing), plasma, surface);
        return half4(clamp(color, 0.0, 1.0) * alpha, alpha);
    }
"""

/** Keep API 33 shader creation and uniform writes out of the software rendering path. */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class CosmicShader(source: String) {
    private val shader = RuntimeShader(source)
    val brush: Brush = ShaderBrush(shader)

    fun orb(w: Float, h: Float, dx: Float, dy: Float, body: Color, rim: Color, reveal: Float) {
        shader.setFloatUniform("resolution", w, h)
        shader.setFloatUniform("sunDir", dx, dy)
        shader.setFloatUniform("bodyColor", body.red, body.green, body.blue)
        shader.setFloatUniform("rimColor", rim.red, rim.green, rim.blue)
        shader.setFloatUniform("reveal", reveal)
    }
}

@Composable
internal fun rememberCosmicShader(source: String): CosmicShader? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || LocalInspectionMode.current) return null
    return remember(source) {
        try {
            CosmicShader(source)
        } catch (e: IllegalArgumentException) {
            Log.w("SmartLedger", "Using the Canvas lighting fallback", e)
            null
        }
    }
}
