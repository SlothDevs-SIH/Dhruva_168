/**
 * @format
 */

import {
  fetchNearbyPlaces,
  searchDestinations,
  fetchRoute,
  snapToRoute,
  snapToNearestRoad,
  routeHeadingNear,
} from './routing';
import type { Destination } from './routing';

function jsonResponse(body: any, ok = true) {
  return { ok, json: async () => body } as any;
}

function overpassEl(overrides: Record<string, any>) {
  return {
    id: overrides.id ?? Math.floor(Math.random() * 1e9),
    lat: overrides.lat,
    lon: overrides.lon,
    tags: overrides.tags,
  };
}

const BASE_LAT = 19.0;
const BASE_LON = 73.0;

describe('fetchNearbyPlaces', () => {
  let fetchMock: jest.Mock;

  beforeEach(() => {
    fetchMock = jest.fn();
    (globalThis as any).fetch = fetchMock;
  });

  test('classifies, dedupes, caps per-type, and sorts by distance', async () => {
    const transitEls = [
      overpassEl({ id: 1, lat: BASE_LAT + 0.001, lon: BASE_LON, tags: { railway: 'station', name: 'Near Station' } }),
      overpassEl({ id: 2, lat: BASE_LAT + 0.01, lon: BASE_LON, tags: { railway: 'station', station: 'subway', name: 'Metro Stop' } }),
      overpassEl({ id: 3, lat: BASE_LAT + 0.02, lon: BASE_LON, tags: { aeroway: 'aerodrome', name: 'Far Airport' } }),
      // duplicate name (case-insensitive) of the first — should be skipped
      overpassEl({ id: 4, lat: BASE_LAT + 0.001, lon: BASE_LON, tags: { railway: 'station', name: 'near station' } }),
      // missing name — skipped
      overpassEl({ id: 5, lat: BASE_LAT, lon: BASE_LON, tags: { railway: 'station' } }),
      // missing lat/lon — skipped
      overpassEl({ id: 6, lat: undefined, lon: undefined, tags: { railway: 'station', name: 'Nowhere' } }),
      // unclassifiable tag combo — skipped
      overpassEl({ id: 7, lat: BASE_LAT, lon: BASE_LON, tags: { shop: 'supermarket', name: 'Shop' } }),
    ];
    const civicEls = [
      overpassEl({ id: 10, lat: BASE_LAT + 0.001, lon: BASE_LON, tags: { amenity: 'hospital', name: 'H1', 'addr:city': 'Pune' } }),
      overpassEl({ id: 11, lat: BASE_LAT + 0.002, lon: BASE_LON, tags: { amenity: 'hospital', name: 'H2' } }),
      overpassEl({ id: 12, lat: BASE_LAT + 0.003, lon: BASE_LON, tags: { amenity: 'hospital', name: 'H3' } }),
      // 4th hospital, should be excluded by TYPE_CAPS.hospital = 3 (farthest)
      overpassEl({ id: 13, lat: BASE_LAT + 0.09, lon: BASE_LON, tags: { amenity: 'hospital', name: 'H4' } }),
      overpassEl({ id: 14, lat: BASE_LAT + 0.001, lon: BASE_LON, tags: { amenity: 'college', name: 'C1' } }),
      overpassEl({ id: 15, lat: BASE_LAT + 0.001, lon: BASE_LON, tags: { amenity: 'university', name: 'U1' } }),
    ];
    const tourismEls = [
      overpassEl({ id: 20, lat: BASE_LAT + 0.001, lon: BASE_LON, tags: { tourism: 'attraction', name: 'T1' } }),
      overpassEl({ id: 21, lat: BASE_LAT + 0.002, lon: BASE_LON, tags: { tourism: 'attraction', name: 'T2' } }),
      // exceeds TYPE_CAPS.tourism = 2
      overpassEl({ id: 22, lat: BASE_LAT + 0.08, lon: BASE_LON, tags: { tourism: 'attraction', name: 'T3' } }),
    ];

    fetchMock
      .mockResolvedValueOnce(jsonResponse({ elements: transitEls }))
      .mockResolvedValueOnce(jsonResponse({ elements: civicEls }))
      .mockResolvedValueOnce(jsonResponse({ elements: tourismEls }));

    const result = await fetchNearbyPlaces(BASE_LAT, BASE_LON);

    expect(fetchMock).toHaveBeenCalledTimes(3);
    const names = result.map(d => d.name);
    // duplicate/missing-name/missing-latlon/unclassified all excluded
    expect(names).not.toContain('Nowhere');
    expect(names).not.toContain('Shop');
    expect(names.filter(n => n.toLowerCase() === 'near station')).toHaveLength(1);
    // hospital capped at 3 -> H4 (farthest) excluded
    expect(names).not.toContain('H4');
    expect(names.filter(n => n.startsWith('H'))).toHaveLength(3);
    // tourism capped at 2 -> T3 (farthest) excluded
    expect(names).not.toContain('T3');
    // address includes city when addr:city present
    const h1 = result.find(d => d.name === 'H1');
    expect(h1?.address).toBe('Hospital · Pune');
    const h2 = result.find(d => d.name === 'H2');
    expect(h2?.address).toBe('Hospital');
    // overall result capped at 10 and sorted ascending by distance
    expect(result.length).toBeLessThanOrEqual(10);
    for (let i = 1; i < result.length; i++) {
      const prevDist = Math.hypot(result[i - 1].lat - BASE_LAT, result[i - 1].lon - BASE_LON);
      const curDist = Math.hypot(result[i].lat - BASE_LAT, result[i].lon - BASE_LON);
      expect(curDist).toBeGreaterThanOrEqual(prevDist - 1e-9);
    }
  });

  test('returns [] when an Overpass category response is not ok', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({}, false))
      .mockResolvedValueOnce(jsonResponse({}, false))
      .mockResolvedValueOnce(jsonResponse({}, false));

    const result = await fetchNearbyPlaces(BASE_LAT, BASE_LON);
    expect(result).toEqual([]);
  });

  test('returns [] and recovers when fetch rejects (e.g. timeout/abort)', async () => {
    fetchMock.mockRejectedValue(new Error('network down'));

    const result = await fetchNearbyPlaces(BASE_LAT, BASE_LON);
    expect(result).toEqual([]);
  });

  test('treats a non-array elements field as empty', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ elements: null }))
      .mockResolvedValueOnce(jsonResponse({ elements: null }))
      .mockResolvedValueOnce(jsonResponse({ elements: null }));

    const result = await fetchNearbyPlaces(BASE_LAT, BASE_LON);
    expect(result).toEqual([]);
  });
});

describe('searchDestinations', () => {
  let fetchMock: jest.Mock;

  beforeEach(() => {
    fetchMock = jest.fn();
    (globalThis as any).fetch = fetchMock;
  });

  test('empty query with no coordinates returns []', async () => {
    const result = await searchDestinations('   ');
    expect(result).toEqual([]);
    expect(fetchMock).not.toHaveBeenCalled();
  });

  test('empty query with coordinates delegates to fetchNearbyPlaces', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse({ elements: [] }))
      .mockResolvedValueOnce(jsonResponse({ elements: [] }))
      .mockResolvedValueOnce(jsonResponse({ elements: [] }));

    const result = await searchDestinations('', BASE_LAT, BASE_LON);
    expect(result).toEqual([]);
    expect(fetchMock).toHaveBeenCalledTimes(3);
  });

  test('maps Nominatim results, using name or display_name fallback and place_id or random id', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse([
        { place_id: 42, name: 'Some Place', display_name: 'Some Place, City, Country', lat: '19.1', lon: '73.1' },
        { place_id: 0, display_name: 'Fallback Name, City, Country', lat: '19.2', lon: '73.2' },
      ]),
    );

    const result = await searchDestinations('some place', BASE_LAT, BASE_LON);
    expect(result).toHaveLength(2);
    expect(result[0]).toMatchObject({ id: '42', name: 'Some Place', lat: 19.1, lon: 73.1 });
    expect(result[1].name).toBe('Fallback Name');
    expect(typeof result[1].id).toBe('string');
  });

  test('builds a viewbox param only when coordinates are given', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse([]));
    await searchDestinations('query', BASE_LAT, BASE_LON);
    const [urlWithCoords] = fetchMock.mock.calls[0];
    expect(urlWithCoords).toContain('viewbox=');

    fetchMock.mockReset();
    fetchMock.mockResolvedValueOnce(jsonResponse([]));
    await searchDestinations('query');
    const [urlNoCoords] = fetchMock.mock.calls[0];
    expect(urlNoCoords).not.toContain('viewbox=');
  });

  test('falls back to filtered nearby places when Nominatim returns nothing and coords are given', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse([])) // Nominatim: empty array
      .mockResolvedValueOnce(jsonResponse({ elements: [overpassEl({ id: 1, lat: BASE_LAT + 0.001, lon: BASE_LON, tags: { railway: 'station', name: 'Central Station' } })] }))
      .mockResolvedValueOnce(jsonResponse({ elements: [] }))
      .mockResolvedValueOnce(jsonResponse({ elements: [] }));

    const result = await searchDestinations('central', BASE_LAT, BASE_LON);
    expect(result).toHaveLength(1);
    expect(result[0].name).toBe('Central Station');

    fetchMock.mockReset();
    fetchMock
      .mockResolvedValueOnce(jsonResponse([]))
      .mockResolvedValueOnce(jsonResponse({ elements: [overpassEl({ id: 1, lat: BASE_LAT + 0.001, lon: BASE_LON, tags: { railway: 'station', name: 'Central Station' } })] }))
      .mockResolvedValueOnce(jsonResponse({ elements: [] }))
      .mockResolvedValueOnce(jsonResponse({ elements: [] }));

    const noMatch = await searchDestinations('zzz-no-match', BASE_LAT, BASE_LON);
    expect(noMatch).toEqual([]);
  });

  test('response not ok with no coordinates returns []', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, false));
    const result = await searchDestinations('anything');
    expect(result).toEqual([]);
  });

  test('recovers to [] when fetch throws and no coordinates are given', async () => {
    fetchMock.mockRejectedValueOnce(new Error('boom'));
    const result = await searchDestinations('anything');
    expect(result).toEqual([]);
  });
});

describe('fetchRoute', () => {
  let fetchMock: jest.Mock;
  const dest: Destination = { id: 'd1', name: 'Dest', address: 'Addr', lat: BASE_LAT + 0.05, lon: BASE_LON + 0.05 };

  beforeEach(() => {
    fetchMock = jest.fn();
    (globalThis as any).fetch = fetchMock;
  });

  test('uses OSRM route when available', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        routes: [
          {
            distance: 5000,
            duration: 600,
            geometry: { coordinates: [[BASE_LON, BASE_LAT], [dest.lon, dest.lat]] },
          },
        ],
      }),
    );

    const route = await fetchRoute(BASE_LAT, BASE_LON, dest);
    expect(route.distanceKm).toBe(5);
    expect(route.durationMin).toBe(10);
    expect(route.coordinates).toEqual([[BASE_LON, BASE_LAT], [dest.lon, dest.lat]]);
    expect(route.geoJson.type).toBe('FeatureCollection');
    expect(route.geoJson.features[0].geometry.type).toBe('LineString');
    expect(route.geoJson.features[0].geometry.coordinates).toEqual(route.coordinates);
  });

  test('falls back to an interpolated route when OSRM returns no routes', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({ routes: [] }));
    const route = await fetchRoute(BASE_LAT, BASE_LON, dest);
    expect(route.coordinates.length).toBe(16);
    expect(route.durationMin).toBeGreaterThanOrEqual(1);
  });

  test('falls back to an interpolated route when OSRM response is not ok', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse({}, false));
    const route = await fetchRoute(BASE_LAT, BASE_LON, dest);
    expect(route.coordinates.length).toBe(16);
  });

  test('falls back to an interpolated route when fetch throws', async () => {
    fetchMock.mockRejectedValueOnce(new Error('offline'));
    const route = await fetchRoute(BASE_LAT, BASE_LON, dest);
    expect(route.coordinates[0]).toEqual([BASE_LON, BASE_LAT]);
    expect(route.coordinates[route.coordinates.length - 1]).toEqual([dest.lon, dest.lat]);
    expect(route.durationMin).toBe(Math.max(1, Math.round((route.distanceKm / 35) * 60)));
  });
});

describe('snapToRoute', () => {
  test('returns null with fewer than 2 route coordinates', () => {
    expect(snapToRoute({ lat: BASE_LAT, lon: BASE_LON }, [])).toBeNull();
    expect(snapToRoute({ lat: BASE_LAT, lon: BASE_LON }, [[BASE_LON, BASE_LAT]])).toBeNull();
  });

  test('snaps onto the nearest segment with no hint', () => {
    const route: [number, number][] = [
      [73.0, 19.0],
      [73.001, 19.0],
      [73.002, 19.0],
      [73.003, 19.0],
    ];
    const result = snapToRoute({ lat: 19.00001, lon: 73.0015 }, route);
    expect(result).not.toBeNull();
    expect(result!.segmentIndex).toBe(1);
  });

  test('returns null when the point is farther than maxSnapDistanceM from every segment', () => {
    const route: [number, number][] = [
      [73.0, 19.0],
      [73.001, 19.0],
    ];
    const result = snapToRoute({ lat: 25.0, lon: 80.0 }, route, 35);
    expect(result).toBeNull();
  });

  test('uses a stale hint window then falls back to a full-route search', () => {
    const route: [number, number][] = [];
    for (let i = 0; i < 40; i++) {
      route.push([73.0 + i * 0.0001, 19.0]);
    }
    // Point actually nearest around index 35, but hint points the windowed
    // search at index 0 (window only covers a handful of segments around it).
    const result = snapToRoute({ lat: 19.0, lon: 73.0035 }, route, 35, 0);
    expect(result).not.toBeNull();
    expect(result!.segmentIndex).toBeGreaterThan(12);
  });

  test('uses the windowed hint directly when it already lands within range', () => {
    const route: [number, number][] = [];
    for (let i = 0; i < 40; i++) {
      route.push([73.0 + i * 0.0001, 19.0]);
    }
    const result = snapToRoute({ lat: 19.0, lon: 73.002 }, route, 35, 20);
    expect(result).not.toBeNull();
    // Point sits exactly on the vertex shared by segments 19 and 20; the
    // scan picks the first strictly-closer match, i.e. segment 19.
    expect(result!.segmentIndex).toBe(19);
  });
});

describe('routeHeadingNear', () => {
  test('returns null with fewer than 2 route coordinates', () => {
    expect(routeHeadingNear({ lat: BASE_LAT, lon: BASE_LON }, [])).toBeNull();
  });

  test('a due-east segment reports a 90 degree compass bearing', () => {
    const route: [number, number][] = [
      [73.0, 19.0],
      [73.001, 19.0], // same latitude, increasing longitude = due east
    ];
    const result = routeHeadingNear({ lat: 19.0, lon: 73.0005 }, route);
    expect(result).not.toBeNull();
    expect(result!.headingDeg).toBeCloseTo(90, 0);
  });

  test('a due-north segment reports a 0 degree compass bearing', () => {
    const route: [number, number][] = [
      [73.0, 19.0],
      [73.0, 19.001], // same longitude, increasing latitude = due north
    ];
    const result = routeHeadingNear({ lat: 19.0005, lon: 73.0 }, route);
    expect(result).not.toBeNull();
    expect(result!.headingDeg).toBeCloseTo(0, 0);
  });

  test('a due-south segment reports a 180 degree compass bearing', () => {
    const route: [number, number][] = [
      [73.0, 19.001],
      [73.0, 19.0], // decreasing latitude = due south
    ];
    const result = routeHeadingNear({ lat: 19.0005, lon: 73.0 }, route);
    expect(result).not.toBeNull();
    expect(result!.headingDeg).toBeCloseTo(180, 0);
  });

  test('returns null when farther than maxSnapDistanceM from every segment', () => {
    const route: [number, number][] = [
      [73.0, 19.0],
      [73.001, 19.0],
    ];
    expect(routeHeadingNear({ lat: 25.0, lon: 80.0 }, route, 35)).toBeNull();
  });

  test('uses a stale hint window then falls back to a full-route search', () => {
    const route: [number, number][] = [];
    for (let i = 0; i < 40; i++) {
      route.push([73.0 + i * 0.0001, 19.0]);
    }
    const result = routeHeadingNear({ lat: 19.0, lon: 73.0035 }, route, 35, 0);
    expect(result).not.toBeNull();
    expect(result!.segmentIndex).toBeGreaterThan(12);
    expect(result!.headingDeg).toBeCloseTo(90, 0); // still heading east
  });
});

describe('snapToNearestRoad', () => {
  test('returns null when there are no road lines', () => {
    expect(snapToNearestRoad({ lat: BASE_LAT, lon: BASE_LON }, [])).toBeNull();
  });

  test('skips lines shorter than 2 points and finds the nearest across remaining lines', () => {
    const tooShort: [number, number][] = [[73.0, 19.0]];
    const near: [number, number][] = [[73.0, 19.0], [73.0005, 19.0]];
    const far: [number, number][] = [[74.0, 20.0], [74.001, 20.0]];

    const result = snapToNearestRoad({ lat: 19.0, lon: 73.00025 }, [tooShort, near, far]);
    expect(result).not.toBeNull();
    expect(result!.lat).toBeCloseTo(19.0, 3);
  });

  test('returns null when every candidate is farther than maxSnapDistanceM', () => {
    const far: [number, number][] = [[74.0, 20.0], [74.001, 20.0]];
    const result = snapToNearestRoad({ lat: BASE_LAT, lon: BASE_LON }, [far], 25);
    expect(result).toBeNull();
  });
});
