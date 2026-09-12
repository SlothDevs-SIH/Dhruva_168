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
  RasterSource,
} from '@maplibre/maplibre-react-native';
import {
  useDhruvaFusion,
  localXYToLatLon,
  Vector3,
  GpsFix,
  LatLon,
} from './src/useDhruvaFusion';
import { useOfflineMapPack, OfflinePackUiState } from './src/offline/offlinePack';
import { LanguageProvider, useLanguage } from './src/i18n/LanguageContext';
import { LanguageSelectorModal } from './src/i18n/LanguageSelectorModal';
import type { TranslationStrings } from './src/i18n/translations';
import { GoogleMapsSearchBar } from './src/navigation/SearchBar';
import { Destination, RouteData, fetchRoute, snapToRoute, snapToNearestRoad } from './src/navigation/routing';
import { ThemeProvider, useTheme, ThemeColors } from './src/theme/ThemeContext';
import { SideMenu } from './src/navigation/SideMenu';

// A small shared design system instead of colors/radii repeated ad hoc
// throughout styles — one place to keep the driver UI visually coherent.
// Removed static COLORS. Theme Context handles colors.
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
const DARK_MAP_STYLE_URL = 'https://basemaps.cartocdn.com/gl/dark-matter-gl-style/style.json';

// Non-casing, non-rail line layers from the OpenFreeMap Liberty style's
// "transportation" source layer (checked directly against the style JSON at
// MAP_STYLE_URL) — used to pull real road geometry straight out of the
// already-rendered map for general "snap the marker to the nearest road"
// display, without a selected destination/route to anchor against. Casing
// layers are excluded because they're the same underlying geometry as their
// non-casing counterpart (just a wider outline drawn behind it), so
// including both would only return duplicate segments.
const ROAD_LAYER_IDS = [
  'road_motorway_link', 'road_service_track', 'road_link', 'road_minor',
  'road_secondary_tertiary', 'road_trunk_primary', 'road_motorway', 'road_path_pedestrian',
  'bridge_motorway_link', 'bridge_service_track', 'bridge_link', 'bridge_street',
  'bridge_secondary_tertiary', 'bridge_trunk_primary', 'bridge_motorway', 'bridge_path_pedestrian',
  'tunnel_motorway_link', 'tunnel_service_track', 'tunnel_link', 'tunnel_minor',
  'tunnel_secondary_tertiary', 'tunnel_trunk_primary', 'tunnel_motorway', 'tunnel_path_pedestrian',
];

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
  uncertaintyM, modelStatus, modelVelocityKmh, t,
}: {
  accel: Vector3 | null;
  gyro: Vector3 | null;
  mag: Vector3 | null;
  gps: GpsFix | null;
  gpsStatus: string;
  fused: { x: number; y: number; v: number } | null;
  headingDeg: number | null;
  rawHeadingDeg: number | null;
  uncertaintyM: number | null;
  modelStatus: string;
  modelVelocityKmh: number | null;
  t: TranslationStrings;
}) {
  const { colors } = useTheme();
  const styles = React.useMemo(() => createStyles(colors), [colors]);

  return (
    <View style={styles.hud} pointerEvents="box-none">
      <Text style={styles.hudTitle}>{t.diagnosticsTitle}</Text>
      <HudRow label={t.accel} v={accel} />
      <HudRow label={t.gyro} v={gyro} />
      <HudRow label={t.mag} v={mag} />
      <Text style={styles.hudLine}>
        gps [{gpsStatus}]{' '}
        {gps
          ? `${gps.lat.toFixed(5)}, ${gps.lon.toFixed(5)} ±${gps.accuracy.toFixed(0)}m`
          : ''}
      </Text>
      <Text style={[styles.hudLine, styles.hudDivider]}>
        {t.speedModel} [{modelStatus}]{' '}
        {modelVelocityKmh != null ? `${modelVelocityKmh.toFixed(1)} km/h` : ''}
      </Text>
      <Text style={styles.hudLine}>
        {t.calibratedCompass}: {headingDeg != null ? `${headingDeg.toFixed(1)}°` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        {t.rawCompass}: {rawHeadingDeg != null ? `${rawHeadingDeg.toFixed(1)}°` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        {t.fusedPos}: {fused ? `${fused.x.toFixed(1)}m, ${fused.y.toFixed(1)}m` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        {t.fusedSpeed}: {fused ? `${(fused.v * 3.6).toFixed(1)} km/h` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        {t.confidenceRadius}: {uncertaintyM != null ? `${uncertaintyM.toFixed(1)}m` : '—'}
      </Text>
    </View>
  );
});

function HudRow({ label, v }: { label: string; v: Vector3 | null }) {
  const { colors } = useTheme();
  const styles = React.useMemo(() => createStyles(colors), [colors]);
  return (
    <Text style={styles.hudLine}>
      {label}: {v ? `${v.x.toFixed(2)}, ${v.y.toFixed(2)}, ${v.z.toFixed(2)}` : '—'}
    </Text>
  );
}

function offlinePackStatusLabel(state: OfflinePackUiState, t: TranslationStrings): string {
  switch (state.phase) {
    case 'idle':
      return t.downloadOfflineMap;
    case 'downloading':
      return `${t.downloading} ${state.percentage.toFixed(0)}% (${state.tileCount} ${t.tiles})`;
    case 'complete':
      return `${t.offlineReady} (${state.tileCount} ${t.tiles}) — ${t.tapToRedownload}`;
    case 'error':
      return `${t.downloadFailed} — ${t.tapToRetry}`;
  }
}

function OfflinePackButton({
  fusedLatLon,
  gps,
  t,
}: {
  fusedLatLon: LatLon | null;
  gps: GpsFix | null;
  t: TranslationStrings;
}) {
  const { state, download } = useOfflineMapPack(MAP_STYLE_URL);
  const center = fusedLatLon ?? (gps ? { lat: gps.lat, lon: gps.lon } : null);
  const isDownloading = state.phase === 'downloading';
  const isError = state.phase === 'error';

  const { colors } = useTheme();
  const styles = React.useMemo(() => createStyles(colors), [colors]);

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
        {center ? offlinePackStatusLabel(state, t) : t.waitingPositionFix}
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
  const { colors } = useTheme();
  const styles = React.useMemo(() => createStyles(colors), [colors]);

  const effectiveRotation =
    headingDeg != null ? (headingDeg - mapBearing + 180 + 360) % 360 : 0;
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
  t,
  cardinalDirection,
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
  t: TranslationStrings;
  cardinalDirection: (deg: number | null) => string;
}) {
  const { colors } = useTheme();
  const styles = React.useMemo(() => createStyles(colors), [colors]);

  return (
    <View style={styles.driverCard}>
      <View style={styles.driverCardRow}>
        {/* Speedometer */}
        <View style={styles.speedBox}>
          <Text style={styles.speedNumber}>
            {isStationary ? '0' : Math.round(fusedSpeedKmh)}
          </Text>
          <Text style={styles.speedUnit}>{t.speedUnit}</Text>
        </View>

        {/* Status & Navigation Info */}
        <View style={styles.statusBox}>
          <View style={styles.statusBadgeRow}>
            <View
              style={[
                styles.statusIndicatorDot,
                { backgroundColor: isStationary ? colors.warn : colors.success },
              ]}
            />
            <Text style={styles.statusBadgeText}>
              {isStationary ? t.stopped : t.driving}
            </Text>
          </View>
          <TouchableOpacity onPress={onToggleDiagnostics} activeOpacity={0.7} hitSlop={{ top: 4, bottom: 4 }}>
            <Text style={styles.headingText}>
              🧭 {headingDeg != null ? `${Math.round(headingDeg)}° ${cardinalDirection(headingDeg)}` : t.aligning}
              <Text style={styles.calibratedTag}> · {t.calibrated}</Text>
            </Text>
          </TouchableOpacity>
          {isInertialOnly ? (
            <Text style={styles.inertialOnlyText}>
              {t.gnssLostInertial}{gnssAgeSec != null ? ` · ${Math.round(gnssAgeSec)}s` : ''}
              {uncertaintyM != null ? ` · ±${Math.round(uncertaintyM)}m` : ''}
            </Text>
          ) : (
            <Text style={styles.gpsAccuracyText}>
              {t.gnssLive} · {gpsStatus === 'live' ? `±${Math.round(accuracy ?? 10)}m` : gpsStatus}
            </Text>
          )}
        </View>

        {/* Removed Language Switcher from here */}
        <View style={styles.topActionsCol}>
          <TouchableOpacity
            style={[styles.diagToggleBtn, showDiagnostics && styles.diagToggleBtnActive]}
            onPress={onToggleDiagnostics}
            activeOpacity={0.7}
          >
            <Text style={[styles.diagToggleIcon, showDiagnostics && styles.diagToggleIconActive]}>⚙</Text>
            <Text style={[styles.diagToggleText, showDiagnostics && styles.diagToggleTextActive]}>
              {showDiagnostics ? t.hide : t.info}
            </Text>
          </TouchableOpacity>
        </View>
      </View>
    </View>
  );
});

function AppContent() {
  const insets = useSafeAreaInsets();
  const { t, cardinalDirection, language } = useLanguage();
  const [showLanguageModal, setShowLanguageModal] = React.useState(false);
  const [isMenuOpen, setIsMenuOpen] = React.useState(false);
  const [isManualLocationMode, setIsManualLocationMode] = React.useState(false);

  const { colors, mapViewMode, isDarkMode } = useTheme();
  const styles = React.useMemo(() => createStyles(colors), [colors]);

  const state = useDhruvaFusion();
  // isInertialOnly is derived in the hook rather than here — it has to
  // cover both "a fix went stale" and "no fix ever arrived because
  // location was already off at launch", and the second case needs the
  // hook's mount time to judge. See its doc comment in useDhruvaFusion.ts.
  const {
    fusedLatLon, uncertaintyM, gps, headingDeg, fused,
    gnssAgeSec, isInertialOnly, gpsNeverFixedTimeout, setManualOrigin,
  } = state;

  const cameraRef = React.useRef<any>(null);
  const mapRef = React.useRef<any>(null);
  const [isFollowingUser, setIsFollowingUser] = React.useState(true);
  const [mapBearing, setMapBearing] = React.useState(0);
  const [showDiagnostics, setShowDiagnostics] = React.useState(false);
  const hasCenteredFirstFix = React.useRef(false);

  // Real bug (2026-09-08, live report): with no destination/route selected,
  // there was no road geometry to snap the marker to at all, so ordinary
  // GPS/dead-reckoning position error (routinely 10-30m on a phone) made the
  // marker visibly cut through buildings — "always show me on the road"
  // shouldn't require an active route. Pull real road geometry straight out
  // of the map's own already-rendered style (works offline too, same as the
  // map itself) and keep it refreshed as the view changes.
  const [nearbyRoadLines, setNearbyRoadLines] = React.useState<[number, number][][]>([]);
  const wasSnappedToRoadRef = React.useRef(false);

  React.useEffect(() => {
    let cancelled = false;
    const fetchNearbyRoads = async () => {
      if (!mapRef.current) return;
      try {
        const features = await mapRef.current.queryRenderedFeatures({ layers: ROAD_LAYER_IDS });
        if (cancelled) return;
        const lines: [number, number][][] = [];
        for (const feature of features ?? []) {
          const geom = feature?.geometry;
          if (!geom) continue;
          if (geom.type === 'LineString') {
            lines.push(geom.coordinates);
          } else if (geom.type === 'MultiLineString') {
            for (const line of geom.coordinates) {
              lines.push(line);
            }
          }
        }
        setNearbyRoadLines(lines);
      } catch (err) {
        console.log('[roadSnap] queryRenderedFeatures failed:', (err as Error).message);
      }
    };
    fetchNearbyRoads();
    const interval = setInterval(fetchNearbyRoads, 3000);
    return () => {
      cancelled = true;
      clearInterval(interval);
    };
  }, []);

  // Active Navigation Route state (persists across GPS loss in dead-reckoning)
  const [activeRoute, setActiveRoute] = React.useState<RouteData | null>(null);
  const [, setIsCalculatingRoute] = React.useState(false);

  // Route-snapping continuity: which route segment we last matched, and
  // whether we're currently snapped. Reset whenever the active route itself
  // changes (a new destination, or exiting navigation) so a stale hint from
  // a previous route never leaks into the next one.
  const lastRouteSegmentRef = React.useRef<number | null>(null);
  const wasSnappedRef = React.useRef(false);
  React.useEffect(() => {
    lastRouteSegmentRef.current = null;
    wasSnappedRef.current = false;
  }, [activeRoute]);

  const handleSelectDestination = async (dest: Destination) => {
    if (!fusedLatLon) return;
    setIsCalculatingRoute(true);
    const route = await fetchRoute(fusedLatLon.lat, fusedLatLon.lon, dest);
    setActiveRoute(route);
    setIsCalculatingRoute(false);
    if (cameraRef.current) {
      try {
        cameraRef.current.flyTo({
          center: [fusedLatLon.lon, fusedLatLon.lat],
          zoom: 16,
          duration: 800,
        });
      } catch { }
    }
  };

  const handleExitRoute = () => {
    setActiveRoute(null);
  };

  // Keyed off the FUSED velocity only. Two earlier terms were removed:
  // `(modelVelocityKmh ?? 0) < 1.0` meant the card read "Stopped" with the
  // speedometer pinned to 0 for the first ~10s of every session (the model
  // reports null until its 100-sample window fills, and `?? 0` made that
  // read as stopped), and it gated on the raw model observation rather
  // than the filter's output — so with the model's ~13.5 km/h MAE, a
  // single sub-1km/h tick would blank the speedometer to 0 at up to 10Hz
  // while genuinely driving at 40. The fused velocity is the filter's
  // considered estimate and is what the speedometer displays, so it's
  // what the moving/stopped badge should agree with.
  const isStationary = !fused || fused.v < 0.25;
  const liveSpeed = fused ? fused.v * 3.6 : 0;

  const toggleDiagnostics = () => {
    LayoutAnimation.configureNext(LayoutAnimation.Presets.easeInEaseOut);
    setShowDiagnostics(prev => !prev);
  };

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
    if (displayLatLon && cameraRef.current) {
      if (typeof cameraRef.current.easeTo === 'function') {
        cameraRef.current.easeTo({
          center: [displayLatLon.lon, displayLatLon.lat],
          zoom: DEFAULT_ZOOM,
          duration: 500,
        });
      } else if (typeof cameraRef.current.flyTo === 'function') {
        cameraRef.current.flyTo({
          center: [displayLatLon.lon, displayLatLon.lat],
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

  // While actively navigating, snap the DISPLAYED position onto the route's
  // road geometry so the marker (and camera) reads as "on the road" instead
  // of visibly drifting off it from ordinary GPS jitter / dead-reckoning
  // drift. This only affects what's rendered — the confidence circle above
  // still uses the raw fusedLatLon, so uncertainty stays honest. Falls back
  // to the raw position if snapping fails (e.g. a real detour off-route).
  //
  // Not memoized: fusedLatLon changes on essentially every fusion tick
  // (~10Hz) anyway, so a useMemo here would recompute every time regardless
  // — and this needs to mutate lastRouteSegmentRef/wasSnappedRef as it goes
  // (see snapToRoute's hintIndex doc comment for why: it keeps the match
  // anchored to the previously-matched segment instead of re-scanning the
  // whole route and risking a jump to an unrelated nearby part of it).
  //
  // The snap-in/snap-out thresholds are deliberately different (hysteresis):
  // once snapped, a bigger wobble is tolerated before falling back to the
  // raw position, so jitter that hovers right around the boundary doesn't
  // flicker the marker between "on the road" and "off the road" every tick.
  let displayLatLon: { lat: number; lon: number } | null = null;
  if (fusedLatLon) {
    if (activeRoute) {
      const threshold = wasSnappedRef.current ? 60 : 35;
      const snapped = snapToRoute(
        fusedLatLon,
        activeRoute.coordinates,
        threshold,
        lastRouteSegmentRef.current ?? undefined,
      );
      if (snapped) {
        lastRouteSegmentRef.current = snapped.segmentIndex;
        wasSnappedRef.current = true;
        displayLatLon = { lat: snapped.lat, lon: snapped.lon };
      } else {
        wasSnappedRef.current = false;
        displayLatLon = fusedLatLon;
      }
    } else {
      // No destination selected: no single route polyline to anchor
      // against, but we can still snap to whatever real road geometry is
      // currently on screen (see nearbyRoadLines above) instead of showing
      // raw, ungrounded position error cutting through buildings.
      const threshold = wasSnappedToRoadRef.current ? 45 : 25;
      const snapped = snapToNearestRoad(fusedLatLon, nearbyRoadLines, threshold);
      if (snapped) {
        wasSnappedToRoadRef.current = true;
        displayLatLon = snapped;
      } else {
        wasSnappedToRoadRef.current = false;
        displayLatLon = fusedLatLon;
      }
    }
  }

  return (
    <View style={styles.container}>
      <MapLibreMap
        key={`map-${isDarkMode ? 'dark' : 'light'}-${mapViewMode}`}
        ref={mapRef}
        style={styles.map}
        mapStyle={mapViewMode === 'default' ? (isDarkMode ? DARK_MAP_STYLE_URL : MAP_STYLE_URL) : (isDarkMode ? DARK_MAP_STYLE_URL : MAP_STYLE_URL)} // Base style remains, we overlay raster for sat/terrain
        // `compass`, not `compassEnabled` — the latter isn't a prop on this
        // version of @maplibre/maplibre-react-native's Map, and using it
        // broke the typecheck and the Jest render outright.
        compass={true}
        compassPosition={{
          bottom: Math.round(insets.bottom + 85),
          left: 16,
        }}
        onTouchStart={() => setIsFollowingUser(false)}
        onPress={event => {
          if (isManualLocationMode) {
            const [lon, lat] = event.nativeEvent.lngLat;
            setManualOrigin(lat, lon);
            setIsManualLocationMode(false);
          } else if (gpsNeverFixedTimeout && !fusedLatLon) {
            const [lon, lat] = event.nativeEvent.lngLat;
            setManualOrigin(lat, lon);
          }
        }}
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
            isFollowingUser && displayLatLon
              ? [displayLatLon.lon, displayLatLon.lat]
              : undefined
          }
          zoom={isFollowingUser && displayLatLon ? DEFAULT_ZOOM : undefined}
          duration={0}
        />

        {mapViewMode === 'satellite' && (
          <RasterSource id="satellite-source" tiles={['https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}']}>
            <Layer id="satellite-layer" type="raster" style={{ rasterOpacity: 1 }} />
          </RasterSource>
        )}
        {mapViewMode === 'terrain' && (
          <RasterSource id="terrain-source" tiles={['https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/{z}/{y}/{x}']}>
            <Layer id="terrain-layer" type="raster" style={{ rasterOpacity: 1 }} />
          </RasterSource>
        )}

        {confidenceCircle && (
          <GeoJSONSource id="dhruvaConfidenceSource" data={confidenceCircle}>
            <Layer
              id="dhruvaConfidenceFill"
              type="fill"
              source="dhruvaConfidenceSource"
              paint={{
                'fill-color': isInertialOnly ? colors.warn : colors.accent,
                'fill-opacity': isInertialOnly ? 0.18 : 0.13,
              }}
            />
            <Layer
              id="dhruvaConfidenceOutline"
              type="line"
              source="dhruvaConfidenceSource"
              paint={{
                'line-color': isInertialOnly ? colors.warn : colors.accent,
                'line-width': isInertialOnly ? 2 : 1.5,
                'line-opacity': isInertialOnly ? 0.8 : 0.55,
              }}
            />
          </GeoJSONSource>
        )}
        {/* Active Navigation Route (Google Maps style polyline with Traffic) */}
        {activeRoute && (
          <GeoJSONSource id="dhruvaRouteSource" data={activeRoute.geoJson}>
            <Layer
              id="dhruvaRouteCasing"
              type="line"
              source="dhruvaRouteSource"
              layout={{ 'line-cap': 'round', 'line-join': 'round' }}
              paint={{
                'line-color': [
                  'match',
                  ['get', 'congestion'],
                  'fast', '#185ABC', // Blue casing
                  'moderate', '#B45309', // Dark orange casing
                  'heavy', '#991B1B', // Dark red casing
                  '#185ABC'
                ],
                'line-width': 8,
                'line-opacity': 0.85,
              }}
            />
            <Layer
              id="dhruvaRouteFill"
              type="line"
              source="dhruvaRouteSource"
              layout={{ 'line-cap': 'round', 'line-join': 'round' }}
              paint={{
                'line-color': [
                  'match',
                  ['get', 'congestion'],
                  'fast', '#4285F4', // Blue fill
                  'moderate', '#F59E0B', // Orange fill
                  'heavy', '#EF4444', // Red fill
                  '#4285F4'
                ],
                'line-width': 5,
                'line-opacity': 1.0,
              }}
            />
          </GeoJSONSource>
        )}

        {/* Destination Pin Marker */}
        {activeRoute && (
          <Marker
            lngLat={[activeRoute.destination.lon, activeRoute.destination.lat]}
            anchor="bottom"
          >
            <View style={styles.destinationMarker}>
              <View style={styles.destinationPinBubble}>
                <Text style={styles.destinationPinIcon}>🏁</Text>
                <Text style={styles.destinationPinLabel} numberOfLines={1}>
                  {activeRoute.destination.name}
                </Text>
              </View>
              <View style={styles.destinationPinArrow} />
            </View>
          </Marker>
        )}

        {displayLatLon && (
          <Marker lngLat={[displayLatLon.lon, displayLatLon.lat]} anchor="center">
            <DirectionalPointer headingDeg={headingDeg} mapBearing={mapBearing} />
          </Marker>
        )}
      </MapLibreMap>

      {/* Manual location fallback: GPS never produced a fix at all (no
          signal, permission denied, no network positioning either), so
          dead reckoning has no starting point — pointerEvents="none" lets
          the tap that sets it land on the map underneath, not this card. */}
      {gpsNeverFixedTimeout && !fusedLatLon && (
        <View style={styles.noGpsPromptContainer} pointerEvents="none">
          <View style={styles.noGpsPromptCard}>
            <Text style={styles.noGpsPromptTitle}>{t.noGpsSignalTitle}</Text>
            <Text style={styles.noGpsPromptBody}>{t.tapMapToSetLocation}</Text>
          </View>
        </View>
      )}

      {/* Top Navigation Cards (Google Maps Driver View) */}
      <View style={[styles.topCardContainer, { top: insets.top + 8 }]}>
        {/* Google Maps Search Bar (Disabled as soon as GPS is off) */}
        <GoogleMapsSearchBar
          isGpsOff={isInertialOnly}
          onSelectDestination={handleSelectDestination}
          userLat={fusedLatLon?.lat}
          userLon={fusedLatLon?.lon}
          t={t}
          onMenuPress={() => setIsMenuOpen(true)}
        />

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
          t={t}
          cardinalDirection={cardinalDirection}
        />

        {/* Manual Location Mode Prompt */}
        {isManualLocationMode && (
          <View style={styles.noGpsPromptContainer}>
            <View style={styles.noGpsPromptCard}>
              <Text style={styles.noGpsPromptTitle}>Tap Map to Set Location</Text>
              <Text style={styles.noGpsPromptBody}>
                Tap anywhere on the map to manually set your starting position for Dead Reckoning.
              </Text>
              <TouchableOpacity
                style={[styles.exitRouteButton, { marginTop: 12 }]}
                onPress={() => setIsManualLocationMode(false)}
              >
                <Text style={styles.exitRouteButtonText}>Cancel</Text>
              </TouchableOpacity>
            </View>
          </View>
        )}

        {/* Active Route Summary Card */}
        {activeRoute && (
          <View style={styles.activeRouteCard}>
            <View style={styles.activeRouteInfoCol}>
              <View style={styles.activeRouteHeaderRow}>
                <Text style={styles.activeRouteTag}>🏁 {t.routeOverview || 'Active Route'}</Text>
                {isInertialOnly && (
                  <View style={styles.inertialRouteBadge}>
                    <Text style={styles.inertialRouteBadgeText}>DR MODE</Text>
                  </View>
                )}
              </View>
              <Text style={styles.activeRouteDestName} numberOfLines={1}>
                {activeRoute.destination.name}
              </Text>
              <Text style={styles.activeRouteMetrics}>
                {activeRoute.durationMin} min · {activeRoute.distanceKm} km
              </Text>
            </View>
            <TouchableOpacity
              style={styles.exitRouteButton}
              onPress={handleExitRoute}
              activeOpacity={0.8}
            >
              <Text style={styles.exitRouteButtonText}>✕ {t.exitRoute || 'Exit'}</Text>
            </TouchableOpacity>
          </View>
        )}

        {/* Collapsible Telemetry Diagnostics */}
        {showDiagnostics && <SensorHud {...state} t={t} />}
      </View>

      {/* Bottom Floating Bar */}
      <View style={[styles.bottomContainer, { bottom: insets.bottom + 16 }]}>
        <View style={styles.bottomBarRow}>
          <View style={styles.bottomBarButtonSlot}>
            <OfflinePackButton fusedLatLon={fusedLatLon} gps={gps} t={t} />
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

      <LanguageSelectorModal
        visible={showLanguageModal}
        onClose={() => setShowLanguageModal(false)}
      />

      <SideMenu
        isOpen={isMenuOpen}
        onClose={() => setIsMenuOpen(false)}
        onOpenLanguage={() => setShowLanguageModal(true)}
        currentLangCode={language}
        gpsAvailable={!!gps}
        onSetLocationManual={() => {
          setIsManualLocationMode(true);
          setIsMenuOpen(false);
        }}
      />
    </View>
  );
}

function App() {
  return (
    <SafeAreaProvider>
      <StatusBar barStyle="dark-content" />
      <LanguageProvider>
        <ThemeProvider>
          <AppContent />
        </ThemeProvider>
      </LanguageProvider>
    </SafeAreaProvider>
  );
}

const createStyles = (colors: ThemeColors) => StyleSheet.create({
  container: { flex: 1, backgroundColor: colors.canvas },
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
    backgroundColor: colors.accent,
  },
  positionBadge: {
    width: 24,
    height: 24,
    borderRadius: 12,
    backgroundColor: colors.surface,
    borderWidth: 2,
    borderColor: colors.accent,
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
    borderBottomColor: colors.accent,
    marginTop: -2,
  },

  /* Driver friendly top card (Google Maps inspired) */
  topCardContainer: {
    position: 'absolute',
    left: 12,
    right: 12,
  },
  driverCard: {
    backgroundColor: colors.surface,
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
    backgroundColor: colors.inkSoft,
    borderRadius: RADIUS.md,
    paddingVertical: 8,
    paddingHorizontal: 14,
    alignItems: 'center',
    justifyContent: 'center',
    minWidth: 74,
  },
  speedNumber: {
    color: colors.surface,
    fontSize: 26,
    fontWeight: '800',
    lineHeight: 30,
    letterSpacing: -0.5,
  },
  speedUnit: {
    color: colors.slateFaint,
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
    color: colors.ink,
    letterSpacing: -0.2,
  },
  headingText: {
    fontSize: 12.5,
    fontWeight: '600',
    color: colors.slate,
    marginBottom: 2,
  },
  calibratedTag: {
    fontSize: 11,
    fontWeight: '700',
    color: colors.accent,
  },
  gpsAccuracyText: {
    fontSize: 11,
    color: colors.slateSoft,
    fontWeight: '500',
  },
  inertialOnlyText: {
    fontSize: 11,
    color: colors.warn,
    fontWeight: '800',
    letterSpacing: 0.3,
  },
  topActionsCol: {
    alignItems: 'flex-end',
    justifyContent: 'center',
    gap: 6,
  },
  langToggleBtn: {
    paddingVertical: 5,
    paddingHorizontal: 8,
    borderRadius: RADIUS.sm,
    backgroundColor: '#EFF6FF',
    borderWidth: 1,
    borderColor: '#BFDBFE',
    alignItems: 'center',
    justifyContent: 'center',
    minWidth: 54,
  },
  langToggleText: {
    fontSize: 10.5,
    fontWeight: '800',
    color: '#1D4ED8',
    letterSpacing: 0.5,
  },
  diagToggleBtn: {
    paddingVertical: 7,
    paddingHorizontal: 10,
    borderRadius: RADIUS.sm,
    backgroundColor: colors.surfaceMuted,
    alignItems: 'center',
    justifyContent: 'center',
    minWidth: 54,
  },
  diagToggleBtnActive: {
    backgroundColor: colors.accentSoft,
  },
  diagToggleIcon: {
    fontSize: 17,
    color: colors.slate,
  },
  diagToggleIconActive: {
    color: colors.accentDeep,
  },
  diagToggleText: {
    fontSize: 10,
    fontWeight: '700',
    color: colors.slate,
    marginTop: 1,
  },
  diagToggleTextActive: {
    color: colors.accentDeep,
  },

  /* Collapsible telemetry HUD */
  hud: {
    marginTop: 10,
    backgroundColor: colors.hudBg,
    borderRadius: RADIUS.md,
    padding: 14,
  },
  hudTitle: {
    color: colors.surface,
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
    backgroundColor: colors.accent,
    borderColor: colors.accent,
  },
  hudBtnMuted: {
    backgroundColor: 'rgba(255,255,255,0.04)',
  },
  hudBtnText: {
    color: colors.surface,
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
    backgroundColor: colors.accent,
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
    backgroundColor: colors.success,
  },
  offlineButtonError: {
    backgroundColor: colors.danger,
  },
  offlineButtonText: {
    color: colors.surface,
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
    backgroundColor: colors.surface,
  },
  recenterFab: {
    width: 54,
    height: 54,
    borderRadius: RADIUS.pill,
    backgroundColor: colors.surface,
    justifyContent: 'center',
    alignItems: 'center',
    shadowColor: '#0B1220',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.2,
    shadowRadius: 10,
    elevation: 7,
    borderWidth: 1,
    borderColor: colors.border,
  },
  recenterFabActive: {
    backgroundColor: colors.accentSoft,
    borderColor: colors.accent,
  },
  recenterIcon: {
    fontSize: 24,
    color: colors.slate,
    fontWeight: '600',
  },
  recenterIconActive: {
    color: colors.accentDeep,
  },

  /* Active navigation route card */
  noGpsPromptContainer: {
    position: 'absolute',
    top: '40%',
    left: 24,
    right: 24,
    alignItems: 'center',
  },
  noGpsPromptCard: {
    backgroundColor: colors.surface,
    borderRadius: RADIUS.lg,
    paddingVertical: 16,
    paddingHorizontal: 20,
    alignItems: 'center',
    borderWidth: 1.5,
    borderColor: colors.warn,
    shadowColor: '#0F172A',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.2,
    shadowRadius: 10,
    elevation: 7,
  },
  noGpsPromptTitle: {
    fontSize: 15,
    fontWeight: '700',
    color: colors.warn,
    marginBottom: 4,
  },
  noGpsPromptBody: {
    fontSize: 13,
    color: colors.slate,
    textAlign: 'center',
  },
  activeRouteCard: {
    marginTop: 8,
    backgroundColor: colors.surface,
    borderRadius: RADIUS.lg,
    paddingVertical: 10,
    paddingHorizontal: 14,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    borderWidth: 1,
    borderColor: '#BFDBFE',
    shadowColor: '#0F172A',
    shadowOffset: { width: 0, height: 3 },
    shadowOpacity: 0.1,
    shadowRadius: 8,
    elevation: 4,
  },
  activeRouteInfoCol: {
    flex: 1,
    marginRight: 10,
  },
  activeRouteHeaderRow: {
    flexDirection: 'row',
    alignItems: 'center',
    marginBottom: 2,
    gap: 6,
  },
  activeRouteTag: {
    fontSize: 10,
    fontWeight: '700',
    color: colors.accentDeep,
    letterSpacing: 0.4,
    textTransform: 'uppercase',
  },
  inertialRouteBadge: {
    backgroundColor: '#FEF3C7',
    paddingHorizontal: 5,
    paddingVertical: 1,
    borderRadius: 4,
    borderWidth: 1,
    borderColor: '#FDE68A',
  },
  inertialRouteBadgeText: {
    fontSize: 9,
    fontWeight: '800',
    color: '#B45309',
  },
  activeRouteDestName: {
    fontSize: 14,
    fontWeight: '700',
    color: colors.ink,
  },
  activeRouteMetrics: {
    fontSize: 12,
    fontWeight: '600',
    color: colors.success,
    marginTop: 1,
  },
  exitRouteButton: {
    backgroundColor: '#FEE2E2',
    paddingVertical: 6,
    paddingHorizontal: 10,
    borderRadius: RADIUS.sm,
    borderWidth: 1,
    borderColor: '#FECACA',
  },
  exitRouteButtonText: {
    fontSize: 11,
    fontWeight: '700',
    color: '#DC2626',
  },

  /* Destination Pin Marker */
  destinationMarker: {
    alignItems: 'center',
  },
  destinationPinBubble: {
    backgroundColor: '#EA4335',
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 5,
    paddingHorizontal: 9,
    borderRadius: 16,
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 3 },
    shadowOpacity: 0.3,
    shadowRadius: 4,
    elevation: 6,
    maxWidth: 160,
  },
  destinationPinIcon: {
    fontSize: 12,
    marginRight: 4,
  },
  destinationPinLabel: {
    color: '#FFFFFF',
    fontWeight: '700',
    fontSize: 11,
  },
  destinationPinArrow: {
    width: 0,
    height: 0,
    backgroundColor: 'transparent',
    borderStyle: 'solid',
    borderLeftWidth: 5,
    borderRightWidth: 5,
    borderBottomWidth: 0,
    borderTopWidth: 6,
    borderLeftColor: 'transparent',
    borderRightColor: 'transparent',
    borderTopColor: '#EA4335',
  },
});

export default App;
