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
 * Day 3: a zero-velocity-update gate (src/fusion/stationaryGate.ts) fixes
 * a real on-device finding — the speed model reported ~22-24 km/h while
 * the phone was genuinely stationary, a train/test distribution gap
 * (IO-VNBD has no "not in a vehicle at all" examples), not a code bug.
 *
 * Day 4 (this file, now): a visual polish pass on the Google Maps-style
 * driver UI — a small shared color/radius/shadow system (COLORS/RADIUS
 * below) instead of ad hoc values scattered per style, a live pulsing GPS
 * ring on the marker (Animated, loops for as long as the app runs — a
 * standard "you are here, live" affordance), a smooth expand/collapse for
 * the diagnostics panel (LayoutAnimation, safe with the New Architecture
 * already enabled — no legacy UIManager flag needed), and a real progress
 * bar for the offline-pack download instead of just a percentage in text.
 * No behavior changed — every prop/handler here is identical to before.
 *
 * @format
 */

import React from 'react';
import {
  Animated,
  LayoutAnimation,
  Platform,
  StatusBar,
  StyleSheet,
  Text,
  TouchableOpacity,
  UIManager,
  View,
} from 'react-native';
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

// A small shared design system instead of colors/radii repeated ad hoc
// throughout styles — one place to keep the driver UI visually coherent.
const COLORS = {
  accent: '#1976D2',
  accentDeep: '#0F5FB8',
  accentSoft: 'rgba(25, 118, 210, 0.14)',
  ink: '#0F172A',
  inkSoft: '#1E293B',
  slate: '#475569',
  slateSoft: '#64748B',
  slateFaint: '#94A3B8',
  border: '#E2E8F0',
  surface: '#FFFFFF',
  surfaceMuted: '#F1F5F9',
  canvas: '#E8EAED',
  success: '#22A559',
  warn: '#F59E0B',
  danger: '#DC2626',
  hudBg: 'rgba(12, 18, 32, 0.94)',
};
const RADIUS = { sm: 8, md: 12, lg: 16, pill: 999 };

if (Platform.OS === 'android' && UIManager.setLayoutAnimationEnabledExperimental) {
  UIManager.setLayoutAnimationEnabledExperimental(true);
}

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

const SensorHud = React.memo(function SensorHudView({
  accel, gyro, mag, gps, gpsStatus, fused, headingDeg, rawHeadingDeg,
  compassOffsetDeg, setCompassOffsetDeg, uncertaintyM,
  modelStatus, modelVelocityKmh,
}: {
  accel: Vector3 | null;
  gyro: Vector3 | null;
  mag: Vector3 | null;
  gps: GpsFix | null;
  gpsStatus: string;
  fused: { x: number; y: number; v: number } | null;
  headingDeg: number | null;
  rawHeadingDeg: number | null;
  compassOffsetDeg: number;
  setCompassOffsetDeg: (offset: number) => void;
  uncertaintyM: number | null;
  modelStatus: string;
  modelVelocityKmh: number | null;
}) {
  return (
    <View style={styles.hud} pointerEvents="box-none">
      <Text style={styles.hudTitle}>DIAGNOSTICS — live speed model + fusion</Text>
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
        calibrated compass: {headingDeg != null ? `${headingDeg.toFixed(1)}°` : '—'} (offset: {compassOffsetDeg.toFixed(1)}°)
      </Text>
      <Text style={styles.hudLine}>
        raw sensor compass: {rawHeadingDeg != null ? `${rawHeadingDeg.toFixed(1)}°` : '—'}
      </Text>
      {/* Default calibration is a fixed offset (see useDhruvaFusion.ts) —
          these controls stay available as a manual override/escape hatch,
          hidden behind this diagnostics panel, in case the default offset
          is off on whatever phone actually demos this. */}
      <View style={styles.hudBtnRow}>
        <TouchableOpacity
          style={styles.hudBtn}
          onPress={() => setCompassOffsetDeg(compassOffsetDeg - 1)}
        >
          <Text style={styles.hudBtnText}>-1°</Text>
        </TouchableOpacity>
        <TouchableOpacity
          style={styles.hudBtn}
          onPress={() => setCompassOffsetDeg(compassOffsetDeg + 1)}
        >
          <Text style={styles.hudBtnText}>+1°</Text>
        </TouchableOpacity>
        <TouchableOpacity
          style={[styles.hudBtn, styles.hudBtnAccent]}
          onPress={() => {
            if (rawHeadingDeg != null) {
              setCompassOffsetDeg((rawHeadingDeg - 359 + 360) % 360);
            }
          }}
        >
          <Text style={styles.hudBtnText}>🎯 Sync to 359° N</Text>
        </TouchableOpacity>
        <TouchableOpacity
          style={[styles.hudBtn, styles.hudBtnMuted]}
          onPress={() => setCompassOffsetDeg(0)}
        >
          <Text style={styles.hudBtnText}>Reset</Text>
        </TouchableOpacity>
      </View>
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
});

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
      return `Downloading… ${state.percentage.toFixed(0)}% (${state.tileCount} tiles)`;
    case 'complete':
      return `Offline map ready (${state.tileCount} tiles) — tap to redownload`;
    case 'error':
      return `Download failed — tap to retry`;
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
  const isDownloading = state.phase === 'downloading';
  const isError = state.phase === 'error';

  return (
    <TouchableOpacity
      style={[
        styles.offlineButton,
        isError && styles.offlineButtonError,
        state.phase === 'complete' && styles.offlineButtonComplete,
      ]}
      disabled={!center || isDownloading}
      onPress={() => center && download(center)}
      activeOpacity={0.85}
    >
      <Text style={styles.offlineButtonText} numberOfLines={1}>
        {center ? offlinePackStatusLabel(state) : 'Waiting for a position fix…'}
      </Text>
      {isDownloading && (
        <View style={styles.offlineProgressTrack}>
          <View
            style={[
              styles.offlineProgressFill,
              { width: `${Math.max(4, Math.min(100, state.percentage))}%` },
            ]}
          />
        </View>
      )}
    </TouchableOpacity>
  );
}

/** A slow, continuous breathing pulse behind the location puck — a
 * standard "this is you, live" affordance (Google/Apple Maps both use a
 * version of it). Purely decorative: Animated.loop with useNativeDriver,
 * so it costs nothing on the JS thread once started. */
function usePulseAnimation(): Animated.Value {
  const pulse = React.useRef(new Animated.Value(0)).current;
  React.useEffect(() => {
    const loop = Animated.loop(
      Animated.sequence([
        Animated.timing(pulse, { toValue: 1, duration: 1600, useNativeDriver: true }),
        Animated.timing(pulse, { toValue: 0, duration: 0, useNativeDriver: true }),
      ]),
    );
    loop.start();
    return () => loop.stop();
  }, [pulse]);
  return pulse;
}

const DirectionalPointer = React.memo(function DirectionalPointerView({
  headingDeg,
  mapBearing = 0,
}: {
  headingDeg: number | null;
  mapBearing?: number;
}) {
  // Arrow shows real-world heading relative to the rendered map:
  // (headingDeg - mapBearing) keeps the arrow locked to true world direction (stationary on the map)
  // regardless of how the user spins or rotates the map with two fingers.
  const effectiveRotation =
    headingDeg != null ? (headingDeg - mapBearing + 360) % 360 : 0;
  const rotationStr = `${Math.round(effectiveRotation)}deg`;
  const pulse = usePulseAnimation();
  const pulseScale = pulse.interpolate({ inputRange: [0, 1], outputRange: [0.6, 1.9] });
  const pulseOpacity = pulse.interpolate({ inputRange: [0, 0.7, 1], outputRange: [0.35, 0.08, 0] });

  return (
    <View style={styles.pointerContainer}>
      {/* Directional Vision / Forward Beam (Google Maps style) */}
      <View style={[styles.coneWrapper, { transform: [{ rotate: rotationStr }] }]}>
        <View style={styles.headingBeam} />
      </View>

      {/* Live breathing pulse — the "you are here, tracking" affordance */}
      <Animated.View
        style={[
          styles.pulseRing,
          { opacity: pulseOpacity, transform: [{ scale: pulseScale }] },
        ]}
      />

      {/* Core Location Circle with Navigation Arrow */}
      <View style={styles.positionBadge}>
        <View style={[styles.navArrowWrapper, { transform: [{ rotate: rotationStr }] }]}>
          <View style={styles.navArrowHead} />
        </View>
      </View>
    </View>
  );
});

const DriverTopCard = React.memo(function DriverTopCardView({
  fusedSpeedKmh,
  isStationary,
  headingDeg,
  gpsStatus,
  accuracy,
  isInertialOnly,
  gnssAgeSec,
  uncertaintyM,
  onToggleDiagnostics,
  showDiagnostics,
}: {
  fusedSpeedKmh: number;
  isStationary: boolean;
  headingDeg: number | null;
  gpsStatus: string;
  accuracy: number | null;
  isInertialOnly: boolean;
  gnssAgeSec: number | null;
  uncertaintyM: number | null;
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
                { backgroundColor: isStationary ? COLORS.warn : COLORS.success },
              ]}
            />
            <Text style={styles.statusBadgeText}>
              {isStationary ? 'Stopped' : 'Driving'}
            </Text>
          </View>
          <TouchableOpacity onPress={onToggleDiagnostics} activeOpacity={0.7} hitSlop={{ top: 4, bottom: 4 }}>
            <Text style={styles.headingText}>
              🧭 {headingDeg != null ? `${Math.round(headingDeg)}° ${cardinalDirection(headingDeg)}` : 'Aligning…'}
              <Text style={styles.calibratedTag}> · Calibrated</Text>
            </Text>
          </TouchableOpacity>
          {isInertialOnly ? (
            <Text style={styles.inertialOnlyText}>
              GNSS LOST · inertial only{gnssAgeSec != null ? ` · ${Math.round(gnssAgeSec)}s` : ''}
              {uncertaintyM != null ? ` · ±${Math.round(uncertaintyM)}m` : ''}
            </Text>
          ) : (
            <Text style={styles.gpsAccuracyText}>
              GNSS · {gpsStatus === 'live' ? `±${Math.round(accuracy ?? 10)}m` : gpsStatus}
            </Text>
          )}
        </View>

        {/* Diagnostics Button */}
        <TouchableOpacity
          style={[styles.diagToggleBtn, showDiagnostics && styles.diagToggleBtnActive]}
          onPress={onToggleDiagnostics}
          activeOpacity={0.7}
        >
          <Text style={[styles.diagToggleIcon, showDiagnostics && styles.diagToggleIconActive]}>⚙</Text>
          <Text style={[styles.diagToggleText, showDiagnostics && styles.diagToggleTextActive]}>
            {showDiagnostics ? 'Hide' : 'Info'}
          </Text>
        </TouchableOpacity>
      </View>
    </View>
  );
});

function AppContent() {
  const insets = useSafeAreaInsets();
  const state = useDhruvaFusion();
  // isInertialOnly is derived in the hook rather than here — it has to
  // cover both "a fix went stale" and "no fix ever arrived because
  // location was already off at launch", and the second case needs the
  // hook's mount time to judge. See its doc comment in useDhruvaFusion.ts.
  const {
    fusedLatLon, uncertaintyM, gps, headingDeg, fused, modelVelocityKmh,
    gnssAgeSec, isInertialOnly,
  } = state;

  const cameraRef = React.useRef<any>(null);
  const [isFollowingUser, setIsFollowingUser] = React.useState(true);
  const [mapBearing, setMapBearing] = React.useState(0);
  const [showDiagnostics, setShowDiagnostics] = React.useState(false);
  const hasCenteredFirstFix = React.useRef(false);

  const isStationary = !fused || fused.v < 0.25 || (modelVelocityKmh ?? 0) < 1.0;
  const liveSpeed = fused ? fused.v * 3.6 : 0;

  const toggleDiagnostics = () => {
    LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
    setShowDiagnostics(prev => !prev);
  };

  // Auto-center smoothly on first GPS fix. fusedLatLon changes on every
  // fusion tick (10Hz) once a fix exists, so this effect re-runs
  // constantly — the hasCenteredFirstFix guard only lets the *body* run
  // once, but critically only flips to true once flyTo actually succeeds.
  //
  // This is now a secondary, best-effort mechanism — the primary fix for
  // "map stays zoomed out" is the `zoom` prop added to the declarative
  // <MapLibreCamera> binding below (it was missing entirely, so `center`
  // updates panned to the right lat/lon while zoom stayed at
  // initialViewState's 4 forever, an imperceptible pan at that scale).
  // This effect just makes the very first arrival a smooth animated flyTo
  // instead of the plain 250ms ease the declarative binding uses.
  //
  // Guards against a second, deeper race than the outer cameraRef.current
  // check: this library's Camera.js calls flyTo() -> setStop() ->
  // findNodeHandle(nativeRef.current), an *internal* ref separate from
  // cameraRef.current, and throws synchronously
  // ("NativeCameraComponent ref is null, wait for the map being
  // initialized") if that inner native view isn't attached yet — which can
  // be true even when cameraRef.current itself is already non-null. Wrapped
  // in try/catch so that throw doesn't stop hasCenteredFirstFix from
  // staying false (so the next tick's fusedLatLon change retries) and
  // doesn't surface as an unhandled error in a render effect.
  React.useEffect(() => {
    if (fusedLatLon && !hasCenteredFirstFix.current && cameraRef.current) {
      try {
        cameraRef.current.flyTo({
          center: [fusedLatLon.lon, fusedLatLon.lat],
          zoom: DEFAULT_ZOOM,
          duration: 800,
        });
        hasCenteredFirstFix.current = true;
      } catch (err) {
        console.log('[autocenter] flyTo threw, will retry next tick:', (err as Error).message);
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

  // Rebuilding this 48-vertex polygon on every render (the fusion tick
  // updates state ~10x/sec) meant re-allocating it — and handing MapLibre
  // a brand-new GeoJSON object to diff — far more often than the circle
  // visibly changes. Keyed on values rounded to ~0.1m/1e-6° so it only
  // rebuilds when the circle would actually look different.
  const circleLat = fusedLatLon ? Math.round(fusedLatLon.lat * 1e6) / 1e6 : null;
  const circleLon = fusedLatLon ? Math.round(fusedLatLon.lon * 1e6) / 1e6 : null;
  const circleRadius = Math.round(Math.max(uncertaintyM ?? 5, 2) * 10) / 10;
  const confidenceCircle = React.useMemo(
    () =>
      circleLat != null && circleLon != null
        ? makeConfidenceCirclePolygon({ lat: circleLat, lon: circleLon }, circleRadius)
        : null,
    [circleLat, circleLon, circleRadius],
  );

  return (
    <View style={styles.container}>
      <MapLibreMap
        style={styles.map}
        mapStyle={MAP_STYLE_URL}
        onTouchStart={() => setIsFollowingUser(false)}
        onRegionIsChanging={event => {
          if (Number.isFinite(event.nativeEvent.bearing)) {
            setMapBearing(event.nativeEvent.bearing);
          }
        }}
        onRegionDidChange={event => {
          if (Number.isFinite(event.nativeEvent.bearing)) {
            setMapBearing(event.nativeEvent.bearing);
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
          // This zoom prop was missing before — without it, the declarative
          // center-prop updates above still panned the camera to the right
          // lat/lon, but the map stayed at initialViewState's zoom (4, a
          // whole-world view) forever, since nothing else ever set zoom. At
          // zoom 4 a pan to the correct coordinates is visually
          // imperceptible, which is exactly the "map stays zoomed out on
          // India" symptom reported live. The imperative flyTo() in the
          // auto-center effect below was meant to cover this by jumping to
          // DEFAULT_ZOOM once, but depends on the native camera view's
          // internal ref being attached (a separate, deeper ref than
          // cameraRef.current itself, inside this library's Camera.js) —
          // whether or not that race resolves, this declarative zoom
          // ensures the right zoom level is continuously reasserted every
          // time isFollowingUser/fusedLatLon changes, not just once.
          zoom={isFollowingUser && fusedLatLon ? DEFAULT_ZOOM : undefined}
          duration={isFollowingUser ? 250 : 0}
        />
        {confidenceCircle && (
          <GeoJSONSource id="dhruvaConfidenceSource" data={confidenceCircle}>
            <Layer
              id="dhruvaConfidenceFill"
              type="fill"
              source="dhruvaConfidenceSource"
              // Amber while running on inertial only — the growing circle
              // is the honest-uncertainty story, and colour makes the
              // moment GNSS drops unmistakable from across a room.
              paint={{
                'fill-color': isInertialOnly ? COLORS.warn : COLORS.accent,
                'fill-opacity': isInertialOnly ? 0.18 : 0.13,
              }}
            />
            <Layer
              id="dhruvaConfidenceOutline"
              type="line"
              source="dhruvaConfidenceSource"
              paint={{
                'line-color': isInertialOnly ? COLORS.warn : COLORS.accent,
                'line-width': isInertialOnly ? 2 : 1.5,
                'line-opacity': isInertialOnly ? 0.8 : 0.55,
              }}
            />
          </GeoJSONSource>
        )}
        {fusedLatLon && (
          <Marker lngLat={[fusedLatLon.lon, fusedLatLon.lat]} anchor="center">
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
          isInertialOnly={isInertialOnly}
          gnssAgeSec={gnssAgeSec}
          uncertaintyM={uncertaintyM}
          onToggleDiagnostics={toggleDiagnostics}
          showDiagnostics={showDiagnostics}
        />

        {/* Collapsible Telemetry Diagnostics */}
        {showDiagnostics && <SensorHud {...state} />}
      </View>

      {/* Bottom Floating Bar */}
      <View style={[styles.bottomContainer, { bottom: insets.bottom + 16 }]}>
        <View style={styles.bottomBarRow}>
          <View style={styles.bottomBarButtonSlot}>
            <OfflinePackButton fusedLatLon={fusedLatLon} gps={gps} />
          </View>
          <TouchableOpacity
            style={[styles.recenterFab, isFollowingUser && styles.recenterFabActive]}
            onPress={handleRecenter}
            activeOpacity={0.8}
          >
            <Text style={[styles.recenterIcon, isFollowingUser && styles.recenterIconActive]}>⌖</Text>
          </TouchableOpacity>
        </View>
      </View>
    </View>
  );
}

function App() {
  return (
    <SafeAreaProvider>
      <StatusBar barStyle="dark-content" />
      <AppContent />
    </SafeAreaProvider>
  );
}

const styles = StyleSheet.create({
  container: { flex: 1, backgroundColor: COLORS.canvas },
  map: { flex: 1 },

  /* Google Maps style navigation marker */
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
    width: 24,
    height: 24,
    borderRadius: 12,
    backgroundColor: COLORS.accent,
  },
  positionBadge: {
    width: 24,
    height: 24,
    borderRadius: 12,
    backgroundColor: COLORS.surface,
    borderWidth: 2,
    borderColor: COLORS.accent,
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
    borderBottomColor: COLORS.accent,
    marginTop: -2,
  },

  /* Driver friendly top card (Google Maps inspired) */
  topCardContainer: {
    position: 'absolute',
    left: 12,
    right: 12,
  },
  driverCard: {
    backgroundColor: COLORS.surface,
    borderRadius: RADIUS.lg,
    padding: 14,
    shadowColor: '#0B1220',
    shadowOffset: { width: 0, height: 6 },
    shadowOpacity: 0.14,
    shadowRadius: 16,
    elevation: 8,
  },
  driverCardRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
  },
  speedBox: {
    backgroundColor: COLORS.inkSoft,
    borderRadius: RADIUS.md,
    paddingVertical: 8,
    paddingHorizontal: 14,
    alignItems: 'center',
    justifyContent: 'center',
    minWidth: 74,
  },
  speedNumber: {
    color: COLORS.surface,
    fontSize: 26,
    fontWeight: '800',
    lineHeight: 30,
    letterSpacing: -0.5,
  },
  speedUnit: {
    color: COLORS.slateFaint,
    fontSize: 10,
    fontWeight: '700',
    letterSpacing: 0.6,
    textTransform: 'uppercase',
    marginTop: 1,
  },
  statusBox: {
    flex: 1,
    marginHorizontal: 14,
  },
  statusBadgeRow: {
    flexDirection: 'row',
    alignItems: 'center',
    marginBottom: 3,
  },
  statusIndicatorDot: {
    width: 8,
    height: 8,
    borderRadius: 4,
    marginRight: 7,
  },
  statusBadgeText: {
    fontSize: 15,
    fontWeight: '700',
    color: COLORS.ink,
    letterSpacing: -0.2,
  },
  headingText: {
    fontSize: 12.5,
    fontWeight: '600',
    color: COLORS.slate,
    marginBottom: 2,
  },
  calibratedTag: {
    fontSize: 11,
    fontWeight: '700',
    color: COLORS.accent,
  },
  gpsAccuracyText: {
    fontSize: 11,
    color: COLORS.slateSoft,
    fontWeight: '500',
  },
  inertialOnlyText: {
    fontSize: 11,
    color: COLORS.warn,
    fontWeight: '800',
    letterSpacing: 0.3,
  },
  diagToggleBtn: {
    paddingVertical: 8,
    paddingHorizontal: 10,
    borderRadius: RADIUS.sm,
    backgroundColor: COLORS.surfaceMuted,
    alignItems: 'center',
    justifyContent: 'center',
    minWidth: 52,
  },
  diagToggleBtnActive: {
    backgroundColor: COLORS.accentSoft,
  },
  diagToggleIcon: {
    fontSize: 17,
    color: COLORS.slate,
  },
  diagToggleIconActive: {
    color: COLORS.accentDeep,
  },
  diagToggleText: {
    fontSize: 10,
    fontWeight: '700',
    color: COLORS.slate,
    marginTop: 1,
  },
  diagToggleTextActive: {
    color: COLORS.accentDeep,
  },

  /* Collapsible telemetry HUD */
  hud: {
    marginTop: 10,
    backgroundColor: COLORS.hudBg,
    borderRadius: RADIUS.md,
    padding: 14,
  },
  hudTitle: {
    color: COLORS.surface,
    fontWeight: '700',
    marginBottom: 8,
    fontSize: 11,
    letterSpacing: 0.4,
  },
  hudLine: {
    color: '#CBD5E1',
    fontFamily: Platform.select({ android: 'monospace', ios: 'Menlo' }),
    fontSize: 11,
    marginBottom: 3,
    lineHeight: 16,
  },
  hudDivider: {
    marginTop: 5,
    paddingTop: 5,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: 'rgba(255,255,255,0.18)',
  },
  hudBtnRow: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    gap: 6,
    marginVertical: 7,
  },
  hudBtn: {
    backgroundColor: 'rgba(255,255,255,0.08)',
    paddingVertical: 6,
    paddingHorizontal: 10,
    borderRadius: RADIUS.sm,
    borderWidth: 1,
    borderColor: 'rgba(255,255,255,0.12)',
  },
  hudBtnAccent: {
    backgroundColor: COLORS.accent,
    borderColor: COLORS.accent,
  },
  hudBtnMuted: {
    backgroundColor: 'rgba(255,255,255,0.04)',
  },
  hudBtnText: {
    color: COLORS.surface,
    fontSize: 11,
    fontWeight: '700',
  },

  /* Bottom actions */
  bottomContainer: {
    position: 'absolute',
    left: 12,
    right: 12,
  },
  bottomBarRow: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  bottomBarButtonSlot: {
    flex: 1,
    marginRight: 10,
  },
  offlineButton: {
    backgroundColor: COLORS.accent,
    borderRadius: RADIUS.lg,
    paddingVertical: 14,
    paddingHorizontal: 18,
    alignItems: 'center',
    overflow: 'hidden',
    shadowColor: '#0B1220',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.18,
    shadowRadius: 10,
    elevation: 6,
  },
  offlineButtonComplete: {
    backgroundColor: COLORS.success,
  },
  offlineButtonError: {
    backgroundColor: COLORS.danger,
  },
  offlineButtonText: {
    color: COLORS.surface,
    fontWeight: '700',
    fontSize: 14,
    textAlign: 'center',
  },
  offlineProgressTrack: {
    marginTop: 8,
    width: '100%',
    height: 4,
    borderRadius: 2,
    backgroundColor: 'rgba(255,255,255,0.28)',
    overflow: 'hidden',
  },
  offlineProgressFill: {
    height: '100%',
    borderRadius: 2,
    backgroundColor: COLORS.surface,
  },
  recenterFab: {
    width: 54,
    height: 54,
    borderRadius: RADIUS.pill,
    backgroundColor: COLORS.surface,
    justifyContent: 'center',
    alignItems: 'center',
    shadowColor: '#0B1220',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.2,
    shadowRadius: 10,
    elevation: 7,
    borderWidth: 1,
    borderColor: COLORS.border,
  },
  recenterFabActive: {
    backgroundColor: COLORS.accentSoft,
    borderColor: COLORS.accent,
  },
  recenterIcon: {
    fontSize: 24,
    color: COLORS.slate,
    fontWeight: '600',
  },
  recenterIconActive: {
    color: COLORS.accentDeep,
  },
});

export default App;
