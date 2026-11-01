package com.dhruvaapp.kt.navigation

import kotlin.math.abs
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

/** OpenMapTiles `transportation` class, best (0) to worst. */
enum class RoadClass(val rank: Int) {
    MOTORWAY(0), TRUNK(0), PRIMARY(1), SECONDARY(2), TERTIARY(2), MINOR(3), UNKNOWN(3), SERVICE(4), TRACK(5), PATH(5);

    companion object {
        /** transportation-layer lines a vehicle can't be on. */
        fun isNotARoad(cls: String?): Boolean =
            cls in setOf("rail", "transit", "ferry", "aerialway", "cable_car", "gondola", "chair_lift", "drag_lift")

        fun fromTileClass(cls: String?): RoadClass = when (cls?.removeSuffix("_construction")) {
            "motorway" -> MOTORWAY
            "trunk" -> TRUNK
            "primary" -> PRIMARY
            "secondary" -> SECONDARY
            "tertiary" -> TERTIARY
            "minor", "street" -> MINOR
            "service" -> SERVICE
            "track" -> TRACK
            "path", "pedestrian", "footway", "cycleway", "steps", "bridleway" -> PATH
            else -> UNKNOWN
        }
    }
}

data class RoadLine(val points: List<Pair<Double, Double>>, val roadClass: RoadClass = RoadClass.UNKNOWN)

data class MapMatchCandidate(
    val point: LatLon,
    val roadLineIndex: Int,
    val perpDistanceM: Double,
    val bearingDeg: Double = 0.0,
    val roadClass: RoadClass = RoadClass.UNKNOWN,
)

/** How the vehicle is moving, for scoring roads. Null heading = unknown.
 * positionSigmaM: how uncertain the observed position is (GPS ~15 m;
 * grows during dead reckoning) — a far major road must stay a candidate. */
data class MatchContext(
    val speedMs: Double = 0.0,
    val headingDeg: Double? = null,
    val searchRadiusM: Double = 50.0,
    val positionSigmaM: Double = 15.0,
)

/** Speed above which a road's class starts to matter (walking/parking below). */
private const val CLASS_PRIOR_FROM_MS = 5.0

/** Full class weight from here (36 km/h): a car this fast is not in a gully. */
private const val CLASS_PRIOR_FULL_MS = 10.0

/** Log-probability penalty per road class at full speed weight. Found on the
 * 2026-09-27 Katraj drive: with every road weighted alike, a dead-reckoned
 * position a few tens of metres off NH48 snapped onto service lanes beside it. */
internal fun roadClassLogPrior(roadClass: RoadClass, speedMs: Double): Double {
    val w = ((speedMs - CLASS_PRIOR_FROM_MS) / (CLASS_PRIOR_FULL_MS - CLASS_PRIOR_FROM_MS)).coerceIn(0.0, 1.0)
    val penalty = when (roadClass.rank) {
        0 -> 0.0
        1 -> 0.5
        2 -> 1.0
        3 -> 2.5
        4 -> 6.0
        else -> 12.0
    }
    return -w * penalty
}

/** Smallest angle between the direction of travel and a two-way road. */
internal fun headingToRoadDeg(headingDeg: Double, roadBearingDeg: Double): Double {
    val d = abs(((headingDeg - roadBearingDeg) % 360 + 540) % 360 - 180)
    return min(d, 180 - d)
}

/** A road at a right angle to the direction of travel is not the road the
 * vehicle is on; 20 deg of disagreement costs one "sigma". */
internal fun headingLogLikelihood(headingDeg: Double?, roadBearingDeg: Double, speedMs: Double): Double {
    if (headingDeg == null || speedMs < 3.0) return 0.0
    val z = headingToRoadDeg(headingDeg, roadBearingDeg) / 20.0
    return -0.5 * z * z
}

private fun segmentBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val dLon = Math.toRadians(lon2 - lon1)
    val y = kotlin.math.sin(dLon) * kotlin.math.cos(Math.toRadians(lat2))
    val x = kotlin.math.cos(Math.toRadians(lat1)) * kotlin.math.sin(Math.toRadians(lat2)) -
        kotlin.math.sin(Math.toRadians(lat1)) * kotlin.math.cos(Math.toRadians(lat2)) * kotlin.math.cos(dLon)
    return (Math.toDegrees(kotlin.math.atan2(y, x)) + 360) % 360
}

/** Perpendicular projection of `observation` onto every segment of
 * `line`, returning the closest point on the line and its distance —
 * null if the line has fewer than 2 points. */
private fun nearestPointOnLine(observation: LatLon, line: List<Pair<Double, Double>>): Pair<LatLon, Double>? =
    nearestPointAndBearing(observation, line)?.let { (p, d, _) -> p to d }

private fun nearestPointAndBearing(observation: LatLon, line: List<Pair<Double, Double>>): Triple<LatLon, Double, Double>? {
    if (line.size < 2) return null
    val origin = observation
    val p = toLocalXY(observation.lat, observation.lon, origin.lat, origin.lon)

    var bestDistSq = Double.POSITIVE_INFINITY
    var bestX = 0.0
    var bestY = 0.0
    var bestSeg = 0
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
            bestSeg = i
        }
    }
    val snapped = toLatLon(bestX, bestY, origin.lat, origin.lon)
    val (lon1, lat1) = line[bestSeg]
    val (lon2, lat2) = line[bestSeg + 1]
    return Triple(snapped, kotlin.math.sqrt(bestDistSq), segmentBearingDeg(lat1, lon1, lat2, lon2))
}

/** Candidate road positions near `observation`, one at most per road
 * line, kept within `searchRadiusM` and capped at `maxCandidates` —
 * these are the HMM's states for this time step. */
fun generateMapMatchCandidates(
    observation: LatLon,
    roadLines: List<List<Pair<Double, Double>>>,
    maxCandidates: Int = 5,
    searchRadiusM: Double = 50.0,
): List<MapMatchCandidate> =
    generateRoadCandidates(observation, roadLines.map { RoadLine(it) }, MatchContext(searchRadiusM = searchRadiusM), maxCandidates)

/** Candidates for classed roads: paths/tracks are dropped outright above
 * walking pace, and the best-scoring (distance + class + direction) are
 * kept, so a far highway is not crowded out by five nearby lanes. */
fun generateRoadCandidates(
    observation: LatLon,
    roads: List<RoadLine>,
    context: MatchContext,
    maxCandidates: Int = 5,
): List<MapMatchCandidate> {
    return roads.mapIndexedNotNull { index, road ->
        if (road.roadClass.rank >= 5 && context.speedMs >= CLASS_PRIOR_FROM_MS) return@mapIndexedNotNull null
        val (point, dist, bearing) = nearestPointAndBearing(observation, road.points) ?: return@mapIndexedNotNull null
        if (dist > context.searchRadiusM) return@mapIndexedNotNull null
        MapMatchCandidate(point, index, dist, bearing, road.roadClass)
    }.sortedByDescending { candidateScore(it, context, context.positionSigmaM) }.take(maxCandidates)
}

private fun candidateScore(c: MapMatchCandidate, context: MatchContext, sigmaM: Double): Double {
    val z = c.perpDistanceM / sigmaM
    return -0.5 * z * z + roadClassLogPrior(c.roadClass, context.speedMs) +
        headingLogLikelihood(context.headingDeg, c.bearingDeg, context.speedMs)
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

    private fun logTransition(candidateDistM: Double, expectedStepDistanceM: Double): Double {
        return -kotlin.math.abs(candidateDistM - expectedStepDistanceM) / transitionBeta
    }

    /**
     * Runs one Viterbi step and returns the current most likely matched
     * position, or null if no road candidate is within range (caller
     * should fall back to the raw observation, same contract as
     * snapToNearestRoad/snapToRoute).
     */
    fun match(observation: LatLon, roadLines: List<List<Pair<Double, Double>>>): LatLon? =
        matchRoad(
            observation,
            roadLines.map { RoadLine(it) },
            MatchContext(searchRadiusM = searchRadiusM, positionSigmaM = emissionSigmaM),
        )?.point

    /**
     * One Viterbi step over classed roads, also scoring each candidate by
     * road class (at driving speed) and by agreement with the direction of
     * travel. Returns the matched candidate (point, road bearing, class) or
     * null if no road is within range.
     */
    fun matchRoad(observation: LatLon, roads: List<RoadLine>, context: MatchContext): MapMatchCandidate? {
        val candidates = generateRoadCandidates(observation, roads, context, maxCandidates)
        if (candidates.isEmpty()) {
            reset()
            return null
        }
        val sigma = context.positionSigmaM
        fun logEmission(c: MapMatchCandidate) = candidateScore(c, context, sigma)

        val prevState = previousState
        val prevObservation = previousObservation
        val newState: List<Pair<MapMatchCandidate, Double>> = if (prevState == null || prevObservation == null) {
            // First observation with no history — pure emission probability.
            candidates.map { it to logEmission(it) }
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
                candidate to (bestPredecessorScore + logEmission(candidate))
            }
        }

        // Normalise so cumulative log-probabilities don't drift toward
        // -infinity over a long drive (only differences matter).
        val best = newState.maxOf { it.second }
        previousState = newState.map { (c, score) -> c to (score - best) }
        previousObservation = observation
        return newState.maxByOrNull { it.second }?.first
    }
}
