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
<<<<<<< HEAD
        heading: {headingDeg != null ? `${headingDeg.toFixed(1)}°` : '—'}
      </Text>
      <Text style={styles.hudLine}>
=======
        calibrated compass: {headingDeg != null ? `${headingDeg.toFixed(1)}°` : '—'} (offset: {state.compassOffsetDeg?.toFixed(1) ?? 0}°)
      </Text>
      <Text style={styles.hudLine}>
        raw sensor compass: {state.rawHeadingDeg != null ? `${state.rawHeadingDeg.toFixed(1)}°` : '—'}
      </Text>
      <View style={styles.hudBtnRow}>
        <TouchableOpacity
          style={styles.hudBtn}
          onPress={() => state.setCompassOffsetDeg((state.compassOffsetDeg ?? 8) - 1)}
        >
          <Text style={styles.hudBtnText}>-1°</Text>
        </TouchableOpacity>
        <TouchableOpacity
          style={styles.hudBtn}
          onPress={() => state.setCompassOffsetDeg((state.compassOffsetDeg ?? 8) + 1)}
        >
          <Text style={styles.hudBtnText}>+1°</Text>
        </TouchableOpacity>
        <TouchableOpacity
          style={[styles.hudBtn, { backgroundColor: '#1976D2' }]}
          onPress={() => {
            if (state.rawHeadingDeg != null) {
              state.setCompassOffsetDeg((state.rawHeadingDeg - 359 + 360) % 360);
            }
          }}
        >
          <Text style={styles.hudBtnText}>🎯 Sync to 359° N</Text>
        </TouchableOpacity>
        <TouchableOpacity
          style={[styles.hudBtn, { backgroundColor: '#475569' }]}
          onPress={() => state.setCompassOffsetDeg(0)}
        >
          <Text style={styles.hudBtnText}>Reset</Text>
        </TouchableOpacity>
      </View>
      <Text style={styles.hudLine}>
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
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

<<<<<<< HEAD
function AppContent() {
  const insets = useSafeAreaInsets();
  const state = useDhruvaFusion();
  const { fusedLatLon, uncertaintyM, gps } = state;
=======
function DirectionalPointer({
  headingDeg,
  mapBearing,
}: {
  headingDeg: number | null;
  mapBearing: number;
}) {
  // Compensate for map rotation so pointer stays aligned with real road direction
  const effectiveRotation =
    headingDeg != null
      ? Math.round((headingDeg - mapBearing + 360) % 360)
      : 0;
  const rotationStr = `${effectiveRotation}deg`;

  return (
    <View style={styles.pointerContainer}>
      {/* Directional Vision / Forward Beam (Google Maps style) */}
      <View style={[styles.coneWrapper, { transform: [{ rotate: rotationStr }] }]}>
        <View style={styles.headingBeam} />
      </View>

      {/* Radar Pulse Halo */}
      <View style={styles.pulseRing} />

      {/* Core Location Circle with Navigation Arrow */}
      <View style={styles.positionBadge}>
        <View style={[styles.navArrowWrapper, { transform: [{ rotate: rotationStr }] }]}>
          <View style={styles.navArrowHead} />
        </View>
      </View>
    </View>
  );
}

function DriverTopCard({
  fusedSpeedKmh,
  isStationary,
  headingDeg,
  gpsStatus,
  accuracy,
  onToggleDiagnostics,
  showDiagnostics,
}: {
  fusedSpeedKmh: number;
  isStationary: boolean;
  headingDeg: number | null;
  gpsStatus: string;
  accuracy: number | null;
  onToggleDiagnostics: () => void;
  showDiagnostics: boolean;
}) {
  const cardinalDirection = (deg: number | null) => {
    if (deg == null) return '—';
    const dirs = ['N', 'NE', 'E', 'SE', 'S', 'SW', 'W', 'NW'];
    return dirs[Math.round(((deg % 360) / 45)) % 8];
  };

  return (
    <View style={styles.driverCard}>
      <View style={styles.driverCardRow}>
        {/* Speedometer */}
        <View style={styles.speedBox}>
          <Text style={styles.speedNumber}>
            {isStationary ? '0' : Math.round(fusedSpeedKmh)}
          </Text>
          <Text style={styles.speedUnit}>km/h</Text>
        </View>

        {/* Status & Navigation Info */}
        <View style={styles.statusBox}>
          <View style={styles.statusBadgeRow}>
            <View
              style={[
                styles.statusIndicatorDot,
                { backgroundColor: isStationary ? '#FF9800' : '#4CAF50' },
              ]}
            />
            <Text style={styles.statusBadgeText}>
              {isStationary ? '🅿️ Stopped' : '🟢 Driving'}
            </Text>
          </View>
          <TouchableOpacity onPress={onToggleDiagnostics} activeOpacity={0.7}>
            <Text style={styles.headingText}>
              🧭 {headingDeg != null ? `${Math.round(headingDeg)}° ${cardinalDirection(headingDeg)}` : 'Aligning...'}
              <Text style={styles.calibratedTag}> • Calibrated</Text>
            </Text>
          </TouchableOpacity>
          <Text style={styles.gpsAccuracyText}>
            GPS: {gpsStatus === 'live' ? `±${Math.round(accuracy ?? 10)}m` : gpsStatus}
          </Text>
        </View>

        {/* Diagnostics Button */}
        <TouchableOpacity
          style={[styles.diagToggleBtn, showDiagnostics && styles.diagToggleBtnActive]}
          onPress={onToggleDiagnostics}
          activeOpacity={0.7}
        >
          <Text style={styles.diagToggleIcon}>⚙️</Text>
          <Text style={styles.diagToggleText}>
            {showDiagnostics ? 'Hide' : 'Info'}
          </Text>
        </TouchableOpacity>
      </View>
    </View>
  );
}

function AppContent() {
  const insets = useSafeAreaInsets();
  const state = useDhruvaFusion();
  const { fusedLatLon, uncertaintyM, gps, headingDeg, fused, modelVelocityKmh } = state;

  const cameraRef = React.useRef<any>(null);
  const [isFollowingUser, setIsFollowingUser] = React.useState(true);
  const [mapBearing, setMapBearing] = React.useState(0);
  const [showDiagnostics, setShowDiagnostics] = React.useState(false);
  const hasCenteredFirstFix = React.useRef(false);

  const isStationary = !fused || fused.v < 0.25 || (modelVelocityKmh ?? 0) < 1.0;
  const liveSpeed = fused ? fused.v * 3.6 : 0;

  // Auto-center smoothly on first GPS fix
  React.useEffect(() => {
    if (fusedLatLon && !hasCenteredFirstFix.current) {
      hasCenteredFirstFix.current = true;
      if (cameraRef.current && typeof cameraRef.current.flyTo === 'function') {
        cameraRef.current.flyTo({
          center: [fusedLatLon.lon, fusedLatLon.lat],
          zoom: DEFAULT_ZOOM,
          duration: 800,
        });
      }
    }
  }, [fusedLatLon]);

  const handleRecenter = () => {
    setIsFollowingUser(true);
    if (fusedLatLon && cameraRef.current) {
      if (typeof cameraRef.current.easeTo === 'function') {
        cameraRef.current.easeTo({
          center: [fusedLatLon.lon, fusedLatLon.lat],
          zoom: DEFAULT_ZOOM,
          duration: 500,
        });
      } else if (typeof cameraRef.current.flyTo === 'function') {
        cameraRef.current.flyTo({
          center: [fusedLatLon.lon, fusedLatLon.lat],
          zoom: DEFAULT_ZOOM,
          duration: 500,
        });
      }
    }
  };
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)

  const confidenceCircle = fusedLatLon
    ? makeConfidenceCirclePolygon(fusedLatLon, Math.max(uncertaintyM ?? 5, 2))
    : null;

  return (
    <View style={styles.container}>
<<<<<<< HEAD
      <MapLibreMap style={styles.map} mapStyle={MAP_STYLE_URL}>
        <MapLibreCamera
          center={fusedLatLon ? [fusedLatLon.lon, fusedLatLon.lat] : [0, 0]}
          zoom={DEFAULT_ZOOM}
          duration={300}
=======
      <MapLibreMap
        style={styles.map}
        mapStyle={MAP_STYLE_URL}
        onTouchStart={() => setIsFollowingUser(false)}
        onCameraChanged={(e: any) => {
          if (e?.properties?.heading !== undefined) {
            setMapBearing(e.properties.heading);
          }
        }}
      >
        <MapLibreCamera
          ref={cameraRef}
          initialViewState={{
            center: [78.9629, 20.5937],
            zoom: 4,
          }}
          center={
            isFollowingUser && fusedLatLon
              ? [fusedLatLon.lon, fusedLatLon.lat]
              : undefined
          }
          duration={isFollowingUser ? 250 : 0}
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
        />
        {confidenceCircle && (
          <GeoJSONSource id="dhruvaConfidenceSource" data={confidenceCircle}>
            <Layer
              id="dhruvaConfidenceFill"
              type="fill"
              source="dhruvaConfidenceSource"
<<<<<<< HEAD
              paint={{ 'fill-color': '#1D5FA8', 'fill-opacity': 0.18 }}
=======
              paint={{ 'fill-color': '#1976D2', 'fill-opacity': 0.15 }}
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
            />
            <Layer
              id="dhruvaConfidenceOutline"
              type="line"
              source="dhruvaConfidenceSource"
<<<<<<< HEAD
              paint={{ 'line-color': '#1D5FA8', 'line-width': 1.5, 'line-opacity': 0.6 }}
=======
              paint={{ 'line-color': '#1976D2', 'line-width': 1.5, 'line-opacity': 0.5 }}
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
            />
          </GeoJSONSource>
        )}
        {fusedLatLon && (
          <Marker lngLat={[fusedLatLon.lon, fusedLatLon.lat]} anchor="center">
<<<<<<< HEAD
            <View style={styles.positionDot} />
          </Marker>
        )}
      </MapLibreMap>
      <View style={[styles.hudContainer, { top: insets.top + 8 }]}>
        <SensorHud {...state} />
        <OfflinePackButton fusedLatLon={fusedLatLon} gps={gps} />
=======
            <DirectionalPointer headingDeg={headingDeg} mapBearing={mapBearing} />
          </Marker>
        )}
      </MapLibreMap>

      {/* Top Navigation Card (Google Maps Driver View) */}
      <View style={[styles.topCardContainer, { top: insets.top + 8 }]}>
        <DriverTopCard
          fusedSpeedKmh={liveSpeed}
          isStationary={isStationary}
          headingDeg={headingDeg}
          gpsStatus={state.gpsStatus}
          accuracy={gps?.accuracy ?? null}
          onToggleDiagnostics={() => setShowDiagnostics(prev => !prev)}
          showDiagnostics={showDiagnostics}
        />

        {/* Collapsible Telemetry Diagnostics */}
        {showDiagnostics && <SensorHud {...state} />}
      </View>

      {/* Bottom Floating Bar */}
      <View style={[styles.bottomContainer, { bottom: insets.bottom + 16 }]}>
        <View style={styles.bottomBarRow}>
          <View style={{ flex: 1, marginRight: 10 }}>
            <OfflinePackButton fusedLatLon={fusedLatLon} gps={gps} />
          </View>
          <TouchableOpacity
            style={[styles.recenterFab, isFollowingUser && styles.recenterFabActive]}
            onPress={handleRecenter}
            activeOpacity={0.8}
          >
            <Text style={styles.recenterIcon}>🎯</Text>
          </TouchableOpacity>
        </View>
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
      </View>
    </View>
  );
}

function App() {
  return (
    <SafeAreaProvider>
<<<<<<< HEAD
      <StatusBar barStyle="light-content" />
=======
      <StatusBar barStyle="dark-content" />
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
      <AppContent />
    </SafeAreaProvider>
  );
}

const styles = StyleSheet.create({
<<<<<<< HEAD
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
=======
  container: { flex: 1, backgroundColor: '#E8EAED' },
  map: { flex: 1 },

  /* Google Maps Style Navigation Marker */
  pointerContainer: {
    width: 80,
    height: 80,
    justifyContent: 'center',
    alignItems: 'center',
  },
  coneWrapper: {
    position: 'absolute',
    width: 80,
    height: 80,
    justifyContent: 'flex-start',
    alignItems: 'center',
  },
  headingBeam: {
    width: 0,
    height: 0,
    borderLeftWidth: 22,
    borderRightWidth: 22,
    borderTopWidth: 36,
    borderLeftColor: 'transparent',
    borderRightColor: 'transparent',
    borderTopColor: 'rgba(25, 118, 210, 0.38)',
    transform: [{ rotate: '180deg' }],
  },
  pulseRing: {
    position: 'absolute',
    width: 38,
    height: 38,
    borderRadius: 19,
    backgroundColor: 'rgba(25, 118, 210, 0.20)',
  },
  positionBadge: {
    width: 24,
    height: 24,
    borderRadius: 12,
    backgroundColor: '#FFFFFF',
    borderWidth: 2,
    borderColor: '#1976D2',
    justifyContent: 'center',
    alignItems: 'center',
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 2 },
    shadowOpacity: 0.3,
    shadowRadius: 4,
    elevation: 6,
  },
  navArrowWrapper: {
    width: 24,
    height: 24,
    justifyContent: 'center',
    alignItems: 'center',
  },
  navArrowHead: {
    width: 0,
    height: 0,
    borderLeftWidth: 5,
    borderRightWidth: 5,
    borderBottomWidth: 10,
    borderLeftColor: 'transparent',
    borderRightColor: 'transparent',
    borderBottomColor: '#1976D2',
    marginTop: -2,
  },

  /* Driver Friendly Top Card (Google Maps inspired) */
  topCardContainer: {
    position: 'absolute',
    left: 12,
    right: 12,
  },
  driverCard: {
    backgroundColor: '#FFFFFF',
    borderRadius: 16,
    padding: 12,
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 3 },
    shadowOpacity: 0.18,
    shadowRadius: 8,
    elevation: 6,
    borderWidth: 1,
    borderColor: '#E0E0E0',
  },
  driverCardRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  speedBox: {
    backgroundColor: '#1E293B',
    borderRadius: 12,
    paddingVertical: 6,
    paddingHorizontal: 12,
    alignItems: 'center',
    justifyContent: 'center',
    minWidth: 70,
  },
  speedNumber: {
    color: '#FFFFFF',
    fontSize: 24,
    fontWeight: '800',
    lineHeight: 28,
  },
  speedUnit: {
    color: '#94A3B8',
    fontSize: 10,
    fontWeight: '700',
    textTransform: 'uppercase',
  },
  statusBox: {
    flex: 1,
    marginHorizontal: 12,
  },
  statusBadgeRow: {
    flexDirection: 'row',
    alignItems: 'center',
    marginBottom: 2,
  },
  statusIndicatorDot: {
    width: 8,
    height: 8,
    borderRadius: 4,
    marginRight: 6,
  },
  statusBadgeText: {
    fontSize: 14,
    fontWeight: '700',
    color: '#1E293B',
  },
  headingText: {
    fontSize: 12,
    fontWeight: '600',
    color: '#475569',
  },
  gpsAccuracyText: {
    fontSize: 11,
    color: '#64748B',
  },
  diagToggleBtn: {
    paddingVertical: 6,
    paddingHorizontal: 8,
    borderRadius: 8,
    backgroundColor: '#F1F5F9',
    alignItems: 'center',
    justifyContent: 'center',
  },
  diagToggleBtnActive: {
    backgroundColor: '#E2E8F0',
  },
  diagToggleIcon: {
    fontSize: 16,
  },
  diagToggleText: {
    fontSize: 10,
    fontWeight: '600',
    color: '#475569',
  },

  /* Collapsible Telemetry HUD */
  hud: {
    marginTop: 8,
    backgroundColor: 'rgba(15, 23, 42, 0.92)',
    borderRadius: 12,
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
    padding: 12,
  },
  hudTitle: {
    color: '#fff',
<<<<<<< HEAD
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
=======
    fontWeight: '700',
    marginBottom: 6,
    fontSize: 12,
  },
  hudLine: {
    color: '#CBD5E1',
    fontFamily: Platform.select({ android: 'monospace', ios: 'Menlo' }),
    fontSize: 11,
    marginBottom: 2,
  },
  hudDivider: {
    marginTop: 4,
    paddingTop: 4,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: 'rgba(255,255,255,0.2)',
  },
  hudBtnRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 6,
    marginVertical: 6,
  },
  hudBtn: {
    backgroundColor: '#334155',
    paddingVertical: 5,
    paddingHorizontal: 9,
    borderRadius: 6,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.15)',
  },
  hudBtnText: {
    color: '#FFFFFF',
    fontSize: 11,
    fontWeight: '700',
  },
  calibratedTag: {
    fontSize: 11,
    fontWeight: '700',
    color: '#1976D2',
  },

  /* Bottom Actions */
  bottomContainer: {
    position: 'absolute',
    left: 12,
    right: 12,
  },
  bottomBarRow: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  offlineButton: {
    backgroundColor: '#1976D2',
    borderRadius: 14,
    paddingVertical: 14,
    paddingHorizontal: 16,
    alignItems: 'center',
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 3 },
    shadowOpacity: 0.2,
    shadowRadius: 5,
    elevation: 5,
  },
  offlineButtonText: {
    color: '#FFFFFF',
    fontWeight: '700',
    fontSize: 14,
    textAlign: 'center',
  },
  recenterFab: {
    width: 52,
    height: 52,
    borderRadius: 26,
    backgroundColor: '#FFFFFF',
    justifyContent: 'center',
    alignItems: 'center',
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 3 },
    shadowOpacity: 0.25,
    shadowRadius: 5,
    elevation: 6,
    borderWidth: 1,
    borderColor: '#E2E8F0',
  },
  recenterFabActive: {
    backgroundColor: '#EFF6FF',
    borderColor: '#1976D2',
  },
  recenterIcon: {
    fontSize: 22,
  },
>>>>>>> 1f43500 (fix(compass): align heading to 359° system compass, Google Maps driver UI, and UKF stationary gate)
});

export default App;
