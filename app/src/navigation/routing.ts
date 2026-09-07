/**
 * Navigation & Routing Service for DHRUVA
 * Uses OpenStreetMap / OSRM routing without requiring external datasets.
 */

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

/**
 * Fast-suggest curated destinations around common Indian hubs (Delhi, Mumbai, Bengaluru, Pune)
 * so suggestions appear instantly even before network returns or in poor connectivity.
 */
export const POPULAR_DESTINATIONS: Destination[] = [
  { id: '1', name: 'Central Railway Station', address: 'Station Road, City Center', lat: 28.6429, lon: 77.2195 },
  { id: '2', name: 'International Airport T3', address: 'Airport Express Highway', lat: 28.5562, lon: 77.1000 },
  { id: '3', name: 'City Hospital & Medical Center', address: 'Hospital Road, Sector 12', lat: 28.6280, lon: 77.2080 },
  { id: '4', name: 'Tech Park & IT Hub', address: 'Ring Road, Electronic City', lat: 28.5355, lon: 77.2500 },
  { id: '5', name: 'Metro Interchange Station', address: 'Grand Trunk Road', lat: 28.6600, lon: 77.2300 },
];

/**
 * Search destinations using Nominatim OSM Geocoding when online.
 * Falls back to local fast-suggestions if network fails.
 */
export async function searchDestinations(query: string, userLat?: number, userLon?: number): Promise<Destination[]> {
  const trimmed = query.trim().toLowerCase();
  if (!trimmed) {
    return POPULAR_DESTINATIONS;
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
    console.log('[routing] Nominatim search failed, falling back to local list:', err);
  }

  // Fallback match from curated list
  return POPULAR_DESTINATIONS.filter(
    d => d.name.toLowerCase().includes(trimmed) || d.address.toLowerCase().includes(trimmed)
  );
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
          geoJson: {
            type: 'Feature',
            geometry: {
              type: 'LineString',
              coordinates,
            },
          },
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
    geoJson: {
      type: 'Feature',
      geometry: {
        type: 'LineString',
        coordinates,
      },
    },
  };
}
