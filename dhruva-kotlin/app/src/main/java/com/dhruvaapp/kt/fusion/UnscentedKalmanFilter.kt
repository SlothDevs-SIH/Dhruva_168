package com.dhruvaapp.kt.fusion

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Line-for-line Kotlin port of app/src/fusion/unscentedKalmanFilter.ts —
 * see that file's header comment (repo root) for the full history: the
 * 2026-09-07 covariance-collapse crash this replaced, why alpha=1 (not the
 * literature-default 1e-3), and why the 4th state `b` exists (the trained
 * speed model's own systematic bias, not a classical IMU bias — this
 * filter never does raw IMU mechanization).
 *
 * Fidelity notes for anyone diffing this against the TS source:
 * - Every method preserves the TS's exact order of operations, including
 *   places that look reorderable but aren't (see predict()'s comment on
 *   why f() must NOT clamp per-sigma-point velocity, and
 *   updateVelocityObservation()'s comment on why the zero-velocity gain
 *   suppression must apply to the covariance update too, not just state).
 * - `StateVec`/`Mat` map to DoubleArray / Array<DoubleArray> (N=4 always
 *   here, so no need for the TS's arbitrary-N generality this pass).
 */

data class FusionState(val x: Double, val y: Double, val v: Double, val b: Double)

data class FusionConfig(
    val processNoisePosition: Double = 0.05,
    val processNoiseVelocity: Double = 0.2,
    val processNoiseBias: Double = 0.001,
)

private const val N = 4
private const val ALPHA = 1.0
private const val BETA = 2.0
private const val KAPPA = 0.0
private const val LAMBDA = ALPHA * ALPHA * (N + KAPPA) - N // = 0
private val SPREAD = sqrt(N + LAMBDA) // = 2
private const val WM0 = LAMBDA / (N + LAMBDA) // = 0
private val WC0 = LAMBDA / (N + LAMBDA) + (1 - ALPHA * ALPHA + BETA) // = 2
private val WI = 1.0 / (2 * (N + LAMBDA)) // = 1/8

private typealias StateVec = DoubleArray
private typealias Mat = Array<DoubleArray>

private fun vecToState(v: StateVec): FusionState = FusionState(v[0], v[1], v[2], v[3])

/** Cholesky decomposition (Cholesky–Banachiewicz), NxN symmetric PSD ->
 * lower-triangular L with L·Lᵀ = P. Clamps near-zero/negative diagonal
 * terms to a tiny epsilon instead of producing NaN. */
private fun cholesky(p: Mat): Mat {
    val eps = 1e-9
    val n = p.size
    val l: Mat = Array(n) { DoubleArray(n) }
    for (i in 0 until n) {
        for (j in 0..i) {
            var s = 0.0
            for (k in 0 until j) {
                s += l[i][k] * l[j][k]
            }
            if (i == j) {
                l[i][j] = sqrt(max(p[i][i] - s, eps))
            } else {
                l[i][j] = (p[i][j] - s) / l[j][j]
            }
        }
    }
    return l
}

private fun sigmaPoints(mean: StateVec, p: Mat): Array<StateVec> {
    val l = cholesky(p)
    val points = ArrayList<StateVec>(2 * N + 1)
    points.add(mean)
    for (i in 0 until N) {
        val col = DoubleArray(N) { row -> l[row][i] }
        points.add(DoubleArray(N) { d -> mean[d] + SPREAD * col[d] })
    }
    for (i in 0 until N) {
        val col = DoubleArray(N) { row -> l[row][i] }
        points.add(DoubleArray(N) { d -> mean[d] - SPREAD * col[d] })
    }
    return points.toTypedArray()
}

private fun weightedMeanVec(points: Array<DoubleArray>, dim: Int): DoubleArray {
    val mean = DoubleArray(dim)
    for (i in points.indices) {
        val w = if (i == 0) WM0 else WI
        for (d in 0 until dim) {
            mean[d] += w * points[i][d]
        }
    }
    return mean
}

private fun weightedCovMat(points: Array<DoubleArray>, mean: DoubleArray, dim: Int): Mat {
    val cov: Mat = Array(dim) { DoubleArray(dim) }
    for (i in points.indices) {
        val w = if (i == 0) WC0 else WI
        val d = DoubleArray(dim) { k -> points[i][k] - mean[k] }
        for (a in 0 until dim) {
            for (b in 0 until dim) {
                cov[a][b] += w * d[a] * d[b]
            }
        }
    }
    return cov
}

private fun weightedCrossCov(
    xPoints: Array<StateVec>,
    xMean: DoubleArray,
    zPoints: Array<DoubleArray>,
    zMean: DoubleArray,
): Mat {
    val rows = xMean.size
    val cols = zMean.size
    val cross: Mat = Array(rows) { DoubleArray(cols) }
    for (i in xPoints.indices) {
        val w = if (i == 0) WC0 else WI
        val dx = DoubleArray(rows) { k -> xPoints[i][k] - xMean[k] }
        val dz = DoubleArray(cols) { k -> zPoints[i][k] - zMean[k] }
        for (a in 0 until rows) {
            for (b in 0 until cols) {
                cross[a][b] += w * dx[a] * dz[b]
            }
        }
    }
    return cross
}

private fun invert2x2(m: Mat): Mat {
    val det = m[0][0] * m[1][1] - m[0][1] * m[1][0]
    val safeDet = if (abs(det) < 1e-9) (if (det < 0) -1e-9 else 1e-9) else det
    return arrayOf(
        doubleArrayOf(m[1][1] / safeDet, -m[0][1] / safeDet),
        doubleArrayOf(-m[1][0] / safeDet, m[0][0] / safeDet),
    )
}

class UnscentedFusionFilter(config: FusionConfig = FusionConfig()) {
    private var state: StateVec = doubleArrayOf(0.0, 0.0, 0.0, 0.0)
    private var p: Mat = arrayOf(
        doubleArrayOf(10.0, 0.0, 0.0, 0.0),
        doubleArrayOf(0.0, 10.0, 0.0, 0.0),
        doubleArrayOf(0.0, 0.0, 5.0, 0.0),
        doubleArrayOf(0.0, 0.0, 0.0, 4.0),
    )
    private val config: FusionConfig = config

    private var lastGoodState: StateVec = state
    private var lastGoodP: Mat = p

    fun getState(): FusionState = vecToState(state)

    /** Filter's own uncertainty — sizes the UI's confidence circle.
     * Deliberately NOT clamped to a display range; see TS header for why a
     * capped number would misrepresent what the filter actually knows
     * after an extended GNSS outage. */
    fun getPositionUncertaintyMetres(): Double {
        val raw = sqrt(max(p[0][0], 0.0) + max(p[1][1], 0.0))
        return if (raw.isFinite()) raw else 0.0
    }

    /** Moves the position estimate only: speed, bias and covariance are kept.
     * For re-anchoring the local frame mid-drive and for weak corrections
     * toward network fixes — resetPosition() zeroes the speed, which made
     * the speed dip at every GPS loss. */
    fun setPosition(x: Double, y: Double) {
        if (!x.isFinite() || !y.isFinite()) return
        state = doubleArrayOf(x, y, state[2], state[3])
        lastGoodState = state
    }

    fun resetPosition(x: Double, y: Double) {
        // Bias is NOT reset — see TS header: resetPosition() fires on the
        // first GPS fix (establishing the origin), unrelated to whether an
        // earlier-this-session bias estimate is still good.
        state = doubleArrayOf(x, y, 0.0, state[3])
        p = arrayOf(
            doubleArrayOf(5.0, 0.0, 0.0, 0.0),
            doubleArrayOf(0.0, 5.0, 0.0, 0.0),
            doubleArrayOf(0.0, 0.0, 0.1, 0.0),
            doubleArrayOf(0.0, 0.0, 0.0, p[3][3]),
        )
        lastGoodState = state
        lastGoodP = p
    }

    /** Predict step — runs every tick regardless of GNSS availability.
     * headingRad is a compass bearing from OrientationFilter (0=North,
     * clockwise); dtSec is elapsed time since the previous predict() call.
     *
     * f() deliberately does NOT clamp per-sigma-point velocity — doing so
     * inside the process function introduces an asymmetric directional
     * bias after recombination (sigma points above a deadband always add
     * positive movement, never negative). Velocity is clamped
     * non-negative only after recombining the weighted mean, below. See
     * selfTest.ts scenario 5 / FusionSelfTestKt's port of it. */
    fun predict(headingRad: Double, dtSec: Double) {
        if (!headingRad.isFinite() || !dtSec.isFinite() || dtSec < 0) {
            return
        }

        val sinH = sin(headingRad)
        val cosH = cos(headingRad)
        fun f(s: StateVec): StateVec = doubleArrayOf(
            s[0] + s[2] * sinH * dtSec,
            s[1] + s[2] * cosH * dtSec,
            s[2],
            s[3], // bias: constant between ticks (random-walk via Q below)
        )

        val sigmas = sigmaPoints(state, p).map { f(it) }.toTypedArray()
        val mean = weightedMeanVec(sigmas, N)
        val cov = weightedCovMat(sigmas, mean, N)

        val q: Mat = arrayOf(
            doubleArrayOf(config.processNoisePosition * dtSec, 0.0, 0.0, 0.0),
            doubleArrayOf(0.0, config.processNoisePosition * dtSec, 0.0, 0.0),
            doubleArrayOf(0.0, 0.0, config.processNoiseVelocity * dtSec, 0.0),
            doubleArrayOf(0.0, 0.0, 0.0, config.processNoiseBias * dtSec),
        )
        val newVelocity = max(mean[2], 0.0)
        state = doubleArrayOf(mean[0], mean[1], newVelocity, mean[3])
        p = Array(N) { a -> DoubleArray(N) { b -> cov[a][b] + q[a][b] } }
        guardAgainstNonFinite()
    }

    /** Unbiased velocity observation — GPS displacement/Doppler speed, or a
     * confirmed-zero ZUPT reading. h(state) = v (index 2 only). */
    fun updateVelocityObservation(measuredV: Double, measurementNoise: Double) {
        if (!measuredV.isFinite() || !measurementNoise.isFinite() || measurementNoise <= 0) {
            return
        }
        val sigmas = sigmaPoints(state, p)
        val z = sigmas.map { doubleArrayOf(it[2]) }.toTypedArray() // h(s) = v
        val zMean = weightedMeanVec(z, 1)
        val pzz = weightedCovMat(z, zMean, 1)[0][0] + measurementNoise
        val pxz = weightedCrossCov(sigmas, state, z, zMean) // Nx1

        val k = DoubleArray(N) { i -> pxz[i][0] / pzz }
        val innovation = measuredV - zMean[0]

        // Confirmed-zero snaps straight to 0 rather than leaving a small
        // Kalman-blend residual; otherwise clamp non-negative (a negative
        // fused v is a blend artifact, not a valid result here).
        val finalV = if (measuredV == 0.0) 0.0 else max(state[2] + k[2] * innovation, 0.0)

        // A confirmed-zero reading carries no information about x/y/b —
        // suppress the gain for those indices in BOTH the state update and
        // the covariance update (subtracting K·Pzz·Kᵀ for an update that
        // was never applied would be unearned confidence — the same class
        // of bug the TS header identifies as the 2026-09-07 crash's root
        // cause, here at 10Hz for the full duration of every stop).
        val suppressCorrection = measuredV == 0.0
        val effectiveK = doubleArrayOf(
            if (suppressCorrection) 0.0 else k[0],
            if (suppressCorrection) 0.0 else k[1],
            k[2],
            if (suppressCorrection) 0.0 else k[3],
        )
        val newState = DoubleArray(N) { i -> state[i] + effectiveK[i] * innovation }
        newState[2] = finalV
        val newP = Array(N) { a -> DoubleArray(N) { b -> p[a][b] - effectiveK[a] * pzz * effectiveK[b] } }

        state = newState
        p = newP
        guardAgainstNonFinite()
    }

    /** Biased velocity observation — the trained speed model's raw output.
     * h(state) = v + b. Never called with a zero/stationary reading (that
     * path stays on updateVelocityObservation(0, ...), which is unbiased
     * by definition). See TS header for the GNSS-live-vs-lost attribution
     * argument (calibration vs de-biasing). */
    fun updateModelVelocityObservation(measuredModelV: Double, measurementNoise: Double) {
        if (!measuredModelV.isFinite() || !measurementNoise.isFinite() || measurementNoise <= 0) {
            return
        }
        val sigmas = sigmaPoints(state, p)
        val z = sigmas.map { doubleArrayOf(it[2] + it[3]) }.toTypedArray() // h(s) = v + b
        val zMean = weightedMeanVec(z, 1)
        val pzz = weightedCovMat(z, zMean, 1)[0][0] + measurementNoise
        val pxz = weightedCrossCov(sigmas, state, z, zMean) // Nx1

        val k = DoubleArray(N) { i -> pxz[i][0] / pzz }
        val innovation = measuredModelV - zMean[0]

        val newState = DoubleArray(N) { i -> state[i] + k[i] * innovation }
        newState[2] = max(newState[2], 0.0)
        val newP = Array(N) { a -> DoubleArray(N) { b -> p[a][b] - k[a] * pzz * k[b] } }

        state = newState
        p = newP
        guardAgainstNonFinite()
    }

    /** GNSS position correction — the ONLY entry point for GNSS position.
     * Joint 2D measurement update via proper matrix inversion (not the
     * decoupled scalar-gain approximation the pre-UKF filter used, which
     * was the actual root cause of the 2026-09-07 crash — see TS header). */
    fun updateGpsPosition(measuredX: Double, measuredY: Double, measurementNoise: Double) {
        if (!measuredX.isFinite() || !measuredY.isFinite() || !measurementNoise.isFinite() || measurementNoise <= 0) {
            return
        }
        val sigmas = sigmaPoints(state, p)
        val z = sigmas.map { doubleArrayOf(it[0], it[1]) }.toTypedArray() // h(s) = [x, y]
        val zMean = weightedMeanVec(z, 2)
        val pzzRaw = weightedCovMat(z, zMean, 2)
        val pzz = arrayOf(
            doubleArrayOf(pzzRaw[0][0] + measurementNoise, pzzRaw[0][1]),
            doubleArrayOf(pzzRaw[1][0], pzzRaw[1][1] + measurementNoise),
        )
        val pxz = weightedCrossCov(sigmas, state, z, zMean) // Nx2
        val pzzInv = invert2x2(pzz)

        // K = Pxz * PzzInv, Nx2
        val k = Array(N) { i ->
            doubleArrayOf(
                pxz[i][0] * pzzInv[0][0] + pxz[i][1] * pzzInv[1][0],
                pxz[i][0] * pzzInv[0][1] + pxz[i][1] * pzzInv[1][1],
            )
        }

        val innovation = doubleArrayOf(measuredX - zMean[0], measuredY - zMean[1])
        // Only x/y get the K-driven correction — v just clamped, b
        // untouched; position has no direct informational content about
        // the model's velocity bias.
        val newState = state.copyOf()
        newState[0] = state[0] + k[0][0] * innovation[0] + k[0][1] * innovation[1]
        newState[1] = state[1] + k[1][0] * innovation[0] + k[1][1] * innovation[1]
        newState[2] = max(state[2], 0.0)

        // P -= K * Pzz * Kᵀ
        val kPzz = Array(N) { i ->
            doubleArrayOf(
                k[i][0] * pzz[0][0] + k[i][1] * pzz[1][0],
                k[i][0] * pzz[0][1] + k[i][1] * pzz[1][1],
            )
        }
        val newP = Array(N) { a -> DoubleArray(N) { b -> p[a][b] - (kPzz[a][0] * k[b][0] + kPzz[a][1] * k[b][1]) } }

        state = newState
        p = newP
        // Hard covariance floor: P never collapses below these values, so
        // GPS corrections always retain full corrective gain (satisfies
        // selfTest scenario 4) without needing continuous noise inflation.
        p[0][0] = max(p[0][0], 7.0)
        p[1][1] = max(p[1][1], 7.0)
        p[2][2] = max(p[2][2], 0.02)
        guardAgainstNonFinite()
    }

    /** Rolls back to the last known-good state/covariance if the
     * sigma-point machinery (Cholesky, matrix inverses) ever produces a
     * non-finite value — one bad tick shouldn't poison the filter forever
     * (this is exactly the failure mode that crashed the app via an
     * out-of-range latitude; see TS header). */
    private fun guardAgainstNonFinite() {
        val stateOk = state.all { it.isFinite() }
        val pOk = p.all { row -> row.all { it.isFinite() } }
        if (stateOk && pOk) {
            lastGoodState = state
            lastGoodP = p
        } else {
            state = lastGoodState
            p = lastGoodP
        }
    }
}
