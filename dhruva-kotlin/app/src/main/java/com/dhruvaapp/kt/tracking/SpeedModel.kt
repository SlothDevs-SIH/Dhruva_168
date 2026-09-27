package com.dhruvaapp.kt.tracking

import android.content.Context
import android.util.Log
import com.dhruvaapp.kt.fusion.computeIsStationary
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.nnapi.NnApiDelegate
import java.io.FileInputStream
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/**
 * Kotlin port of app/src/fusion/speedModel.ts's window-management and
 * inference logic, using the native TFLite Interpreter API directly.
 *
 * Two deliberate simplifications vs. the TS source, both because the
 * problem they solved doesn't exist in a pure native app:
 * - No base64-embedded-model workaround: that existed because RN's
 *   release-build asset resolution couldn't hand react-native-fast-tflite
 *   a loadable URI for a non-image bundled asset. A native app loads
 *   straight from assets/speed_model.tflite via AssetManager, in both
 *   debug and release, with no such path to break.
 * - Hardware-delegate attempt (NNAPI, then GPU, then plain CPU) IS new
 *   here and not in the TS source — this is "real advantage #2" from the
 *   RN-vs-Kotlin decision (the RN wrapper's delegate support was unclear;
 *   the native TFLite API supports this directly). Logs which path was
 *   actually taken so any acceleration claim is honest, not assumed.
 *
 * INPUT CHANNEL ORDER — must exactly match ml/schema.py's
 * SPEED_MODEL_INPUT_COLUMNS (the model was trained on this column order):
 *   accel_x, accel_y, accel_z, gravity_x, gravity_y, gravity_z,
 *   gyro_1, gyro_2, gyro_3
 * gyro_1/2/3 <-> Android TYPE_GYROSCOPE x/y/z, fed in raw axis order.
 * UNVERIFIED CARRIED-FORWARD ASSUMPTION (same as the TS source): whether
 * the training data's "Yaw/Pitch/Roll" gyro column labels are a true
 * world-frame decomposition or just an alternate name for raw device x/y/z
 * axes is unconfirmed — this code assumes raw device axes feed directly
 * into those column positions, same as speedModel.ts already assumed.
 */

// 10 s @ 10 Hz. Must match the deployed assets/speed_model.tflite input
// shape (ml/train_speed_model.py --window-size). Chosen 2026-09-27 over 2 s
// by ml/drift_benchmark.py on the held-out test split: median drift 24.6%
// (2 s, 3 training runs) vs 23.8% (10 s, 3 runs).
const val SPEED_MODEL_WINDOW_SIZE = 100
private const val N_CHANNELS = 9
private const val MODEL_ASSET_NAME = "speed_model.tflite"
private const val TAG = "SpeedModel"

data class SpeedModelSample(
    val accelX: Double, val accelY: Double, val accelZ: Double,
    val gravX: Double, val gravY: Double, val gravZ: Double,
    val gyroX: Double, val gyroY: Double, val gyroZ: Double,
)

private fun isFiniteSample(s: SpeedModelSample): Boolean =
    s.accelX.isFinite() && s.accelY.isFinite() && s.accelZ.isFinite() &&
        s.gravX.isFinite() && s.gravY.isFinite() && s.gravZ.isFinite() &&
        s.gyroX.isFinite() && s.gyroY.isFinite() && s.gyroZ.isFinite()

private fun loadModelFile(context: Context): MappedByteBuffer {
    val assetFd = context.assets.openFd(MODEL_ASSET_NAME)
    FileInputStream(assetFd.fileDescriptor).use { input ->
        val channel = input.channel
        return channel.map(FileChannel.MapMode.READ_ONLY, assetFd.startOffset, assetFd.declaredLength)
    }
}

/** Tries NNAPI, then GPU, then falls back to plain CPU — catches and logs
 * rather than crashing if a delegate isn't actually usable on this device. */
private fun createInterpreter(context: Context): Interpreter {
    val modelBuffer = loadModelFile(context)

    try {
        val options = Interpreter.Options().addDelegate(NnApiDelegate())
        val interpreter = Interpreter(modelBuffer, options)
        Log.i(TAG, "Loaded speed model with NNAPI delegate (hardware-accelerated)")
        return interpreter
    } catch (e: Exception) {
        Log.w(TAG, "NNAPI delegate unavailable (${e.message}), trying GPU delegate")
    }

    try {
        val compatList = CompatibilityList()
        if (compatList.isDelegateSupportedOnThisDevice) {
            val options = Interpreter.Options().addDelegate(GpuDelegate())
            val interpreter = Interpreter(modelBuffer, options)
            Log.i(TAG, "Loaded speed model with GPU delegate (hardware-accelerated)")
            return interpreter
        }
    } catch (e: Exception) {
        Log.w(TAG, "GPU delegate unavailable (${e.message}), falling back to CPU")
    }

    Log.i(TAG, "Loaded speed model on plain CPU interpreter (no hardware delegate)")
    return Interpreter(modelBuffer)
}

/**
 * Maintains a rolling window of the last SPEED_MODEL_WINDOW_SIZE sensor
 * samples and runs the trained model over it on demand — called every
 * tick from TrackingService's 10Hz loop for a fresh (heavily overlapping)
 * estimate, matching what the RN app's App.tsx tick loop did.
 */
class SpeedModel(context: Context) {
    private val interpreter: Interpreter = createInterpreter(context.applicationContext)
    private val rows = ArrayDeque<DoubleArray>()
    private var lastGoodVelocityMs = 0.0

    // rows (a plain ArrayDeque) is not thread-safe by itself — @Synchronized
    // on every accessor is cheap defense-in-depth against ever calling this
    // from more than one coroutine again (see the onStartCommand
    // idempotency-guard fix in TrackingService for the real bug this
    // class of issue already caused once: a torn read producing a
    // null-array crash in computeIsStationary).
    @Synchronized
    fun pushSample(sample: SpeedModelSample) {
        if (!isFiniteSample(sample)) {
            return // drop a corrupted sensor read rather than poison the window
        }
        rows.addLast(
            doubleArrayOf(
                sample.accelX, sample.accelY, sample.accelZ,
                sample.gravX, sample.gravY, sample.gravZ,
                sample.gyroX, sample.gyroY, sample.gyroZ,
            ),
        )
        if (rows.size > SPEED_MODEL_WINDOW_SIZE) {
            rows.removeFirst()
        }
    }

    @Synchronized
    fun isReady(): Boolean = rows.size >= SPEED_MODEL_WINDOW_SIZE

    /** Zero-velocity update gate — see SpeedModelGate.kt for why this exists. */
    @Synchronized
    fun isLikelyStationary(): Boolean = computeIsStationary(rows.toList())

    /**
     * Runs inference over the current window and returns predicted
     * velocity in m/s (converted from the model's trained km/h output),
     * or null if the window isn't full yet. Falls back to the last known
     * good value if the model ever produces a non-finite output.
     */
    @Synchronized
    fun predictVelocityMs(): Double? {
        if (!isReady()) {
            return null
        }

        if (isLikelyStationary()) {
            lastGoodVelocityMs = 0.0
            return 0.0 // skips running the model entirely
        }

        val input = Array(1) { Array(SPEED_MODEL_WINDOW_SIZE) { FloatArray(N_CHANNELS) } }
        rows.forEachIndexed { t, row ->
            for (c in 0 until N_CHANNELS) {
                input[0][t][c] = row[c].toFloat()
            }
        }

        val output = Array(1) { FloatArray(1) }
        interpreter.run(input, output)
        val predictedKmh = output[0][0]

        if (!predictedKmh.isFinite()) {
            return lastGoodVelocityMs
        }
        val velocityMs = predictedKmh / 3.6
        lastGoodVelocityMs = velocityMs.toDouble()
        return lastGoodVelocityMs
    }

    fun close() {
        interpreter.close()
    }
}
