package com.dhruvaapp.kt.navigation

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Hidden Markov Model map matching (Newson & Krumm, "Hidden Markov Map
 * Matching Through Noise and Sparseness", ACM SIGSPATIAL 2009) — the
 * textbook-correct replacement for the nearest-point-on-segment snapping
 * `snapToNearestRoad()`/`snapToRoute()` used before this. Those pick the
 * single closest road point independently at every tick, with no memory
 * of the previous match — a real accuracy problem exactly where it
 * matters most: parallel service roads, flyovers over surface streets,
 * and dense urban grids, where "nearest point right now" flips between
 * unrelated roads on ordinary GPS jitter. HMM map matching fixes this by
 * finding the most likely *sequence* of road positions, not the most
 * likely individual snap — the same distinction DHRUVA_MASTER_KOTLIN.md's
 * Known Gaps list (§10 item 10) and Prior Art section (§7.4) describe.
 *
 * ## What this implements, and what it deliberately doesn't
 *
 * A full offline Newson-Krumm implementation runs Viterbi with
 * backpointers over an entire trip's fixes against a real routable road
 * graph (transition cost = shortest-path *road-network* distance between
 * candidate points, via Dijkstra/A* over OSM way topology), then
 * backtraces the single best path once the whole sequence is known.
 * That's the right design for post-hoc trip analysis. It is not the
 * right design for this app: DHRUVA needs a live position on screen at
 * 10Hz, and there's no local routable graph to path-search over — this
 * app queries the already-rendered vector-tile road geometry
 * (MainActivity's queryRenderedFeatures loop), which gives real road
 * *shapes* but not a connected graph with edge costs.
 *
 * What's implemented here is genuine HMM map matching, scoped for
 * online/streaming use — the same reduction production turn-by-turn
 * systems make when they can't afford full-trip backtracking latency:
 * - Real Gaussian emission probabilities from perpendicular
 *   observation-to-candidate distance (GPS noise model).
 * - Real transition probabilities penalizing candidate-to-candidate
 *   jumps that are implausible given how far the vehicle could actually
 *   have moved (straight-line distance as the plausibility proxy,
 *   instead of road-network path distance, since there's no local graph
 *   to path-search — the same tradeoff DHRUVA_MASTER_KOTLIN.md's Gap 2
 *   documented as the cost of not having a server-side routing engine).
 * - Real Viterbi recursion (δ_t(j) = max_i[δ_{t-1}(i)·a_ij]·b_j(o_t)),
 *   run in log-space for numerical stability.
 * - Single-step propagation (the current tick's most likely state,
 *   carrying forward the full previous candidate distribution for the
 *   next transition) rather than a fixed-lag backpointer trellis — this
 *   is the standard "online Viterbi" / forward-algorithm reduction used
 *   when a result is needed before the sequence ends, at the cost of
 *   never revising a past tick's match once a later observation makes a
 *   different history look more likely in hindsight (full offline
 *   Viterbi could; this can't, by design, since it must commit to a
 *   displayable position every tick).
 */

data class MapMatchCandidate(val point: LatLon, val roadLineIndex: Int, val perpDistanceM: Double)

/** Perpendicular projection of `observation` onto every segment of
 * `line`, returning the closest point on the line and its distance —
 * null if the line has fewer than 2 points. */
private fun nearestPointOnLine(observation: LatLon, line: List<Pair<Double, Double>>): Pair<LatLon, Double>? {
    if (line.size < 2) return null
    val origin = observation
    val p = toLocalXY(observation.lat, observation.lon, origin.lat, origin.lon)

    var bestDistSq = Double.POSITIVE_INFINITY
    var bestX = 0.0
    var bestY = 0.0
    for (i in 0 until line.size - 1) {
        val (lon1, lat1) = line[i]
        val (lon2, lat2) = line[i + 1]
        val (ax, ay) = toLocalXY(lat1, lon1, origin.lat, origin.lon)
        val (bx, by) = toLocalXY(lat2, lon2, origin.lat, origin.lon)
        val abx = bx - ax
        val aby = by - ay
        val lenSq = abx * abx + aby * aby
        var t = if (lenSq > 1e-9) ((p.first - ax) * abx + (p.second - ay) * aby) / lenSq else 0.0
        t = max(0.0, min(1.0, t))
        val projX = ax + t * abx
        val projY = ay + t * aby
        val dx = p.first - projX
        val dy = p.second - projY
        val distSq = dx * dx + dy * dy
        if (distSq < bestDistSq) {
            bestDistSq = distSq
            bestX = projX
            bestY = projY
        }
    }
    val snapped = toLatLon(bestX, bestY, origin.lat, origin.lon)
    return snapped to kotlin.math.sqrt(bestDistSq)
}

/** Candidate road positions near `observation`, one at most per road
 * line, kept within `searchRadiusM` and capped at `maxCandidates` —
 * these are the HMM's states for this time step. */
fun generateMapMatchCandidates(
    observation: LatLon,
    roadLines: List<List<Pair<Double, Double>>>,
    maxCandidates: Int = 5,
    searchRadiusM: Double = 50.0,
): List<MapMatchCandidate> {
    return roadLines.mapIndexedNotNull { index, line ->
        val (point, dist) = nearestPointOnLine(observation, line) ?: return@mapIndexedNotNull null
        if (dist > searchRadiusM) return@mapIndexedNotNull null
        MapMatchCandidate(point, index, dist)
    }.sortedBy { it.perpDistanceM }.take(maxCandidates)
}

/**
 * Stateful online HMM map matcher — call `match()` once per fused
 * position tick. Not thread-safe; owned by a single tracking loop, same
 * as the rest of MainActivity's display-only snapping state.
 */
class HmmMapMatcher(
    private val emissionSigmaM: Double = 15.0,
    private val transitionBeta: Double = 30.0,
    private val maxCandidates: Int = 5,
    private val searchRadiusM: Double = 50.0,
    private val stepDistanceSmoothingAlpha: Double = 0.3,
) {
    private var previousState: List<Pair<MapMatchCandidate, Double>>? = null // candidate to cumulative log-probability
    private var previousObservation: LatLon? = null

    // Exponentially-smoothed observation-to-observation step distance —
    // real bug caught by HmmMapMatcherTest during development: using the
    // *raw*, single-tick observation distance directly as the transition
    // step's "how far could it plausibly have moved" reference is
    // self-undermining. A single noisy GPS/fused-position jump inflates
    // that very reference, which then excuses a road-to-road jump whose
    // candidate-to-candidate distance happens to match the inflated
    // number — exactly backwards from the intent (jitter should be
    // absorbed, not used to justify switching roads). Using a smoothed
    // running estimate of typical step distance instead means one noisy
    // tick can't retroactively justify jumping roads on itself.
    private var smoothedStepDistanceM: Double? = null

    /** Resets the trellis — call when context changes in a way that makes
     * the previous match irrelevant (a new route selected, navigation
     * exited, or a large gap in updates e.g. after backgrounding). */
    fun reset() {
        previousState = null
        previousObservation = null
        smoothedStepDistanceM = null
    }

    private fun logEmission(distanceM: Double): Double {
        val z = distanceM / emissionSigmaM
        return -0.5 * z * z
    }

    private fun logTransition(candidateDistM: Double, expectedStepDistanceM: Double): Double {
        return -kotlin.math.abs(candidateDistM - expectedStepDistanceM) / transitionBeta
    }

    /**
     * Runs one Viterbi step and returns the current most likely matched
     * position, or null if no road candidate is within range (caller
     * should fall back to the raw observation, same contract as
     * snapToNearestRoad/snapToRoute).
     */
    fun match(observation: LatLon, roadLines: List<List<Pair<Double, Double>>>): LatLon? {
        val candidates = generateMapMatchCandidates(observation, roadLines, maxCandidates, searchRadiusM)
        if (candidates.isEmpty()) {
            reset()
            return null
        }

        val prevState = previousState
        val prevObservation = previousObservation
        val newState: List<Pair<MapMatchCandidate, Double>> = if (prevState == null || prevObservation == null) {
            // First observation with no history — pure emission probability.
            candidates.map { it to logEmission(it.perpDistanceM) }
        } else {
            val rawStepDistanceM = haversineM(prevObservation.lat, prevObservation.lon, observation.lat, observation.lon)
            // Use the smoothed reference from *before* folding in this
            // tick's own (possibly noisy) reading — see the field comment
            // on smoothedStepDistanceM for why using the raw value here
            // would be self-justifying.
            val expectedStepDistanceM = smoothedStepDistanceM ?: rawStepDistanceM
            smoothedStepDistanceM = expectedStepDistanceM + stepDistanceSmoothingAlpha * (rawStepDistanceM - expectedStepDistanceM)

            candidates.map { candidate ->
                val bestPredecessorScore = prevState.maxOf { (prevCandidate, prevScore) ->
                    val candidateDistM = haversineM(
                        prevCandidate.point.lat, prevCandidate.point.lon,
                        candidate.point.lat, candidate.point.lon,
                    )
                    prevScore + logTransition(candidateDistM, expectedStepDistanceM)
                }
                candidate to (bestPredecessorScore + logEmission(candidate.perpDistanceM))
            }
        }

        previousState = newState
        previousObservation = observation
        return newState.maxByOrNull { it.second }?.first?.point
    }
}
