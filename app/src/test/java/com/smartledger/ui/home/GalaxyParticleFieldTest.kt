package com.smartledger.ui.home

import com.smartledger.ui.home.GalaxyGlShaders as Shaders
import com.smartledger.ui.home.GalaxyParticleField as Field
import com.smartledger.ui.home.GalaxyRenderConfig as Config
import com.smartledger.ui.home.GalaxyRenderConfig.Layer
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class GalaxyParticleFieldTest {
    @Test fun deterministicPackedStreamsHaveFinitePhysicalAttributes() {
        val field = Field.generate()
        val repeat = Field.generate()
        assertTrue(field.stars.contentEquals(repeat.stars))
        assertTrue(field.dust.contentEquals(repeat.dust))
        assertEquals(Field.STAR_COUNT * Field.STRIDE_FLOATS, field.stars.size)
        assertEquals(Field.DUST_COUNT * Field.STRIDE_FLOATS, field.dust.size)
        assertEquals(14_000, Field.BULGE_COUNT)
        assertEquals(18_000, Field.DISK_COUNT)
        assertEquals(34_000, Field.ARM_COUNT)
        assertEquals(8_600, Field.HALO_COUNT)
        assertEquals(400, Field.HERO_COUNT)
        assertEquals(75_000, Field.STAR_COUNT)
        assertEquals(340, Field.RIBBON_COUNT)
        assertEquals(1_200, Field.ABSORPTION_COUNT)
        assertEquals(1_800, Field.WISP_COUNT)
        assertEquals(3_000, Field.DUST_COUNT)
        for (buffer in listOf(field.stars, field.dust)) {
            assertTrue(buffer.all { it.isFinite() })
            for (i in buffer.indices step Field.STRIDE_FLOATS) {
                assertTrue(buffer[i] in 0f..10.5f)
                assertTrue(abs(buffer[i + 2]) < 16f)
                assertTrue(buffer[i + 3] > 0f)
                for (j in 0..3) assertTrue(buffer[i + Field.COLOR_SIZE_OFFSET + j] > 0f)
                assertTrue(buffer[i + Field.PHASE_OFFSET] in 0f..1f)
            }
        }
    }

    @Test fun populationsUsePhysicalRatesAndSeparateAbsorptionFromEmission() {
        val (stars, dust) = Field.generate().let { it.stars to it.dust }
        val armStart = Field.BULGE_COUNT + Field.DISK_COUNT
        val haloStart = armStart + Field.ARM_COUNT
        var references = 0
        var giants = 0
        for (i in 0 until Field.STAR_COUNT) {
            val base = i * Field.STRIDE_FLOATS
            val r = stars[base]
            val height = abs(stars[base + 2])
            val rate = stars[base + 3]
            val expected = if (i >= Field.STAR_COUNT - Field.HERO_COUNT) Field.HERO else Field.NORMAL
            assertEquals(expected, stars[base + Field.KIND_OFFSET], 0f)
            when {
                i < Field.BULGE_COUNT -> assertTrue(r <= 0.44f && height <= 0.222f)
                i < armStart -> assertTrue(r in 0.16f..3.30f && height < 0.32f)
                i < haloStart -> assertTrue(r in 0.14f..3.80f && height < 0.27f)
            }
            if (i in haloStart until haloStart + Field.REFERENCE_COUNT) {
                references++
                assertTrue(r >= 5.5f && rate in 0.03f..0.06f)
            } else assertEquals(Field.keplerSpeed(r), rate, 0.000001f)
            if (stars[base + Field.COLOR_SIZE_OFFSET] > 1f) giants++
        }
        assertEquals(3_000, references)
        assertTrue(giants > 300)
        for (i in 0 until Field.DUST_COUNT) {
            val base = i * Field.STRIDE_FLOATS
            val alpha = dust[base + Field.PHASE_OFFSET]
            val kind = dust[base + Field.KIND_OFFSET]
            assertEquals(Field.keplerSpeed(dust[base]), dust[base + 3], 0f)
            if (i < Field.ABSORPTION_COUNT) {
                assertEquals(Field.ABSORPTION, kind, 0f)
                assertTrue(dust[base] in 0.36f..2.65f)
                if (i < Field.RIBBON_COUNT) assertTrue(dust[base] <= 0.95f)
                assertTrue(alpha in 0.24f..0.46f)
                val rgb = base + Field.COLOR_SIZE_OFFSET
                assertEquals(0.014f, dust[rgb], 0f)
                assertEquals(0.010f, dust[rgb + 1], 0f)
                assertEquals(0.019f, dust[rgb + 2], 0f)
            } else {
                assertEquals(Field.WISP, kind, 0f)
                assertTrue(dust[base] in 0.18f..3.40f)
                assertTrue(alpha in 0.030f..0.072f)
                assertTrue(dust[base + Field.COLOR_SIZE_OFFSET] > 0.05f)
            }
        }
    }

    @Test fun diskFillsEveryAzimuthAndSurfaceDensityFallsOutward() {
        val stars = Field.generate().stars
        val edges = floatArrayOf(0.16f, 0.44f, 0.65f, 1.05f, 1.55f, 2.3f, 3.30f)
        val rings = Array(edges.lastIndex) { IntArray(24) }
        val heights = FloatArray(rings.size)
        val colors = FloatArray(rings.size)
        for (i in Field.BULGE_COUNT until Field.BULGE_COUNT + Field.DISK_COUNT) {
            val base = i * Field.STRIDE_FLOATS
            val ring = rings.indices.first { stars[base] <= edges[it + 1] }
            val sector = (stars[base + 1] * 24 / (2 * PI)).toInt()
            rings[ring][sector]++
            heights[ring] += abs(stars[base + 2])
            val red = base + Field.COLOR_SIZE_OFFSET
            colors[ring] += stars[red + 2] / stars[red]
        }
        var previousDensity = Float.POSITIVE_INFINITY
        for ((i, sectors) in rings.withIndex()) {
            assertTrue(sectors.all { it > 10 })
            val density = sectors.sum() / (edges[i + 1].pow(2) - edges[i].pow(2))
            assertTrue(density < previousDensity)
            previousDensity = density
            heights[i] /= sectors.sum().toFloat()
            colors[i] /= sectors.sum().toFloat()
        }
        assertTrue(heights.first() > 2f * heights.last())
        assertTrue(colors.first() < 0.8f && colors[3] in 0.95f..1.4f && colors.last() > 1.5f)
    }

    @Test fun blackbodySpectraArePreservedExceptForArmEmissionKnots() {
        val stars = Field.generate().stars
        val armStart = Field.BULGE_COUNT + Field.DISK_COUNT
        var knots = 0
        for (i in 0 until Field.STAR_COUNT) {
            val red = i * Field.STRIDE_FLOATS + Field.COLOR_SIZE_OFFSET
            val energy = max(stars[red], stars[red + 2])
            fun matches(r: Float, g: Float, b: Float) =
                abs(stars[red] / energy - r) < 1e-5f && abs(stars[red + 1] / energy - g) < 1e-5f &&
                    abs(stars[red + 2] / energy - b) < 1e-5f
            if (matches(1f, 0.39f, 0.32f)) {
                assertTrue(i in armStart until armStart + Field.ARM_COUNT)
                knots++
            } else {
                val warm = matches(1f, 0.49f, 0.19f) || matches(1f, 0.68f, 0.40f) || matches(1f, 0.91f, 0.81f)
                if (i < Field.BULGE_COUNT) assertTrue(warm)
                assertTrue(warm || matches(0.73f, 0.82f, 1f) || matches(0.48f, 0.64f, 1f) ||
                    matches(0.40f, 0.55f, 1f))
            }
        }
        assertEquals(Field.ARM_COUNT / 25, knots)
    }

    @Test fun keplerRateDropsStrictlyFromBulgeToDiskEdge() {
        val inner = Field.keplerSpeed(0.1f)
        val middle = Field.keplerSpeed(0.5f)
        val outer = Field.keplerSpeed(1.5f)
        assertTrue(inner > middle && middle > outer && outer > 0f)
        for (i in 1..380) assertTrue(Field.keplerSpeed(i / 100f) < Field.keplerSpeed((i - 1) / 100f))
    }

    @Test fun onlyNearSideDustCanOccludeTheBulgeAndBackground() {
        val passes = Config.passes
        val core = passes.indexOfFirst { it.layer == Layer.CORE }
        val bulge = passes.indexOfFirst { it.layer == Layer.STAR && it.first == 0 }
        val absorption = passes.indexOfFirst { it.layer == Layer.ABSORPTION }
        assertTrue(core > 0 && bulge > core && absorption > bulge)
        assertEquals(Field.BULGE_COUNT, passes[bulge].count)
        assertTrue(passes.take(core).all { it.side == -1f && it.additive })
        assertTrue(passes.drop(absorption).all { it.side == 1f })
        assertFalse(passes[absorption].additive)
        assertTrue(passes.last().layer == Layer.HERO)
        for (side in listOf(-1f, 1f)) {
            val disk = passes.single { it.layer == Layer.STAR && it.side == side }
            assertEquals(Field.BULGE_COUNT, disk.first)
            assertEquals(Field.DISK_COUNT + Field.ARM_COUNT + Field.HALO_COUNT, disk.count)
            val coverage = IntArray(Field.STAR_COUNT)
            for (pass in passes) {
                if (pass.layer !in listOf(Layer.STAR, Layer.HERO) || pass.side == -side) continue
                for (i in pass.first until pass.first + pass.count) coverage[i]++
            }
            assertTrue(coverage.all { it == 1 })
        }
    }

    @Test fun offAxisProjectionPinsOriginThroughTiltRollAndResize() {
        val p = FloatArray(16)
        val v = FloatArray(16)
        Config.projection(p, 1080, 2400, 540f, 840f)
        assertEquals(0f, -p[8], 1e-6f)
        assertEquals(0.30f, -p[9], 1e-6f)
        for ((w, h) in listOf(1080 to 2400, 2389 to 1081, 720 to 1560)) {
            val x = w * 0.432f + 0.25f
            val y = h * 0.346f + 0.75f
            Config.projection(p, w, h, x, y)
            for (direction in -1..1) {
                Config.view(v, direction * GyroTiltFilter.MAX_YAW, -direction * GyroTiltFilter.MAX_PITCH)
                val clipW = p[11] * v[14]
                val nx = (p[0] * v[12] + p[8] * v[14]) / clipW
                val ny = (p[5] * v[13] + p[9] * v[14]) / clipW
                assertEquals(x, (1f + nx) * w / 2, 0.0005f)
                assertEquals(y, (1f - ny) * h / 2, 0.0005f)
                for (row in 0..2) for (other in 0..2) {
                    var dot = 0f
                    for (k in 0..2) dot += v[row + k * 4] * v[other + k * 4]
                    assertEquals(if (row == other) 1f else 0f, dot, 1e-6f)
                }
            }
        }
    }

    @Test fun projectedHaloCoversAllCornersAndRibbonCrossesTheLowerApron() {
        val field = Field.generate()
        val view = FloatArray(16)
        val proj = FloatArray(16)
        Config.projection(proj, 1080, 2340, 1080f * Config.SUN_X, 2340f * Config.SUN_Y)
        val haloStart = Field.BULGE_COUNT + Field.DISK_COUNT + Field.ARM_COUNT
        val poses = (-1..1).map { it * GyroTiltFilter.MAX_YAW to it * GyroTiltFilter.MAX_PITCH } +
            (GyroTiltFilter.MAX_YAW to Math.toRadians(-3.5).toFloat())
        for ((yaw, pitch) in poses) {
            Config.view(view, yaw, pitch)
            for (phase in listOf(0f, 0.55f, 1.2f, 3.2f, 5.5f, 25f)) {
                val corners = IntArray(4)
                val anchors = IntArray(4)
                var occluders = 0
                fun project(data: FloatArray, first: Int, count: Int) {
                    for (i in first until first + count) {
                        val slot = i * Field.STRIDE_FLOATS
                        val angle = data[slot + 1] + phase * data[slot + 3]
                        val x = data[slot] * cos(angle)
                        val y = data[slot + 2]
                        val z = data[slot] * sin(angle)
                        fun eye(row: Int) = x * view[row] + y * view[4 + row] + z * view[8 + row] + view[12 + row]
                        val depth = -eye(2)
                        if (depth !in Config.NEAR..Config.FAR) continue
                        val u = (1f + proj[0] * eye(0) / depth - proj[8]) / 2f
                        val v = (1f - proj[5] * eye(1) / depth + proj[9]) / 2f
                        if (u !in 0f..1f || v !in 0f..1f) continue
                        if (data === field.dust) {
                            if (depth > Config.DISTANCE) continue
                            val distance = hypot((u - Config.SUN_X) * 1080, (v - Config.SUN_Y) * 2340)
                            assertTrue("Dust center only $distance px from the balance", distance > 100f)
                            if (i < Field.RIBBON_COUNT && abs(u - Config.SUN_X) < 0.25f &&
                                v in (Config.SUN_Y + 0.025f)..(Config.SUN_Y + 0.19f)) occluders++
                        } else if (abs(u - 0.5f) > 0.32f && abs(v - 0.5f) > 0.36f) {
                            val corner = (if (u > 0.5f) 1 else 0) + (if (v > 0.5f) 2 else 0)
                            corners[corner]++
                            if (i < haloStart + Field.REFERENCE_COUNT) anchors[corner]++
                        }
                    }
                }
                project(field.stars, haloStart, Field.HALO_COUNT)
                project(field.dust, 0, Field.ABSORPTION_COUNT)
                assertTrue(corners.all { it >= 5 })
                assertTrue(anchors.all { it > 0 })
                assertTrue(occluders > 20)
            }
        }
    }

    @Test fun gyroLocksImmediatelyAndClampsInBothDirections() {
        val filter = GyroTiltFilter()
        for (sign in listOf(-1f, 1f)) {
            filter.reset()
            filter.update(0.8f, -1.5f, 0f)
            assertEquals(0f, filter.yawRad, 0f)
            assertEquals(0f, filter.pitchRad, 0f)
            repeat(100) {
                filter.update(0.8f + sign, -1.5f - sign, 0.02f)
                assertTrue(abs(filter.yawRad) <= GyroTiltFilter.MAX_YAW)
                assertTrue(abs(filter.pitchRad) <= GyroTiltFilter.MAX_PITCH)
            }
            assertEquals(sign * 5.5f, Math.toDegrees(filter.yawRad.toDouble()).toFloat(), 0.001f)
            assertEquals(-sign * 4.5f, Math.toDegrees(filter.pitchRad.toDouble()).toFloat(), 0.001f)
        }
    }

    @Test fun gyroUsesShortestArcAcrossThePiBoundary() {
        val filter = GyroTiltFilter()
        val angle = PI.toFloat() - 0.01f
        filter.update(angle, -angle, 0f)
        filter.update(-angle, angle, 0.02f)
        val first = filter.yawRad
        assertTrue(first > 0f && first < 0.003f)
        repeat(40) { filter.update(-angle, angle, 0.02f) }
        assertTrue(filter.yawRad in first..0.009f)
        assertTrue(filter.pitchRad in -0.008f..-0.005f)
    }

    @Test fun gyroRecentersAtDifferentSampleRatesAndRejectsInvalidSamples() {
        for (hz in listOf(30, 100)) {
            val filter = GyroTiltFilter()
            filter.update(0f, 0f, 0f)
            repeat(hz) { filter.update(-0.15f, 0.14f, 1f / hz) }
            assertTrue(filter.yawRad < -0.04f && filter.pitchRad > 0.04f)
            filter.update(Float.NaN, Float.POSITIVE_INFINITY, 1f)
            repeat(75 * hz) { filter.update(-0.15f, 0.14f, 1f / hz) }
            assertTrue(abs(filter.yawRad) < 0.0002f && abs(filter.pitchRad) < 0.0002f)
        }
    }

    @Test fun exportPreviewAssetsIfRequested() {
        val path = System.getenv("SMARTLEDGER_GL_PREVIEW_DIR")
        if (path.isNullOrBlank()) return
        val dir = File(path)
        check(dir.isDirectory || dir.mkdirs()) { "Cannot create preview directory $dir" }
        val field = Field.generate()
        fun export(name: String, data: FloatArray) {
            val bytes = ByteBuffer.allocate(data.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            bytes.asFloatBuffer().put(data)
            File(dir, name).writeBytes(bytes.array())
        }
        export("stars.bin", field.stars)
        export("dust.bin", field.dust)
        File(dir, "shaders.json").writeText(json(previewSpec()), Charsets.UTF_8)
    }

    private fun previewSpec() = mapOf(
        "shaders" to mapOf(
            "particleVertex" to Shaders.PARTICLE_VERTEX, "starFragment" to Shaders.STAR_FRAGMENT,
            "heroFragment" to Shaders.HERO_FRAGMENT, "dustFragment" to Shaders.DUST_FRAGMENT,
            "wispFragment" to Shaders.WISP_FRAGMENT, "coreVertex" to Shaders.CORE_VERTEX,
            "coreFragment" to Shaders.CORE_FRAGMENT, "screenVertex" to Shaders.SCREEN_VERTEX,
            "downsampleFragment" to Shaders.DOWNSAMPLE_FRAGMENT,
            "upsampleFragment" to Shaders.UPSAMPLE_FRAGMENT, "compositeFragment" to Shaders.COMPOSITE_FRAGMENT
        ),
        "starCount" to Field.STAR_COUNT, "dustCount" to Field.DUST_COUNT,
        "bulgeCount" to Field.BULGE_COUNT, "diskCount" to Field.DISK_COUNT, "armCount" to Field.ARM_COUNT,
        "ribbonCount" to Field.RIBBON_COUNT,
        "haloCount" to Field.HALO_COUNT, "referenceCount" to Field.REFERENCE_COUNT,
        "heroCount" to Field.HERO_COUNT, "absorptionCount" to Field.ABSORPTION_COUNT,
        "wispCount" to Field.WISP_COUNT, "strideFloats" to Field.STRIDE_FLOATS,
        "attributeOffsets" to mapOf("aOrbit" to Field.ORBIT_OFFSET, "aColorSize" to Field.COLOR_SIZE_OFFSET,
            "aPhase" to Field.PHASE_OFFSET, "aKind" to Field.KIND_OFFSET),
        "fovDeg" to Config.FOV_DEG, "baseTiltDeg" to Config.TILT_DEG, "rollDeg" to Config.ROLL_DEG,
        "cameraDistance" to Config.DISTANCE, "near" to Config.NEAR, "far" to Config.FAR,
        "clearLinearRgb" to listOf(Config.CLEAR_R, Config.CLEAR_G, Config.CLEAR_B),
        "bloomLevels" to Config.LEVELS, "bloomThreshold" to Config.THRESHOLD,
        "fallbackThreshold" to Config.LDR_THRESHOLD, "bloomKnee" to Config.KNEE,
        "bloomIntensity" to Config.BLOOM_INTENSITY, "exposure" to Config.EXPOSURE,
        "sunCenter" to listOf(Config.SUN_X, Config.SUN_Y), "sunRadiusDp" to Config.SUN_RADIUS_DP,
        "pointSizeScale" to Config.POINT_SCALE, "maxPointSize" to Config.MAX_POINT_SIZE,
        "starSizeLimitPerPixel" to Config.STAR_SIZE_LIMIT, "fallbackSceneStep" to Config.LDR_STEP,
        "coreGlowIntensity" to Config.CORE_INTENSITY, "coreGlowRadius" to Config.CORE_RADIUS,
        "maxYawRad" to GyroTiltFilter.MAX_YAW, "maxPitchRad" to GyroTiltFilter.MAX_PITCH,
        "view" to FloatArray(16).apply { Config.view(this, 0f, 0f) }.toList(),
        "gyroView" to FloatArray(16).apply {
            Config.view(this, GyroTiltFilter.MAX_YAW, Math.toRadians(-3.5).toFloat())
        }.toList(),
        "portraitProjection" to FloatArray(16).apply {
            Config.projection(this, 1080, 2340, 1080 * Config.SUN_X, 2340 * Config.SUN_Y)
        }.toList(),
        "drawOrder" to Config.passes.map {
            mapOf("layer" to it.layer.name, "first" to it.first, "count" to it.count,
                "depthSide" to it.side, "additive" to it.additive,
                "mode" to if (it.layer == Layer.CORE) "TRIANGLE_STRIP" else "POINTS",
                "buffer" to if (it.layer == Layer.CORE) null else if (it.dust) "dust" else "stars")
        }
    )

    private fun json(value: Any?): String = when (value) {
        null -> "null"
        is Number, is Boolean -> value.toString()
        is String -> buildString {
            append('"')
            for (c in value) when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
            }
            append('"')
        }
        is Map<*, *> -> value.entries.joinToString(",\n", "{", "}") { json(it.key) + ":" + json(it.value) }
        is List<*> -> value.joinToString(",", "[", "]") { json(it) }
        else -> error("Unsupported preview value $value")
    }
}
