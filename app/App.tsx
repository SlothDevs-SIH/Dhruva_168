/**
 * DHRUVA — prototype app shell.
 *
 * Day 1: map renders, raw sensor streams flow into JS, orientation + fusion
 * filters run live with GPS speed standing in for the trained model's
 * velocity observation.
 *
 * Day 2: the placeholder is gone. The trained CNN-LSTM speed model
 * (ml/speed_model.tflite) runs live on-device via src/fusion/speedModel.ts,
 * feeding the fusion filter's velocity observation directly.
 *
 * Day 2b: the fused position is wired onto the map as an actual marker,
 * with a real geographic confidence circle (a GeoJSON polygon sized in
 * true metres from the filter's own covariance, not a fixed-size screen
 * icon) — see dhruva_explained.html section 10 on why this circle is
 * "more honest than Google Maps' confident dot." The camera follows the
 * marker.
 *
 * Day 2c: the "zero network calls during navigation" claim gets a real
 * mechanism, not just a placeholder-map disclaimer. src/offline/offlinePack.ts
 * wraps MapLibre's built-in OfflineManager to pre-download the map tiles
 * for an area while online, so the app keeps rendering with the phone in
 * airplane mode afterward. See MAP_STYLE_URL below for the tile source
 * itself (OpenFreeMap, not MapLibre's own demo tiles — that switch is what
 * fixed a real native crash, see that constant's comment) — swapping the
 * style is an orthogonal decision from the offline mechanism, which works
 * the same regardless of which style backs it.
 *
 * Day 3 (this file, now): a zero-velocity-update gate
 * (src/fusion/stationaryGate.ts) fixes a real on-device finding — the
 * speed model reported ~22-24 km/h while the phone was genuinely
 * stationary, a train/test distribution gap (IO-VNBD has no "not in a
 * vehicle at all" examples), not a code bug. Also: this build is a release
 * APK with the JS bundle embedded, not a debug build tethered to this
 * laptop's Metro server — see PROTOTYPE_PLAN.md Day 3 for why that
 * mattered urgently.
 *
 * @format
 */

import React from 'react';
import { Platform, StatusBar, StyleSheet, Text, TouchableOpacity, View } from 'react-native';
import {
  SafeAreaProvider,
  useSafeAreaInsets,
} from 'react-native-safe-area-context';
import {
  Map as MapLibreMap,
  Camera as MapLibreCamera,
  GeoJSONSource,
  Layer,
  Marker,
} from '@maplibre/maplibre-react-native';
import {
  useDhruvaFusion,
  localXYToLatLon,
  Vector3,
  GpsFix,
  LatLon,
} from './src/useDhruvaFusion';
import { useOfflineMapPack, OfflinePackUiState } from './src/offline/offlinePack';

// Map style / tile SOURCE — OpenFreeMap's free, no-API-key "liberty" style,
// with real street-level vector detail. This is an orthogonal concern from
// the OFFLINE MECHANISM in src/offline/offlinePack.ts: OfflineManager
// pre-downloads tiles from *whatever* style URL is configured here, so
// swapping this constant for a different production style later doesn't
// change how offline works, just what map gets shown.
//
// NOT MapLibre's own demotiles.maplibre.org demo style, deliberately: that
// style's glyphs are hosted on demotiles.maplibre.org itself, which hits a
// confirmed, currently-open upstream bug in MapLibre Native's offline-pack
// code — the glyph URL's host matches the SDK's own hardcoded default
// config, so OfflineManager.createPack's internal URL canonicalization
// path (mbgl::util::mapbox::createTokenMap, src/mbgl/util/mapbox.cpp:84)
// builds an invalid std::regex from the un-escaped {fontstack}/{range}
// placeholders and the app SIGABRTs on the native DatabaseFileSource
// thread — reproduced live on-device, confirmed against
// https://github.com/maplibre/maplibre-native/issues/4403 (open as of
// 2026-09-03, affects both iOS and Android via the shared C++ code). The
// upstream-recommended workaround is exactly this: host glyphs (and by
// extension, use a whole style) on any domain other than
// demotiles.maplibre.org, which keeps execution off the buggy code path
// entirely. Confirmed OpenFreeMap's glyphs are hosted at
// tiles.openfreemap.org, not demotiles.maplibre.org.
const MAP_STYLE_URL = 'https://tiles.openfreemap.org/styles/liberty';

const DEFAULT_ZOOM = 17; // close enough that a single-digit-metre confidence circle is actually visible

/** Builds a real geographic circle (a GeoJSON Polygon, not a fixed-pixel
 * icon) of the given radius in metres around a centre point, by offsetting
 * numPoints points around the centre using the same small-area
 * equirectangular approximation as localXYToLatLon/latLonToLocalXY. Good
 * enough for confidence radii of tens to low-hundreds of metres; not a
 * geodesically exact circle for anything larger. */
function makeConfidenceCirclePolygon(
  center: LatLon,
  radiusMetres: number,
  numPoints = 48,
): GeoJSON.Feature<GeoJSON.Polygon> {
  const coords: [number, number][] = [];
  for (let i = 0; i <= numPoints; i++) {
    const angle = (i / numPoints) * 2 * Math.PI;
    const dx = radiusMetres * Math.cos(angle);
    const dy = radiusMetres * Math.sin(angle);
    const { lat, lon } = localXYToLatLon(dx, dy, center.lat, center.lon);
    coords.push([lon, lat]);
  }
  return {
    type: 'Feature',
    properties: {},
    geometry: { type: 'Polygon', coordinates: [coords] },
  };
}

function SensorHud({
  accel, gyro, mag, gps, gpsStatus, fused, headingDeg, uncertaintyM,
  modelStatus, modelVelocityKmh,
}: {
  accel: Vector3 | null;
  gyro: Vector3 | null;
  mag: Vector3 | null;
  gps: GpsFix | null;
  gpsStatus: string;
  fused: { x: number; y: number; v: number } | null;
  headingDeg: number | null;
  uncertaintyM: number | null;
  modelStatus: string;
  modelVelocityKmh: number | null;
}) {
  return (
    <View style={styles.hud} pointerEvents="none">
      <Text style={styles.hudTitle}>DHRUVA — live speed model + fusion</Text>
      <HudRow label="accel (m/s²)" v={accel} />
      <HudRow label="gyro (rad/s)" v={gyro} />
      <HudRow label="mag (μT)" v={mag} />
      <Text style={styles.hudLine}>
        gps [{gpsStatus}]{' '}
        {gps
          ? `${gps.lat.toFixed(5)}, ${gps.lon.toFixed(5)} ±${gps.accuracy.toFixed(0)}m`
          : ''}
      </Text>
      <Text style={[styles.hudLine, styles.hudDivider]}>
        speed model [{modelStatus}]{' '}
        {modelVelocityKmh != null ? `${modelVelocityKmh.toFixed(1)} km/h` : ''}
      </Text>
      <Text style={styles.hudLine}>
        heading: {headingDeg != null ? `${headingDeg.toFixed(1)}°` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        fused x,y: {fused ? `${fused.x.toFixed(1)}m, ${fused.y.toFixed(1)}m` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        fused v: {fused ? `${(fused.v * 3.6).toFixed(1)} km/h` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        confidence radius: {uncertaintyM != null ? `${uncertaintyM.toFixed(1)}m` : '—'}
      </Text>
    </View>
  );
}

function HudRow({ label, v }: { label: string; v: Vector3 | null }) {
  return (
    <Text style={styles.hudLine}>
      {label}: {v ? `${v.x.toFixed(2)}, ${v.y.toFixed(2)}, ${v.z.toFixed(2)}` : '—'}
    </Text>
  );
}

function offlinePackStatusLabel(state: OfflinePackUiState): string {
  switch (state.phase) {
    case 'idle':
      return 'Download offline map area';
    case 'downloading':
      return `Downloading offline map… ${state.percentage.toFixed(0)}% (${state.tileCount} tiles)`;
    case 'complete':
      return `Offline map ready (${state.tileCount} tiles) — tap to redownload`;
    case 'error':
      return `Download failed: ${state.message} — tap to retry`;
  }
}

function OfflinePackButton({
  fusedLatLon,
  gps,
}: {
  fusedLatLon: LatLon | null;
  gps: GpsFix | null;
}) {
  const { state, download } = useOfflineMapPack(MAP_STYLE_URL);
  const center = fusedLatLon ?? (gps ? { lat: gps.lat, lon: gps.lon } : null);

  return (
    <TouchableOpacity
      style={styles.offlineButton}
      disabled={!center || state.phase === 'downloading'}
      onPress={() => center && download(center)}
    >
      <Text style={styles.offlineButtonText}>
        {center ? offlinePackStatusLabel(state) : 'Waiting for a position fix before downloading…'}
      </Text>
    </TouchableOpacity>
  );
}

function AppContent() {
  const insets = useSafeAreaInsets();
  const state = useDhruvaFusion();
  const { fusedLatLon, uncertaintyM, gps } = state;

  const confidenceCircle = fusedLatLon
    ? makeConfidenceCirclePolygon(fusedLatLon, Math.max(uncertaintyM ?? 5, 2))
    : null;

  return (
    <View style={styles.container}>
      <MapLibreMap style={styles.map} mapStyle={MAP_STYLE_URL}>
        <MapLibreCamera
          center={fusedLatLon ? [fusedLatLon.lon, fusedLatLon.lat] : [0, 0]}
          zoom={DEFAULT_ZOOM}
          duration={300}
        />
        {confidenceCircle && (
          <GeoJSONSource id="dhruvaConfidenceSource" data={confidenceCircle}>
            <Layer
              id="dhruvaConfidenceFill"
              type="fill"
              source="dhruvaConfidenceSource"
              paint={{ 'fill-color': '#1D5FA8', 'fill-opacity': 0.18 }}
            />
            <Layer
              id="dhruvaConfidenceOutline"
              type="line"
              source="dhruvaConfidenceSource"
              paint={{ 'line-color': '#1D5FA8', 'line-width': 1.5, 'line-opacity': 0.6 }}
            />
          </GeoJSONSource>
        )}
        {fusedLatLon && (
          <Marker lngLat={[fusedLatLon.lon, fusedLatLon.lat]} anchor="center">
            <View style={styles.positionDot} />
          </Marker>
        )}
      </MapLibreMap>
      <View style={[styles.hudContainer, { top: insets.top + 8 }]}>
        <SensorHud {...state} />
        <OfflinePackButton fusedLatLon={fusedLatLon} gps={gps} />
      </View>
    </View>
  );
}

function App() {
  return (
    <SafeAreaProvider>
      <StatusBar barStyle="light-content" />
      <AppContent />
    </SafeAreaProvider>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1 },
  map: { flex: 1 },
  positionDot: {
    width: 18,
    height: 18,
    borderRadius: 9,
    backgroundColor: '#1D5FA8',
    borderWidth: 2,
    borderColor: '#FFFFFF',
  },
  hudContainer: {
    position: 'absolute',
    left: 8,
    right: 8,
  },
  hud: {
    backgroundColor: 'rgba(20, 28, 40, 0.85)',
    borderRadius: 10,
    padding: 12,
  },
  hudTitle: {
    color: '#fff',
    fontWeight: '600',
    marginBottom: 6,
    fontSize: 13,
  },
  hudLine: {
    color: '#DDE1E8',
    fontFamily: Platform.select({ android: 'monospace', ios: 'Menlo' }),
    fontSize: 12,
    marginBottom: 2,
  },
  offlineButton: {
    marginTop: 8,
    backgroundColor: 'rgba(29, 95, 168, 0.92)',
    borderRadius: 10,
    padding: 12,
  },
  offlineButtonText: {
    color: '#fff',
    fontFamily: Platform.select({ android: 'monospace', ios: 'Menlo' }),
    fontSize: 12,
    textAlign: 'center',
  },
  hudDivider: {
    marginTop: 6,
    paddingTop: 6,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: 'rgba(255,255,255,0.2)',
  },
});

export default App;
