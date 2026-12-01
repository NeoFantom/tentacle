package dev.tentacle.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CardFlipTest {
    @Test
    fun `spring uses prototype coefficients and integration order`() {
        val spring = Spring(0.70, 0.86)
        spring.target = -180.0

        assertEquals(80.568, spring.k, 0.001)
        assertEquals(15.439, spring.c, 0.001)
        spring.step(0.004)
        assertEquals(-0.232036, spring.x, 0.000001)
        assertEquals(-58.009103, spring.v, 0.000001)
    }

    @Test
    fun `card waits 75 ms while lift and ball lead`() {
        val state = CardFlipState()
        state.flip()
        state.tick(0.074)

        assertEquals(0.0, state.card.x)
        assertTrue(state.hasPendingCardTarget)
        assertTrue(state.lift.x > 0.0)
        assertTrue(state.ball.x > 0.0)

        state.tick(0.002)
        assertTrue(state.card.x < 0.0)
        assertFalse(state.hasPendingCardTarget)
    }

    @Test
    fun `mid-flight tap retargets immediately and keeps velocity`() {
        val state = CardFlipState()
        state.flip()
        repeat(10) { state.advanceFrame(0.016) }
        val velocity = state.card.v

        state.flip()

        assertEquals(0.0, state.card.target)
        assertEquals(velocity, state.card.v)
        assertFalse(state.hasPendingCardTarget)
        assertEquals(1.0, state.direction)
        assertFalse(state.targetConsole)
    }

    @Test
    fun `display frames cap time and use four substeps`() {
        val capped = CardFlipState().apply { flip(); advanceFrame(1.0) }
        val reference = CardFlipState().apply { flip(); advanceFrame(0.034) }

        assertEquals(reference.pose, capped.pose)
    }

    @Test
    fun `state eventually reaches rest`() {
        val state = CardFlipState()
        assertTrue(state.isAtRest())
        state.flip()
        assertFalse(state.isAtRest())

        repeat(250) { state.advanceFrame(0.016) }

        assertTrue(state.isAtRest())
        assertFalse(state.running)
        assertEquals(-180.0, state.card.target)
        assertEquals(180.0, state.ball.target)
    }

    @Test
    fun `simulated poses match the approved prototype`() {
        val expected = listOf(
            0 to FlipPose(0.0, 0.0, 0.0, 0.0),
            72 to FlipPose(0.0, 0.477998, 47.069173, 0.658405),
            90 to FlipPose(-3.197202, 0.630091, 68.603404, 0.861230),
            160 to FlipPose(-37.676311, 0.950145, 139.931361, 1.129865),
            240 to FlipPose(-89.015155, 1.031426, 192.229654, 0.198105),
            320 to FlipPose(-129.573148, 0.804012, 205.746818, -0.197721),
            1500 to FlipPose(-179.997754, -0.000000032, 180.001770, 0.000000847),
        )

        expected.forEach { (ms, pose) ->
            assertPose(pose, simAt(ms), 0.000002, "at ${ms}ms")
        }
    }

    @Test
    fun `back simulation returns along the opposite direction`() {
        assertPose(
            FlipPose(-142.323689, 0.950145, 40.068639, 1.129865),
            simAt(160, back = true),
            0.000002,
        )
        val settled = simAt(1500, back = true)
        assertEquals(0.0, settled.card, 0.003)
        assertEquals(0.0, settled.ball, 0.003)
    }

    @Test
    fun `geometry applies CSS transforms right to left and tilts the top away`() {
        val geometry = cardGeometry(90.0, 1.0, 0.0, 412.0, 860.0, 1.0, 1.0)
        val rightEdge = geometry.matrix.transform(100.0, 0.0, 0.0)
        val top = geometry.matrix.transform(0.0, -400.0, 0.0)

        assertEquals(0.0, rightEdge.x, 0.000001)
        assertEquals(20.791169, rightEdge.y, 0.000001)
        assertEquals(-187.814760, rightEdge.z, 0.000001)
        assertTrue(top.z < -90.0, "positive rotateX must move the top away")
        assertEquals(950.0, geometry.perspective)
        assertEquals(950.0 / 1040.0, geometry.retreatScale, 0.000001)
    }

    @Test
    fun `converted View angles reproduce CSS in the actual Android property order`() {
        val cases = listOf(
            Triple(-89.015155, 1.031426, -1.0),
            Triple(90.0, 0.0, -1.0),
            Triple(-90.0, 0.0, 1.0),
            Triple(90.0, 1.0, -1.0),
            Triple(-90.0, 1.0, 1.0),
            Triple(180.0, 0.0, -1.0),
            Triple(-180.0, 1.0, 1.0),
        )

        cases.forEach { (angle, lift, direction) ->
            val rotations = androidViewRotations(angle, lift, direction)
            val css = Matrix4.rotationX(12.0 * lift) *
                Matrix4.rotationZ(3.0 * lift * direction) * Matrix4.rotationY(angle)
            val view = Matrix4.rotationX(rotations.rotationX) *
                Matrix4.rotationY(rotations.rotationY) * Matrix4.rotationZ(rotations.rotationZ)

            listOf(-206.0 to -430.0, 206.0 to -430.0, -206.0 to 430.0, 206.0 to 430.0).forEach { (x, y) ->
                val expected = css.transform(x, y, 0.0)
                val actual = view.transform(x, y, 0.0)
                assertEquals(expected.x, actual.x, 0.000001, "x at angle=$angle lift=$lift")
                assertEquals(expected.y, actual.y, 0.000001, "y at angle=$angle lift=$lift")
                assertEquals(expected.z, actual.z, 0.000001, "z at angle=$angle lift=$lift")
            }
        }
    }

    @Test
    fun `View scale rotation and camera units reproduce the projected CSS card`() {
        listOf(1.0, 2.0, 3.0).forEach { density ->
            listOf(90, 160, 240, 320).forEach { ms ->
                val pose = simAt(ms)
                val geometry = cardGeometry(pose.card, pose.lift, -1.0,
                    412.0 * density, 860.0 * density, density, pose.pop)
                val angles = androidViewRotations(pose.card, pose.lift, -1.0)
                val nativeRotation = Matrix4.rotationX(angles.rotationX) *
                    Matrix4.rotationY(angles.rotationY) * Matrix4.rotationZ(angles.rotationZ)
                val viewDistance = androidCameraDistance(geometry.perspective, 160.0 * density)
                val effectiveCamera = viewDistance / (160.0 * density) * 72.0
                val scale = geometry.retreatScale
                listOf(-206.0 to -430.0, 206.0 to -430.0, -206.0 to 430.0, 206.0 to 430.0).forEach { (x, y) ->
                    val css = geometry.matrix.transform(x * density, y * density, 0.0)
                    val native = nativeRotation.transform(x * density * scale, y * density * scale, 0.0)
                    val cssProjection = geometry.perspective / (geometry.perspective - css.z)
                    val nativeProjection = effectiveCamera / (effectiveCamera - native.z)
                    assertEquals(css.x * cssProjection, native.x * nativeProjection, 0.000001)
                    assertEquals(css.y * cssProjection, native.y * nativeProjection, 0.000001)
                }
            }
        }
    }

    @Test
    fun `ball follows the hole projection while remaining in front of card`() {
        val rest = cardGeometry(0.0, 0.0, -1.0, 412.0, 860.0, 1.0, 0.0)
        val lifted = cardGeometry(-90.0, 1.0, -1.0, 412.0, 860.0, 1.0, 1.0)

        assertEquals(206.0, rest.ballX)
        assertEquals(30.0, rest.ballY)
        assertEquals(1.0, rest.ballScale)
        assertTrue(lifted.ballScale > lifted.retreatScale)
        assertTrue(lifted.ballScale < 1.0)
        assertTrue(lifted.ballX < rest.ballX)
        assertTrue(lifted.ballY > rest.ballY)
    }

    private fun assertPose(expected: FlipPose, actual: FlipPose, tolerance: Double, message: String? = null) {
        assertEquals(expected.card, actual.card, tolerance, message)
        assertEquals(expected.lift, actual.lift, tolerance, message)
        assertEquals(expected.ball, actual.ball, tolerance, message)
        assertEquals(expected.pop, actual.pop, tolerance, message)
    }
}
