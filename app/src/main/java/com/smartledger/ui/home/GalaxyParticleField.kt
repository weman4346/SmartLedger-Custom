package com.smartledger.ui.home

import kotlin.math.*
import kotlin.random.Random

/*
 * 3D density-wave distribution inspired by dgreenheck/webgpu-galaxy (MIT License)
 * and logarithmic spiral blackbody starfield models. The linear intensities feed
 * Marius Bjørge / ARM's Dual-Kawase bloom (SIGGRAPH 2015, four levels) and
 * Krzysztof Narkowicz's ACES Filmic curve (2015, public domain).
 */
internal object GalaxyParticleField {
    const val BULGE_COUNT = 14_000
    const val DISK_COUNT = 18_000
    const val ARM_COUNT = 34_000
    const val HALO_COUNT = 8_600
    const val REFERENCE_COUNT = 3_000
    const val HERO_COUNT = 400
    const val STAR_COUNT = BULGE_COUNT + DISK_COUNT + ARM_COUNT + HALO_COUNT + HERO_COUNT
    const val RIBBON_COUNT = 340
    const val ABSORPTION_COUNT = 1_200
    const val WISP_COUNT = 1_800
    const val DUST_COUNT = ABSORPTION_COUNT + WISP_COUNT

    // Two static VBOs share a layout. Dust uses the phase slot for opacity.
    const val STRIDE_FLOATS = 10
    const val ORBIT_OFFSET = 0
    const val COLOR_SIZE_OFFSET = 4
    const val PHASE_OFFSET = 8
    const val KIND_OFFSET = 9
    const val NORMAL = 0f
    const val HERO = 1f
    const val ABSORPTION = 2f
    const val WISP = 3f
    // Also used by the vertex shader to differentiate the orbit and align gas filaments.
    const val WINDING = 2.15f
    const val ROOT_OFFSET = 0.09f
    const val SPEED_OFFSET = 0.24f
    const val SPEED_EXPONENT = 0.85f
    private const val HII_SITES = 72
    private const val REFERENCE_SECTORS = 60
    private const val TAU = (2.0 * PI).toFloat()

    class Field(val stars: FloatArray, val dust: FloatArray)

    fun keplerSpeed(r: Float) = 1f / (SPEED_OFFSET + r.pow(SPEED_EXPONENT))

    fun generate(): Field = Generator().generate()

    // The renderer only reads these arrays to upload VBOs. Do not retain GL objects or per-view state here.
    private val sharedField by lazy { generate() }

    fun cached(): Field = sharedField

    private class Generator {
        private val random = Random(20261229)
        private val stars = FloatArray(STAR_COUNT * STRIDE_FLOATS)
        private val dust = FloatArray(DUST_COUNT * STRIDE_FLOATS)
        private var starIndex = 0

        private fun unit() = random.nextFloat()
        private fun range(a: Float, b: Float) = a + (b - a) * unit()
        private fun gaussian() = sqrt(-2f * ln(1f - unit())) * cos(TAU * unit())
        private fun normal() = gaussian().coerceIn(-3f, 3f)
        private fun spiral(r: Float, arm: Int) =
            arm * (PI.toFloat() + 0.15f) + 2.61f - WINDING * ln(r + ROOT_OFFSET) +
                0.056f * sin(9f * r + arm) + 0.024f * sin(22f * r - arm)

        private fun armWidth(r: Float) = 0.19f + 0.23f * (r - 0.14f) / (3.8f - 0.14f)
        private fun thickness(r: Float) = 0.021f + 0.074f * exp(-1.65f * r)

        // The same branches, bends and star-forming sites are sampled by the gas and stars.
        private class Spur(val arm: Int, val start: Float, val length: Float, val bend: Float) {
            fun offset(t: Float) = bend * t + 0.085f * sin(7f * t)
        }
        private val spurs = arrayOf(
            Spur(0, 0.38f, 0.56f, 1.34f), Spur(1, 0.54f, 0.74f, -1.56f),
            Spur(0, 0.83f, 0.93f, -1.73f), Spur(1, 1.18f, 1.19f, 1.49f),
            Spur(0, 1.85f, 1.53f, 1.86f)
        )
        private class Site(val r: Float, val angle: Float, val y: Float, val spread: Float)

        // Peak-normalized linear RGB samples along the Planckian locus.
        private val amber3200 = floatArrayOf(1f, 0.49f, 0.19f)
        private val gold4200 = floatArrayOf(1f, 0.68f, 0.40f)
        private val ivory5800 = floatArrayOf(1f, 0.91f, 0.81f)
        private val silver8500 = floatArrayOf(0.73f, 0.82f, 1f)
        private val blue14000 = floatArrayOf(0.48f, 0.64f, 1f)
        private val blue20000 = floatArrayOf(0.40f, 0.55f, 1f)
        private val hydrogen = floatArrayOf(1f, 0.39f, 0.32f)
        private val charcoal = floatArrayOf(0.014f, 0.010f, 0.019f)
        private val champagne = floatArrayOf(0.77f, 0.42f, 0.15f)
        private val pearl = floatArrayOf(0.34f, 0.46f, 0.75f)
        private val sapphire = floatArrayOf(0.15f, 0.29f, 0.70f)
        private val rose = floatArrayOf(0.67f, 0.22f, 0.16f)

        private fun warm() = when (random.nextInt(10)) {
            in 0..4 -> amber3200
            in 5..8 -> gold4200
            else -> ivory5800
        }

        private fun cool() = when (random.nextInt(10)) {
            in 0..4 -> silver8500
            in 5..7 -> blue14000
            8 -> blue20000
            else -> ivory5800
        }

        // Blend populations probabilistically so each individual star retains its spectrum.
        private fun diskColor(r: Float): FloatArray = when {
            r < range(0.45f, 0.85f) -> if (unit() < 0.36f) ivory5800 else warm()
            r < range(1.15f, 1.95f) -> if (unit() < 0.46f) ivory5800 else silver8500
            else -> cool()
        }

        private fun write(
            target: FloatArray, index: Int, r: Float, angle: Float, y: Float, speed: Float,
            rgb: FloatArray, energy: Float, size: Float, phase: Float, kind: Float
        ) {
            val i = index * STRIDE_FLOATS
            target[i + ORBIT_OFFSET] = r
            target[i + 1] = angle
            target[i + 2] = y
            target[i + 3] = speed
            for (c in 0..2) target[i + COLOR_SIZE_OFFSET + c] = rgb[c] * energy
            target[i + COLOR_SIZE_OFFSET + 3] = size
            target[i + PHASE_OFFSET] = phase
            target[i + KIND_OFFSET] = kind
        }

        private fun star(
            r: Float, angle: Float, y: Float, rgb: FloatArray, energy: Float, size: Float,
            speed: Float = keplerSpeed(r), kind: Float = NORMAL
        ) = write(stars, starIndex++, r, angle, y, speed, rgb, energy, size, unit(), kind)

        private fun bulge() {
            repeat(BULGE_COUNT) {
                // Radial magnitude of two independent Gaussian coordinates, truncated
                // by rejection so there is no pile-up on the outside of the bulge.
                var r: Float
                do {
                    r = 0.137f * sqrt(-2f * ln(1f - unit()))
                } while (r > 0.44f)
                val y = normal() * (0.074f - 0.075f * r)
                val giant = unit() < 0.022f
                star(r, TAU * unit(), y, warm(),
                    if (giant) range(1.1f, 2.5f) else range(0.11f, 0.62f),
                    if (giant) range(4.6f, 7f) else range(2.1f, 4.9f))
            }
        }

        private fun disk() {
            repeat(DISK_COUNT) {
                // Include the annular area factor: p(r) proportional to r * exp(-r / h).
                // Two exponential draws give this law without a singular central cusp.
                var r: Float
                do {
                    r = -0.73f * ln((1f - unit()) * (1f - unit()))
                } while (r !in 0.16f..3.30f)
                val giant = unit() < 0.034f
                star(r, TAU * unit(), normal() * 1.35f * thickness(r), diskColor(r),
                    if (giant) range(1.05f, 2.4f) else range(0.10f, 0.56f),
                    if (giant) range(5f, 7.8f) else range(2.3f, 5.1f))
            }
        }

        private fun armRadius(arm: Int, min: Float, max: Float): Float {
            while (true) {
                val r = min + (max - min) * unit().pow(1.21f)
                val density = 0.70f + 0.13f * sin(11f * r + arm * 4f) +
                    0.10f * sin(28f * r - arm * 2f) + 0.07f * sin(68f * r)
                if (unit() < density) return r
            }
        }

        private fun spurPosition(branch: Spur): Float {
            // Thin out segments along each branch without a hard gap at the parent arm.
            while (true) {
                val t = unit()
                if (unit() < 0.60f + 0.32f * sin(17f * t + branch.bend)) return t
            }
        }

        private fun arms(sites: Array<Site>) {
            repeat(ARM_COUNT) { index ->
                val hii = index % 25 == 0
                val r: Float
                val a: Float
                val y: Float
                val gain: Float
                if (hii || unit() < 0.27f) {
                    val site = sites[random.nextInt(if (hii) HII_SITES else sites.size)]
                    val spread = if (hii) 0.018f else site.spread
                    r = site.r + normal() * spread
                    a = site.angle + normal() * spread / r
                    y = site.y + normal() * spread * 0.45f
                    gain = if (hii) 0.64f else 0.88f
                } else if (unit() < 0.22f) {
                    val branch = spurs.random(random)
                    val t = spurPosition(branch)
                    r = branch.start + t * branch.length
                    a = spiral(r, branch.arm) + branch.offset(t) + normal() * armWidth(r) * 0.49f
                    y = normal() * thickness(r)
                    gain = 0.71f
                } else {
                    val arm = index % 2
                    // Sample both arms more densely where perspective spreads the foreground.
                    r = if (index % 8 < 2) armRadius(arm, 1.15f, 2.50f) else armRadius(arm, 0.14f, 3.80f)
                    a = spiral(r, arm) + normal() * armWidth(r)
                    y = normal() * thickness(r) + 0.010f * sin(8f * a + r)
                    gain = 1f
                }
                val giant = unit() < 0.05f
                val flux = if (giant) range(1.1f, 3.3f) else range(0.11f, 0.72f)
                star(r, a, y, if (hii) hydrogen else diskColor(r), flux * gain,
                    if (giant) range(5f, 8.5f) else range(2.4f, 5.4f))
            }
        }

        private fun halo() {
            repeat(HALO_COUNT) { i ->
                val far = i < REFERENCE_COUNT
                val r: Float
                val angle: Float
                val y: Float
                if (far) {
                    // Jitter sectors and elevation bands independently. The off-axis camera
                    // sees down to about -67 degrees in the lower corner at full tilt.
                    val depth = unit()
                    angle = TAU * (i % REFERENCE_SECTORS + unit()) / REFERENCE_SECTORS
                    val band = (i / REFERENCE_SECTORS + unit()) / (REFERENCE_COUNT / REFERENCE_SECTORS)
                    val slope = tan(-1.17f + 1.43f * band)
                    val outer = min(10.5f, 15.95f / abs(slope))
                    r = 5.5f + depth * (outer - 5.5f)
                    y = r * slope
                } else {
                    r = range(0.45f, 3.65f)
                    angle = TAU * unit()
                    y = range(-3.6f, 1.58f)
                }
                val giant = unit() < 0.075f
                val size = if (giant) range(5.4f, 8f) else range(2.5f, 5.1f)
                star(r, angle, y, if (unit() < 0.14f) warm() else cool(),
                    if (giant) range(0.9f, 1.85f) else range(0.09f, 0.55f),
                    size * (if (far) 2.35f else 1f),
                    if (far) range(0.03f, 0.06f) else keplerSpeed(r))
            }
        }

        private fun heroes() {
            repeat(HERO_COUNT) { i ->
                val r = if (i < 36) range(0.27f, 0.55f) else range(0.55f, 3.40f)
                val field = i >= 245
                val a = if (field) TAU * unit() else spiral(r, i % 2) + normal() * 0.23f
                val y = if (field) range(-2.4f, 1.2f) else normal() * 0.082f
                star(r, a, y, if (r < 0.48f || unit() < 0.17f) warm() else cool(),
                    range(1.35f, 3.3f), range(14f, 36f), kind = HERO)
            }
        }

        private fun absorption() {
            repeat(ABSORPTION_COUNT) { i ->
                val r: Float
                val a: Float
                val y: Float
                val size: Float
                if (i < RIBBON_COUNT) {
                    // Wind thin, slightly corrugated strands around the full equator so that
                    // the near half still traces the lower apron as the camera moves.
                    a = TAU * unit()
                    // Double the density along the innermost strand.
                    val strand = (i % 5 - 1).coerceAtLeast(0)
                    r = 0.44f + strand * 0.14f + 0.033f * sin(3f * a + strand) + normal() * 0.015f
                    y = -0.014f + normal() * 0.006f
                    size = range(82f, 156f)
                } else {
                    val branch = if (unit() < 0.13f) spurs.random(random) else null
                    val t = unit() * 0.48f
                    val arm = branch?.arm ?: (i % 2)
                    r = if (branch != null) branch.start + t * branch.length else armRadius(arm, 0.36f, 2.65f)
                    a = spiral(r, arm) + (branch?.offset(t) ?: 0f) - armWidth(r) * 0.79f +
                        0.048f * sin(21f * r + arm) + normal() * 0.052f
                    y = normal() * 0.012f
                    size = range(80f, 154f)
                }
                write(dust, i, r, a, y, keplerSpeed(r), charcoal, 1f, size,
                    range(0.24f, 0.46f), ABSORPTION)
            }
        }

        private fun wisps(sites: Array<Site>) {
            repeat(WISP_COUNT) { i ->
                val r: Float
                val a: Float
                val y: Float
                val inner = i < 396
                val hii = i >= WISP_COUNT - HII_SITES * 2
                when {
                    inner -> {
                        r = range(0.18f, 0.85f)
                        a = TAU * unit()
                        y = normal() * 0.032f
                    }
                    hii -> {
                        val site = sites[i % HII_SITES]
                        r = site.r
                        a = site.angle + normal() * 0.018f
                        y = site.y
                    }
                    i % 5 == 0 -> {
                        val branch = spurs.random(random)
                        val t = spurPosition(branch)
                        r = branch.start + branch.length * t
                        a = spiral(r, branch.arm) + branch.offset(t) + normal() * 0.057f
                        y = normal() * 0.018f
                    }
                    else -> {
                        val arm = i % 2
                        r = if (i % 6 < 2) armRadius(arm, 1.12f, 2.50f) else armRadius(arm, 0.18f, 3.40f)
                        a = spiral(r, arm) + normal() * armWidth(r) * 0.58f
                        y = normal() * 0.021f
                    }
                }
                val color = when {
                    hii -> rose
                    r < range(0.64f, 0.96f) -> champagne
                    r < range(1.05f, 2.1f) -> pearl
                    else -> sapphire
                }
                val size = when {
                    hii -> range(85f, 151f)
                    inner -> range(135f, 218f)
                    else -> range(165f, 252f)
                }
                val opacity = if (inner || r < 0.55f) range(0.030f, 0.048f) else range(0.040f, 0.072f)
                write(dust, ABSORPTION_COUNT + i, r, a, y, keplerSpeed(r), color, 1f, size, opacity, WISP)
            }
        }

        fun generate(): Field {
            bulge()
            disk()
            val sites = Array(320) { i ->
                val spread = range(0.016f, 0.060f)
                val r = if (i < HII_SITES) armRadius(i % 2, 0.74f, 3.40f)
                    else armRadius(i % 2, 0.14f + 3f * spread, 3.80f - 3f * spread)
                val a = spiral(r, i % 2) + normal() * armWidth(r) * 0.67f
                Site(r, a, normal() * thickness(r) * 0.65f, spread)
            }
            arms(sites)
            halo()
            heroes()
            absorption()
            wisps(sites)
            check(starIndex == STAR_COUNT)
            return Field(stars, dust)
        }
    }
}
