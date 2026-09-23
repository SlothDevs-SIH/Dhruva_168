/**
 * Navigation & Routing Service for DHRUVA
 * Uses OpenStreetMap / OSRM routing without requiring external datasets.
 */

const EARTH_RADIUS_M = 6371000;

// Same small-area equirectangular approximation used throughout the app
// (see useDhruvaFusion.ts) — kept local here rather than imported so this
// module doesn't reach into the fusion hook's internals for a couple of
// small, self-contained trig helpers.
function toLocalXY(lat: number, lon: number, originLat: number, originLon: number) {
  const lat0 = (originLat * Math.PI) / 180;
  const lon0 = (originLon * Math.PI) / 180;
  const latR = (lat * Math.PI) / 180;
  const lonR = (lon * Math.PI) / 180;
  return {
    x: EARTH_RADIUS_M * (lonR - lon0) * Math.cos(lat0),
    y: EARTH_RADIUS_M * (latR - lat0),
  };
}

function toLatLon(x: number, y: number, originLat: number, originLon: number) {
  const lat0 = (originLat * Math.PI) / 180;
  const lat = originLat + (y / EARTH_RADIUS_M) * (180 / Math.PI);
  const lon = originLon + (x / (EARTH_RADIUS_M * Math.cos(lat0))) * (180 / Math.PI);
  return { lat, lon };
}

export interface Destination {
  id: string;
  name: string;
  address: string;
  lat: number;
  lon: number;
}

export interface RouteData {
  destination: Destination;
  distanceKm: number;
  durationMin: number;
  coordinates: [number, number][]; // [lon, lat][]
  geoJson: any;
}

function bboxAround(lat: number, lon: number, radiusM: number) {
  const dLat = radiusM / 111320;
  const dLon = radiusM / (111320 * Math.cos((lat * Math.PI) / 180));
  return { south: lat - dLat, north: lat + dLat, west: lon - dLon, east: lon + dLon };
}

function haversineM(lat1: number, lon1: number, lat2: number, lon2: number): number {
  const dLat = ((lat2 - lat1) * Math.PI) / 180;
  const dLon = ((lon2 - lon1) * Math.PI) / 180;
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos((lat1 * Math.PI) / 180) * Math.cos((lat2 * Math.PI) / 180) * Math.sin(dLon / 2) ** 2;
  return EARTH_RADIUS_M * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
}

const OVERPASS_URL = 'https://overpass.kumi.systems/api/interpreter';

/**
 * Runs one single-category Overpass query with its own timeout, returning
 * [] on any failure (bad response, network error, or timeout) rather than
 * throwing — a caller combining several of these must not let one slow or
 * failing category take the rest down with it.
 */
async function fetchOverpassCategory(query: string, timeoutMs: number): Promise<any[]> {
  try {
    const controller = new AbortController();
    const timeoutId = setTimeout(() => controller.abort(), timeoutMs);
    let response: Response;
    try {
      response = await fetch(OVERPASS_URL, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/x-www-form-urlencoded',
          // Real root cause (2026-09-08, live report): every request here
          // was coming back HTTP 429 "Please include a meaningful
          // User-Agent string with your requests to avoid rate-limiting"
          // — instantly, not from actual server load or query complexity
          // as first suspected. This mirror (like Nominatim, see its own
          // User-Agent below in searchDestinations) requires one.
          'User-Agent': 'DhruvaNavigation/1.0',
        },
        body: `data=${encodeURIComponent(query)}`,
        signal: controller.signal,
      });
    } finally {
      clearTimeout(timeoutId);
    }
    if (!response.ok) {
      return [];
    }
    const json = await response.json();
    return Array.isArray(json.elements) ? json.elements : [];
  } catch (err) {
    console.log('[routing] Overpass category query failed:', (err as Error).message);
    return [];
  }
}

/**
 * Real, location-aware nearby-places lookup for the search screen's default
 * (nothing typed yet) view.
 *
 * Real bug fixed here (2026-09-08, live report): this used to be a
 * hardcoded list of 5 Delhi-area entries ("Central Railway Station",
 * "International Airport T3", ...) shown to every user everywhere,
 * regardless of where they actually were — someone searching from Pune
 * would see fake Delhi suggestions with no connection to their actual
 * location. Pulls real named railway stations, airports, tourist
 * attractions and universities from OpenStreetMap (via the Overpass API)
 * centred on the user's live position, sorted by actual distance — Pune
 * shows Pune Junction/Shivajinagar, Madhya Pradesh shows whatever's
 * actually nearby there, and so on.
 *
 * Real bug fixed here too (same day, follow-up): originally this combined
 * every category into a single Overpass query, which turned out
 * consistently too slow for the free public endpoint under real mobile
 * network conditions. Splitting into one request per fine-grained category
 * (7 simultaneous connections) fixed that but traded it for a different
 * failure: this free mirror throttles that many concurrent connections
 * from one client, so most of them then timed out instead. Grouped into 3
 * combined requests instead — few enough connections to avoid that
 * throttling, each request still narrow enough (a handful of tag filters,
 * not everything at once) to answer quickly.
 *
 * Real bug fixed here too (same day, second follow-up): universities in
 * OpenStreetMap are frequently mapped as many separate nodes per campus —
 * one per department/building ("Department of Law", "University Press",
 * "Department of Commerce", all for the same institution) — so a plain
 * global "nearest 10" sort let a single nearby campus flood the entire
 * list and crowd out every other category. Diversity is enforced at the
 * FINE-GRAINED type level (railway/metro/airport/hospital/college/
 * university/tourism) regardless of which combined request a result came
 * back in: each type is sorted by distance and capped to its own max
 * contribution before the final merge, so grouping the network requests
 * for reliability doesn't let one type dominate within its group either.
 *
 * Deliberately returns [] rather than any fixed list on failure — showing
 * no suggestions is honest; showing suggestions from the wrong city is the
 * exact bug this replaces.
 */
export async function fetchNearbyPlaces(lat: number, lon: number): Promise<Destination[]> {
  const city = bboxAround(lat, lon, 20000);
  const wide = bboxAround(lat, lon, 60000); // airports are sparse; a 20km box often has none at all
  const bbox = (b: ReturnType<typeof bboxAround>) => `${b.south},${b.west},${b.north},${b.east}`;
  const REQUEST_TIMEOUT_MS = 10000;

  const [transitEls, civicEls, tourismEls] = await Promise.all([
    fetchOverpassCategory(
      `[out:json][timeout:10];(node["railway"="station"]["name"](${bbox(city)});node["aeroway"="aerodrome"]["name"](${bbox(wide)}););out body 30;`,
      REQUEST_TIMEOUT_MS,
    ),
    fetchOverpassCategory(
      `[out:json][timeout:10];node["amenity"~"^(hospital|college|university)$"]["name"](${bbox(city)});out body 40;`,
      REQUEST_TIMEOUT_MS,
    ),
    fetchOverpassCategory(
      `[out:json][timeout:10];node["tourism"="attraction"]["name"](${bbox(city)});out body 20;`,
      REQUEST_TIMEOUT_MS,
    ),
  ]);

  // Fine-grained type, independent of which combined request an element
  // came back in -- this is what diversity is capped against, not the
  // (coarser, request-count-driven) grouping above.
  function classify(tags: Record<string, string>): { type: string; label: string } | null {
    if (tags.railway === 'station') {
      return tags.station === 'subway' ? { type: 'metro', label: 'Metro Station' } : { type: 'railway', label: 'Railway Station' };
    }
    if (tags.aeroway === 'aerodrome') return { type: 'airport', label: 'Airport' };
    if (tags.amenity === 'hospital') return { type: 'hospital', label: 'Hospital' };
    if (tags.amenity === 'college') return { type: 'college', label: 'College' };
    if (tags.amenity === 'university') return { type: 'university', label: 'University' };
    if (tags.tourism === 'attraction') return { type: 'tourism', label: 'Tourist Attraction' };
    return null;
  }
  const TYPE_CAPS: Record<string, number> = {
    railway: 3, metro: 3, airport: 2, hospital: 3, college: 3, university: 3, tourism: 2,
  };

  try {
    const byType = new Map<string, Array<{ dest: Destination; distanceM: number }>>();
    const globalSeen = new Set<string>();

    for (const el of [...transitEls, ...civicEls, ...tourismEls]) {
      const tags = el.tags ?? {};
      const name: string | undefined = tags.name;
      if (!name || el.lat == null || el.lon == null) continue;
      const classified = classify(tags);
      if (!classified) continue;
      const key = name.toLowerCase();
      if (globalSeen.has(key)) continue;
      globalSeen.add(key);

      const addressCity = tags['addr:city'];
      const address = addressCity ? `${classified.label} · ${addressCity}` : classified.label;
      const list = byType.get(classified.type) ?? [];
      list.push({
        dest: { id: `osm-${el.id}`, name, address, lat: el.lat, lon: el.lon },
        distanceM: haversineM(lat, lon, el.lat, el.lon),
      });
      byType.set(classified.type, list);
    }

    const merged: Array<{ dest: Destination; distanceM: number }> = [];
    for (const [type, list] of byType) {
      list.sort((a, b) => a.distanceM - b.distanceM);
      merged.push(...list.slice(0, TYPE_CAPS[type] ?? 2));
    }

    merged.sort((a, b) => a.distanceM - b.distanceM);
    return merged.slice(0, 10).map(c => c.dest);
  } catch (err) {
    console.log('[routing] fetchNearbyPlaces failed:', (err as Error).message);
    return [];
  }
}

/**
 * Search destinations using Nominatim OSM Geocoding when online. With no
 * query typed, or when Nominatim finds nothing, falls back to real nearby
 * places (see fetchNearbyPlaces) rather than a fixed list — see that
 * function's doc comment for the bug this fixes.
 */
export async function searchDestinations(query: string, userLat?: number, userLon?: number): Promise<Destination[]> {
  const trimmed = query.trim().toLowerCase();
  if (!trimmed) {
    return userLat != null && userLon != null ? fetchNearbyPlaces(userLat, userLon) : [];
  }

  try {
    const viewboxParam = userLat && userLon
      ? `&viewbox=${userLon - 0.5},${userLat + 0.5},${userLon + 0.5},${userLat - 0.5}&bounded=0`
      : '';
    const url = `https://nominatim.openstreetmap.org/search?format=json&q=${encodeURIComponent(trimmed)}&limit=5&addressdetails=1${viewboxParam}`;
    const response = await fetch(url, {
      headers: {
        'User-Agent': 'DhruvaNavigation/1.0',
        'Accept-Language': 'en',
      },
    });

    if (response.ok) {
      const data = await response.json();
      if (Array.isArray(data) && data.length > 0) {
        return data.map((item: any) => ({
          id: String(item.place_id || Math.random()),
          name: item.name || item.display_name.split(',')[0],
          address: item.display_name,
          lat: parseFloat(item.lat),
          lon: parseFloat(item.lon),
        }));
      }
    }
  } catch (err) {
    console.log('[routing] Nominatim search failed:', err);
  }

  if (userLat != null && userLon != null) {
    const nearby = await fetchNearbyPlaces(userLat, userLon);
    return nearby.filter(
      d => d.name.toLowerCase().includes(trimmed) || d.address.toLowerCase().includes(trimmed)
    );
  }
  return [];
}

// Route rendering supports a per-segment 'congestion' property (see the
// route layers in App.tsx) for a future real traffic-data source. We don't
// have one — OSRM's public demo server and offline routing carry no traffic
// signal — so this deliberately returns the whole route as a single 'fast'
// segment rather than fabricating heavy/moderate patches, which would show
// the driver traffic conditions that were never actually measured.
function routeGeoJSON(coordinates: [number, number][]) {
  return {
    type: 'FeatureCollection',
    features: [
      {
        type: 'Feature',
        properties: { congestion: 'fast' },
        geometry: { type: 'LineString', coordinates },
      },
    ],
  };
}

/**
 * Fetch driving route from user coordinates to destination using public OSRM.
 * If network is unreachable, generates a smooth waypoint trajectory between origin and destination.
 */
export async function fetchRoute(
  startLat: number,
  startLon: number,
  dest: Destination
): Promise<RouteData> {
  try {
    const osrmUrl = `https://router.project-osrm.org/route/v1/driving/${startLon},${startLat};${dest.lon},${dest.lat}?overview=full&geometries=geojson`;
    const res = await fetch(osrmUrl);
    if (res.ok) {
      const json = await res.json();
      if (json.routes && json.routes.length > 0) {
        const route = json.routes[0];
        const coordinates: [number, number][] = route.geometry.coordinates;
        return {
          destination: dest,
          distanceKm: Math.round((route.distance / 1000) * 10) / 10,
          durationMin: Math.max(1, Math.round(route.duration / 60)),
          coordinates,
          geoJson: routeGeoJSON(coordinates),
        };
      }
    }
  } catch (err) {
    console.log('[routing] OSRM route fetch failed, using direct waypoint route:', err);
  }

  // Fallback: Generate interpolated waypoints connecting start and destination
  const steps = 15;
  const coordinates: [number, number][] = [];
  for (let i = 0; i <= steps; i++) {
    const t = i / steps;
    // Add slight curve to simulate a road route
    const curvature = Math.sin(t * Math.PI) * 0.003;
    const lat = startLat + (dest.lat - startLat) * t + curvature;
    const lon = startLon + (dest.lon - startLon) * t;
    coordinates.push([lon, lat]);
  }

  // Haversine distance
  const dLat = (dest.lat - startLat) * (Math.PI / 180);
  const dLon = (dest.lon - startLon) * (Math.PI / 180);
  const a =
    Math.sin(dLat / 2) * Math.sin(dLat / 2) +
    Math.cos(startLat * (Math.PI / 180)) * Math.cos(dest.lat * (Math.PI / 180)) *
    Math.sin(dLon / 2) * Math.sin(dLon / 2);
  const distKm = Math.round(6371 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a)) * 10) / 10;

  return {
    destination: dest,
    distanceKm: distKm,
    durationMin: Math.max(1, Math.round((distKm / 35) * 60)), // estimated at 35 km/h avg city speed
    coordinates,
    geoJson: routeGeoJSON(coordinates),
  };
}

function nearestPointOnSegments(
  p: { x: number; y: number },
  routeCoordinates: readonly [number, number][],
  origin: { lat: number; lon: number },
  lo: number,
  hi: number,
) {
  let bestDistSq = Infinity;
  let bestX = 0;
  let bestY = 0;
  let bestIndex = -1;

  for (let i = lo; i <= hi; i++) {
    const [lon1, lat1] = routeCoordinates[i];
    const [lon2, lat2] = routeCoordinates[i + 1];
    const a = toLocalXY(lat1, lon1, origin.lat, origin.lon);
    const b = toLocalXY(lat2, lon2, origin.lat, origin.lon);

    const abx = b.x - a.x;
    const aby = b.y - a.y;
    const lenSq = abx * abx + aby * aby;
    // Clamp t to [0,1]: nearest point on the SEGMENT, not the infinite line
    // through it, so we don't snap onto a point past a corner.
    let t = lenSq > 1e-9 ? ((p.x - a.x) * abx + (p.y - a.y) * aby) / lenSq : 0;
    t = Math.max(0, Math.min(1, t));

    const projX = a.x + t * abx;
    const projY = a.y + t * aby;
    const dx = p.x - projX;
    const dy = p.y - projY;
    const distSq = dx * dx + dy * dy;

    if (distSq < bestDistSq) {
      bestDistSq = distSq;
      bestX = projX;
      bestY = projY;
      bestIndex = i;
    }
  }

  return { bestDistSq, bestX, bestY, bestIndex };
}

// How many segments on either side of the last match to search first. A
// route's OSRM geometry point spacing is typically a few metres to a few
// tens of metres, so this comfortably covers a GPS-tick's worth of travel
// even at highway speed, without re-scanning the whole route every tick.
const SNAP_SEARCH_WINDOW = 12;

/**
 * Snaps a raw fused position onto the nearest point of the active route's
 * polyline — for display only, never mutates the actual fusion filter
 * state (the confidence circle and the underlying UKF estimate stay on the
 * real, honest position; only the marker/camera shown to the user snaps).
 *
 * Fixes a real reported issue: while navigating along a searched route,
 * ordinary GPS jitter and dead-reckoning drift made the marker visibly
 * wander off the road — a car clearly driving down a street shouldn't
 * render as if it's cutting through the building next to it.
 *
 * `hintIndex` — the segment index matched last call — anchors the search to
 * a small window around it instead of scanning the whole route. This isn't
 * just an optimisation: a route commonly passes close to itself (a parallel
 * service road, a flyover crossing back underneath, a loop near the start),
 * so a pure "closest point across the WHOLE route" search will happily jump
 * the displayed marker to a totally unrelated part of the route whenever
 * ordinary position noise briefly favours it. Anchoring to recent history
 * keeps the match temporally stable. Falls back to a full-route search if
 * no hint is given, or if the windowed search doesn't find anything within
 * range (e.g. the hint is stale after a route change).
 *
 * Returns null if the position is more than maxSnapDistanceM from every
 * candidate segment, so a genuine detour (the user actually left the
 * route) isn't forced back onto the wrong road.
 */
export function snapToRoute(
  point: { lat: number; lon: number },
  routeCoordinates: readonly [number, number][], // [lon, lat][]
  maxSnapDistanceM = 35,
  hintIndex?: number,
): { lat: number; lon: number; segmentIndex: number } | null {
  if (routeCoordinates.length < 2) {
    return null;
  }
  // Project everything into a local metre-plane centred on the point
  // itself — nearest-point-on-segment math is simple linear algebra there,
  // versus messier spherical trig directly in lat/lon.
  const origin = point;
  const p = toLocalXY(point.lat, point.lon, origin.lat, origin.lon);
  const lastSegmentIndex = routeCoordinates.length - 2;

  let result;
  if (hintIndex != null) {
    const lo = Math.max(0, hintIndex - SNAP_SEARCH_WINDOW);
    const hi = Math.min(lastSegmentIndex, hintIndex + SNAP_SEARCH_WINDOW);
    result = nearestPointOnSegments(p, routeCoordinates, origin, lo, hi);
  }
  if (!result || Math.sqrt(result.bestDistSq) > maxSnapDistanceM) {
    result = nearestPointOnSegments(p, routeCoordinates, origin, 0, lastSegmentIndex);
  }

  if (Math.sqrt(result.bestDistSq) > maxSnapDistanceM) {
    return null;
  }
  const snapped = toLatLon(result.bestX, result.bestY, origin.lat, origin.lon);
  return { ...snapped, segmentIndex: result.bestIndex };
}

/**
 * Compass bearing (degrees, 0=North clockwise) of the route segment
 * nearest `point` — "heading inherited from the road," the Tier 3
 * gyro-less fallback design in DHRUVA_MASTER.md §10: on a device with no
 * gyroscope, OrientationFilter can't integrate yaw, so during a GNSS
 * blackout with an active route selected, this substitutes the road's own
 * direction of travel for the missing gyro-derived heading. Reuses the
 * same windowed nearest-segment search as snapToRoute (same hintIndex
 * stability reasoning) rather than duplicating it.
 *
 * Returns null under the same conditions snapToRoute does (too far from
 * every segment) — the caller has no honest heading to fall back to in
 * that case either.
 */
export function routeHeadingNear(
  point: { lat: number; lon: number },
  routeCoordinates: readonly [number, number][], // [lon, lat][]
  maxSnapDistanceM = 35,
  hintIndex?: number,
): { headingDeg: number; segmentIndex: number } | null {
  if (routeCoordinates.length < 2) {
    return null;
  }
  const origin = point;
  const p = toLocalXY(point.lat, point.lon, origin.lat, origin.lon);
  const lastSegmentIndex = routeCoordinates.length - 2;

  let result;
  if (hintIndex != null) {
    const lo = Math.max(0, hintIndex - SNAP_SEARCH_WINDOW);
    const hi = Math.min(lastSegmentIndex, hintIndex + SNAP_SEARCH_WINDOW);
    result = nearestPointOnSegments(p, routeCoordinates, origin, lo, hi);
  }
  if (!result || Math.sqrt(result.bestDistSq) > maxSnapDistanceM) {
    result = nearestPointOnSegments(p, routeCoordinates, origin, 0, lastSegmentIndex);
  }
  if (Math.sqrt(result.bestDistSq) > maxSnapDistanceM) {
    return null;
  }

  const [lon1, lat1] = routeCoordinates[result.bestIndex];
  const [lon2, lat2] = routeCoordinates[result.bestIndex + 1];
  const a = toLocalXY(lat1, lon1, origin.lat, origin.lon);
  const b = toLocalXY(lat2, lon2, origin.lat, origin.lon);
  // Compass bearing: atan2(east component, north component), not the
  // math-angle atan2(y, x) convention — matches this file's/App.tsx's
  // other heading math (0deg = North, clockwise).
  const headingDeg = (Math.atan2(b.x - a.x, b.y - a.y) * 180) / Math.PI;
  return { headingDeg: (headingDeg + 360) % 360, segmentIndex: result.bestIndex };
}

/**
 * Snaps a raw fused position onto the nearest of a set of arbitrary road
 * lines — for the general "always show me on the road" case, with no
 * destination selected and therefore no single route polyline to anchor
 * against (that's what snapToRoute is for). Callers pull `roadLines` from
 * the map's own already-rendered road layers (MapLibre's
 * queryRenderedFeatures), so this works offline too, same as the map
 * itself.
 *
 * No segment-index hint/hysteresis here the way snapToRoute has one: the
 * candidate set is re-queried from the map periodically, so feature
 * indices aren't stable across calls the way a fixed route array's are.
 * The candidate set is also naturally small (roads currently on screen),
 * so a full scan every call is cheap — no windowing needed for that
 * reason either. Distance-based hysteresis (a looser threshold once
 * already snapped) is still the caller's job, same pattern as snapToRoute.
 */
export function snapToNearestRoad(
  point: { lat: number; lon: number },
  roadLines: readonly (readonly [number, number][])[], // each: [lon, lat][]
  maxSnapDistanceM = 25,
): { lat: number; lon: number } | null {
  if (roadLines.length === 0) {
    return null;
  }
  const origin = point;
  const p = toLocalXY(point.lat, point.lon, origin.lat, origin.lon);

  let bestDistSq = Infinity;
  let bestX = 0;
  let bestY = 0;

  for (const line of roadLines) {
    if (line.length < 2) continue;
    const result = nearestPointOnSegments(p, line, origin, 0, line.length - 2);
    if (result.bestDistSq < bestDistSq) {
      bestDistSq = result.bestDistSq;
      bestX = result.bestX;
      bestY = result.bestY;
    }
  }

  if (!Number.isFinite(bestDistSq) || Math.sqrt(bestDistSq) > maxSnapDistanceM) {
    return null;
  }
  return toLatLon(bestX, bestY, origin.lat, origin.lon);
}
