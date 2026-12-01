package dev.tentacle.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

class Spring(response: Double, dampingFraction: Double, x: Double = 0.0) {
    val k: Double = (2.0 * PI / response) * (2.0 * PI / response)
    val c: Double = 4.0 * PI * dampingFraction / response
    var x: Double = x
    var v: Double = 0.0
    var target: Double = x

    fun step(dtSeconds: Double) {
        val acceleration = -k * (x - target) - c * v
        v += acceleration * dtSeconds
        x += v * dtSeconds
    }

    fun isAtRest(epsilon: Double): Boolean =
        abs(x - target) < epsilon && abs(v) < epsilon * 4.0

    fun snap(value: Double) {
        x = value
        v = 0.0
        target = value
    }
}

data class FlipPose(val card: Double, val lift: Double, val ball: Double, val pop: Double)

/** The four coupled springs and delayed card target used by the native flip. */
class CardFlipState(back: Boolean = false) {
    val card = Spring(0.70, 0.86)
    val lift = Spring(0.34, 0.72)
    val ball = Spring(0.55, 0.52)
    val pop = Spring(0.30, 0.48)

    var direction: Double = -1.0
        private set
    var targetConsole: Boolean = false
        private set
    var running: Boolean = false
        private set

    private var pendingCardTarget: Double? = null
    private var pendingSeconds = 0.0

    init { snap(back) }

    val pose: FlipPose get() = FlipPose(card.x, lift.x, ball.x, pop.x)
    val hasPendingCardTarget: Boolean get() = pendingCardTarget != null

    fun flip() {
        val oldTarget = pendingCardTarget ?: card.target
        val newTarget = if (oldTarget == 0.0) -180.0 else 0.0
        direction = sign(newTarget - oldTarget)
        targetConsole = newTarget == -180.0
        if (running || abs(card.v) > 1.0) {
            pendingCardTarget = null
            card.target = newTarget
        } else {
            pendingCardTarget = newTarget
            pendingSeconds = CARD_TARGET_DELAY_SECONDS
        }
        ball.target = -newTarget
        lift.target = 1.0
        pop.target = 1.0
        running = true
    }

    /** Advance one display frame using four substeps and the prototype's frame cap. */
    fun advanceFrame(dtSeconds: Double) {
        if (!running || dtSeconds <= 0.0) return
        val substep = min(dtSeconds, MAX_FRAME_SECONDS) / FRAME_SUBSTEPS
        repeat(FRAME_SUBSTEPS) { tick(substep) }
    }

    /** Advance one deterministic simulation step. */
    fun tick(dtSeconds: Double) {
        if (dtSeconds <= 0.0) return
        pendingCardTarget?.let { target ->
            pendingSeconds -= dtSeconds
            if (pendingSeconds <= 0.0) {
                card.target = target
                pendingCardTarget = null
            }
        }
        if (pendingCardTarget == null) {
            lift.target = if (abs(card.target - card.x) > 70.0) 1.0 else 0.0
        }
        pop.target = if (abs(ball.target - ball.x) > 55.0) 1.0 else 0.0
        card.step(dtSeconds)
        lift.step(dtSeconds)
        ball.step(dtSeconds)
        pop.step(dtSeconds)
        if (isAtRest()) running = false
    }

    fun snap(back: Boolean) {
        pendingCardTarget = null
        pendingSeconds = 0.0
        card.snap(if (back) -180.0 else 0.0)
        lift.snap(0.0)
        ball.snap(if (back) 180.0 else 0.0)
        pop.snap(0.0)
        direction = if (back) 1.0 else -1.0
        targetConsole = back
        running = false
    }

    fun isAtRest(): Boolean = pendingCardTarget == null &&
        card.isAtRest(0.05) && ball.isAtRest(0.05) &&
        lift.isAtRest(0.002) && pop.isAtRest(0.002)
}

/** Reproduces the prototype's `simAt(ms, back)` loop, including its full final 4 ms tick. */
fun simAt(ms: Int, back: Boolean = false): FlipPose {
    val state = CardFlipState(back)
    state.flip()
    var elapsedMs = 0
    while (elapsedMs < ms) {
        state.tick(SIMULATION_STEP_SECONDS)
        elapsedMs += SIMULATION_STEP_MS
    }
    return state.pose
}

data class Point3(val x: Double, val y: Double, val z: Double)

/** Immutable row-major 4x4 matrix operating on column vectors. */
class Matrix4 private constructor(private val values: DoubleArray) {
    operator fun get(row: Int, column: Int): Double = values[row * 4 + column]

    operator fun times(other: Matrix4): Matrix4 {
        val result = DoubleArray(16)
        for (row in 0..3) for (column in 0..3) {
            var value = 0.0
            for (index in 0..3) value += this[row, index] * other[index, column]
            result[row * 4 + column] = value
        }
        return Matrix4(result)
    }

    fun transform(x: Double, y: Double, z: Double): Point3 {
        val tx = this[0, 0] * x + this[0, 1] * y + this[0, 2] * z + this[0, 3]
        val ty = this[1, 0] * x + this[1, 1] * y + this[1, 2] * z + this[1, 3]
        val tz = this[2, 0] * x + this[2, 1] * y + this[2, 2] * z + this[2, 3]
        val tw = this[3, 0] * x + this[3, 1] * y + this[3, 2] * z + this[3, 3]
        return Point3(tx / tw, ty / tw, tz / tw)
    }

    companion object {
        fun identity(): Matrix4 = Matrix4(doubleArrayOf(
            1.0, 0.0, 0.0, 0.0,
            0.0, 1.0, 0.0, 0.0,
            0.0, 0.0, 1.0, 0.0,
            0.0, 0.0, 0.0, 1.0,
        ))

        fun translation(z: Double): Matrix4 = identity().with(2, 3, z)

        fun rotationX(degrees: Double): Matrix4 {
            val radians = degrees * PI / 180.0
            val c = cos(radians)
            val s = sin(radians)
            return Matrix4(doubleArrayOf(
                1.0, 0.0, 0.0, 0.0,
                0.0, c, -s, 0.0,
                0.0, s, c, 0.0,
                0.0, 0.0, 0.0, 1.0,
            ))
        }

        fun rotationY(degrees: Double): Matrix4 {
            val radians = degrees * PI / 180.0
            val c = cos(radians)
            val s = sin(radians)
            return Matrix4(doubleArrayOf(
                c, 0.0, s, 0.0,
                0.0, 1.0, 0.0, 0.0,
                -s, 0.0, c, 0.0,
                0.0, 0.0, 0.0, 1.0,
            ))
        }

        fun rotationZ(degrees: Double): Matrix4 {
            val radians = degrees * PI / 180.0
            val c = cos(radians)
            val s = sin(radians)
            return Matrix4(doubleArrayOf(
                c, -s, 0.0, 0.0,
                s, c, 0.0, 0.0,
                0.0, 0.0, 1.0, 0.0,
                0.0, 0.0, 0.0, 1.0,
            ))
        }
    }

    private fun with(row: Int, column: Int, value: Double): Matrix4 =
        Matrix4(values.copyOf().also { it[row * 4 + column] = value })
}

data class CardGeometry(
    val matrix: Matrix4,
    val ballX: Double,
    val ballY: Double,
    val ballScale: Double,
    val perspective: Double,
    val retreatScale: Double,
)

data class ViewRotations(val rotationX: Double, val rotationY: Double, val rotationZ: Double)

/**
 * Re-expresses the CSS rotation as Android View Euler angles. Android composes
 * its properties as X-Y-Z in CSS coordinates, while the prototype is X-Z-Y.
 */
fun androidViewRotations(angle: Double, lift: Double, direction: Double): ViewRotations {
    val l = max(0.0, lift)
    val desired = Matrix4.rotationX(CARD_TILT_X * l) *
        Matrix4.rotationZ(CARD_TILT_Z * l * direction) * Matrix4.rotationY(angle)
    val rotationY = asin(desired[0, 2].coerceIn(-1.0, 1.0))
    val cosY = cos(rotationY)
    val rotationX: Double
    val rotationZ: Double
    if (abs(cosY) < EULER_GIMBAL_EPSILON) {
        // At Y = +/-90 degrees X and Z are coupled. Z = 0 gives a stable,
        // exact representative; the sign accounts for either pole.
        rotationX = atan2(sign(desired[0, 2]) * desired[1, 0], desired[1, 1])
        rotationZ = 0.0
    } else {
        rotationX = atan2(-desired[1, 2], desired[2, 2])
        rotationZ = atan2(-desired[0, 1], desired[0, 0])
    }
    return ViewRotations(
        rotationX = rotationX * 180.0 / PI,
        rotationY = rotationY * 180.0 / PI,
        rotationZ = rotationZ * 180.0 / PI,
    )
}

/** View uses depth pixels / densityDpi as inches; Skia converts inches to 72-point units. */
fun androidCameraDistance(perspectivePx: Double, densityDpi: Double): Double =
    perspectivePx * densityDpi / 72.0

/** Computes CSS `translateZ rotateX rotateZ rotateY` and the separately projected ball. */
fun cardGeometry(
    angle: Double,
    lift: Double,
    direction: Double,
    width: Double,
    height: Double,
    density: Double,
    pop: Double,
): CardGeometry {
    val l = max(0.0, lift)
    val cssScale = width / REFERENCE_WIDTH
    val perspective = REFERENCE_PERSPECTIVE * cssScale
    val retreat = CARD_RETREAT * cssScale * l
    val rotationX = CARD_TILT_X * l
    val rotationZ = CARD_TILT_Z * l * direction

    // CSS applies the functions from right to left.
    val tilt = Matrix4.translation(-retreat) *
        Matrix4.rotationX(rotationX) * Matrix4.rotationZ(rotationZ)
    val matrix = tilt * Matrix4.rotationY(angle)

    val y0 = -height / 2.0 + HOLE_CENTER_DP * density
    val hole = tilt.transform(0.0, y0, 0.0)
    val p = max(-0.2, pop)
    val ballZ = max(-BALL_POP_RETREAT * cssScale * p, hole.z + BALL_LIFT_OFFSET * cssScale * l)
    val ballScale = perspective / (perspective - ballZ)

    return CardGeometry(
        matrix = matrix,
        ballX = width / 2.0 + hole.x * ballScale,
        ballY = height / 2.0 + hole.y * ballScale,
        ballScale = ballScale,
        perspective = perspective,
        retreatScale = perspective / (perspective + retreat),
    )
}

private const val CARD_TARGET_DELAY_SECONDS = 0.075
private const val MAX_FRAME_SECONDS = 0.034
private const val FRAME_SUBSTEPS = 4
private const val SIMULATION_STEP_MS = 4
private const val SIMULATION_STEP_SECONDS = 0.004
private const val REFERENCE_WIDTH = 412.0
private const val REFERENCE_PERSPECTIVE = 950.0
private const val HOLE_CENTER_DP = 30.0
private const val CARD_RETREAT = 90.0
private const val CARD_TILT_X = 12.0
private const val CARD_TILT_Z = 3.0
private const val BALL_POP_RETREAT = 70.0
private const val BALL_LIFT_OFFSET = 40.0
private const val EULER_GIMBAL_EPSILON = 1e-8
