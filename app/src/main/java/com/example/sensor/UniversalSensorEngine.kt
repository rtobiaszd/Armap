package com.example.sensor

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class UniversalSensorPose(
    val x: Float = 0f,
    val y: Float = DEFAULT_CAMERA_HEIGHT_METERS,
    val z: Float = 0f,
    val yawDegrees: Float = 0f,       // 0..360 compass heading
    val pitchDegrees: Float = 0f,     // negative = looking down, positive = looking up
    val rollDegrees: Float = 0f,
    val angularVelocityRadPerSec: Float = 0f,
    val stepCount: Int = 0,
    val ambientLux: Float? = null,
    val ambientIntensity: Float = 1.0f,
    val hasOrientationSensor: Boolean = false,
    val hasGyroscopeSensor: Boolean = false,
    val hasStepSensor: Boolean = false,
    val hasLightSensor: Boolean = false,
) {
    companion object {
        const val DEFAULT_CAMERA_HEIGHT_METERS = 1.35f
    }
}

/**
 * Pure Android IMU + Gyroscope + Light + Dead-Reckoning Step Tracker.
 * Uses only real hardware sensors:
 * - TYPE_ROTATION_VECTOR (or GAME_ROTATION_VECTOR / ACCEL+MAG fallback) for 3D heading & tilt
 * - TYPE_GYROSCOPE for real-time angular velocity (motion-blur frame rejection)
 * - TYPE_LINEAR_ACCELERATION (or high-pass ACCELEROMETER) for real step detection & trajectory
 * - TYPE_LIGHT for real ambient lux intensity
 */
class UniversalSensorEngine(context: Context) : SensorEventListener {

    private val appContext = context.applicationContext
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)

    private val rotationSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val gyroSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val magSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
    private val linearAccelSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
    private val lightSensor = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)

    private val _pose = MutableStateFlow(
        UniversalSensorPose(
            hasOrientationSensor = rotationSensor != null || (accelSensor != null && magSensor != null),
            hasGyroscopeSensor = gyroSensor != null,
            hasStepSensor = linearAccelSensor != null || accelSensor != null,
            hasLightSensor = lightSensor != null,
        ),
    )
    val pose: StateFlow<UniversalSensorPose> = _pose.asStateFlow()

    private val rotMatrix = FloatArray(9)
    private val remappedMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private val lastAccel = FloatArray(3)
    private val lastMag = FloatArray(3)
    private var hasAccel = false
    private var hasMag = false

    // Step dead-reckoning state
    private var gravityFiltered = FloatArray(3)
    private var posX = 0f
    private var posZ = 0f
    private var stepCount = 0
    private var lastStepMs = 0L
    private var zeroYawOffsetRad: Float? = null

    private var currentYawRad = 0f
    private var currentPitchRad = 0f
    private var currentRollRad = 0f
    private var prevYawRad = 0f
    private var prevPitchRad = 0f
    private var prevOrientationMs = 0L
    private var currentAngularVelRadS = 0f
    private var lastGyroUpdateMs = 0L
    private var currentLux: Float? = null

    private var isStarted = false

    fun start() {
        if (isStarted) return
        val sm = sensorManager ?: return
        isStarted = true

        rotationSensor?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        } ?: run {
            accelSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            magSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        }

        gyroSensor?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }

        linearAccelSensor?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        } ?: run {
            if (rotationSensor != null) {
                accelSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
            }
        }

        lightSensor?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL)
        }
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        sensorManager?.unregisterListener(this)
    }

    fun resetOrigin() {
        posX = 0f
        posZ = 0f
        stepCount = 0
        lastStepMs = 0L
        zeroYawOffsetRad = null
        prevOrientationMs = 0L
        currentAngularVelRadS = 0f
        lastGyroUpdateMs = 0L
        emitPose()
    }

    /**
     * Advances the world trajectory along the current IMU compass heading using real
     * radial displacement when confirmed.
     */
    fun applyVisualMotionDelta(forwardMeters: Float) {
        if (!isStarted || forwardMeters <= 0.04f || forwardMeters > 0.65f) return
        val now = SystemClock.uptimeMillis()
        if (now - lastStepMs < 260L) return
        lastStepMs = now
        posX += sin(currentYawRad) * forwardMeters
        posZ -= cos(currentYawRad) * forwardMeters
        emitPose()
    }

    override fun onSensorChanged(event: SensorEvent) {
        when (event.sensor.type) {
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GAME_ROTATION_VECTOR,
            -> {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                updateAnglesFromMatrix(rotMatrix)
                emitPose()
            }

            Sensor.TYPE_GYROSCOPE -> {
                val wx = event.values[0]
                val wy = event.values[1]
                val wz = event.values[2]
                val mag = sqrt(wx * wx + wy * wy + wz * wz)
                // Smooth spikes slightly with fast EMA so instantaneous jitter settles cleanly
                currentAngularVelRadS = currentAngularVelRadS * 0.25f + mag * 0.75f
                lastGyroUpdateMs = SystemClock.uptimeMillis()
            }

            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(event.values, 0, lastMag, 0, 3)
                hasMag = true
                if (rotationSensor == null && hasAccel) {
                    if (SensorManager.getRotationMatrix(rotMatrix, null, lastAccel, lastMag)) {
                        updateAnglesFromMatrix(rotMatrix)
                        emitPose()
                    }
                }
            }

            Sensor.TYPE_LINEAR_ACCELERATION -> {
                detectStepFromLinearAccel(event.values[0], event.values[1], event.values[2])
            }

            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(event.values, 0, lastAccel, 0, 3)
                hasAccel = true
                if (rotationSensor == null && hasMag) {
                    if (SensorManager.getRotationMatrix(rotMatrix, null, lastAccel, lastMag)) {
                        updateAnglesFromMatrix(rotMatrix)
                    }
                }
                if (linearAccelSensor == null) {
                    val alpha = 0.8f
                    gravityFiltered[0] = alpha * gravityFiltered[0] + (1 - alpha) * event.values[0]
                    gravityFiltered[1] = alpha * gravityFiltered[1] + (1 - alpha) * event.values[1]
                    gravityFiltered[2] = alpha * gravityFiltered[2] + (1 - alpha) * event.values[2]
                    detectStepFromLinearAccel(
                        event.values[0] - gravityFiltered[0],
                        event.values[1] - gravityFiltered[1],
                        event.values[2] - gravityFiltered[2],
                    )
                }
            }

            Sensor.TYPE_LIGHT -> {
                currentLux = event.values[0].coerceAtLeast(0f)
                emitPose()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun updateAnglesFromMatrix(matrix: FloatArray) {
        val displayRotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        val ok = when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_Z, SensorManager.AXIS_MINUS_X, remappedMatrix)
            Surface.ROTATION_270 -> SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_MINUS_Z, SensorManager.AXIS_X, remappedMatrix)
            Surface.ROTATION_180 -> SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_MINUS_X, SensorManager.AXIS_MINUS_Z, remappedMatrix)
            else -> SensorManager.remapCoordinateSystem(matrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remappedMatrix)
        }
        val useMatrix = if (ok) remappedMatrix else matrix
        SensorManager.getOrientation(useMatrix, orientationAngles)

        val rawYaw = orientationAngles[0]
        if (zeroYawOffsetRad == null) {
            zeroYawOffsetRad = rawYaw
        }
        currentYawRad = rawYaw - (zeroYawOffsetRad ?: 0f)
        currentPitchRad = -orientationAngles[1]
        currentRollRad = orientationAngles[2]

        // Fallback angular velocity estimation if hardware gyroscope is absent or stale
        val now = SystemClock.uptimeMillis()
        if (gyroSensor == null || now - lastGyroUpdateMs > 250L) {
            if (prevOrientationMs > 0L) {
                val dt = ((now - prevOrientationMs).coerceAtLeast(10L)) / 1000f
                var dYaw = abs(currentYawRad - prevYawRad)
                if (dYaw > Math.PI) dYaw = (2.0 * Math.PI - dYaw).toFloat()
                val dPitch = abs(currentPitchRad - prevPitchRad)
                val estVel = sqrt(dYaw * dYaw + dPitch * dPitch) / dt
                currentAngularVelRadS = currentAngularVelRadS * 0.35f + estVel * 0.65f
            }
            prevYawRad = currentYawRad
            prevPitchRad = currentPitchRad
            prevOrientationMs = now
        }
    }

    private fun detectStepFromLinearAccel(ax: Float, ay: Float, az: Float) {
        val mag = sqrt(ax * ax + ay * ay + az * az)
        val now = SystemClock.uptimeMillis()
        if (mag >= STEP_ACCEL_THRESHOLD && (now - lastStepMs) >= STEP_COOLDOWN_MS) {
            lastStepMs = now
            stepCount += 1
            posX += sin(currentYawRad) * DEFAULT_STEP_METERS
            posZ -= cos(currentYawRad) * DEFAULT_STEP_METERS
            emitPose()
        }
    }

    private fun emitPose() {
        var yawDeg = Math.toDegrees(currentYawRad.toDouble()).toFloat() % 360f
        if (yawDeg < 0f) yawDeg += 360f
        val pitchDeg = Math.toDegrees(currentPitchRad.toDouble()).toFloat().coerceIn(-89f, 89f)
        val rollDeg = Math.toDegrees(currentRollRad.toDouble()).toFloat()
        val lux = currentLux
        val ambientIntensity = if (lux != null) {
            (lux / 350f).coerceIn(0.35f, 1.75f)
        } else 1.0f

        _pose.value = UniversalSensorPose(
            x = round2(posX),
            y = UniversalSensorPose.DEFAULT_CAMERA_HEIGHT_METERS,
            z = round2(posZ),
            yawDegrees = round2(yawDeg),
            pitchDegrees = round2(pitchDeg),
            rollDegrees = round2(rollDeg),
            angularVelocityRadPerSec = round2(currentAngularVelRadS),
            stepCount = stepCount,
            ambientLux = lux?.let { round1(it) },
            ambientIntensity = ambientIntensity,
            hasOrientationSensor = rotationSensor != null || (accelSensor != null && magSensor != null),
            hasGyroscopeSensor = gyroSensor != null,
            hasStepSensor = linearAccelSensor != null || accelSensor != null,
            hasLightSensor = lightSensor != null,
        )
    }

    companion object {
        const val STEP_ACCEL_THRESHOLD = 1.08f
        const val STEP_COOLDOWN_MS = 380L
        const val DEFAULT_STEP_METERS = 0.56f

        private fun round2(v: Float): Float = (v * 100f).roundToInt() / 100f
        private fun round1(v: Float): Float = (v * 10f).roundToInt() / 10f
    }
}
