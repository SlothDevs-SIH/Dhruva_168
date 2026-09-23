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
  LayoutAnimation,
  Platform,
  StatusBar,
  StyleSheet,
  Text,
  TouchableOpacity,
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
  RasterSource,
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
import { useNetworkStatus } from './src/network/useNetworkStatus';
import { TOMTOM_API_KEY } from './src/config/apiKeys';
import { LanguageProvider, useLanguage } from './src/i18n/LanguageContext';
import { LanguageSelectorModal } from './src/i18n/LanguageSelectorModal';
import type { TranslationStrings } from './src/i18n/translations';

import { COLORS as THEME_COLORS, RADIUS } from './src/design/theme';
import { GlassPanel } from './src/components/GlassPanel';
import { BottomSheet } from './src/components/BottomSheet';
import { Sidebar } from './src/components/Sidebar';
import { DhruvaMarker } from './src/components/DhruvaMarker';
import { GoogleMapsSearchBar } from './src/navigation/SearchBar';
import { fetchRoute, snapToNearestRoad, snapToRoute } from './src/navigation/routing';
import type { Destination, RouteData } from './src/navigation/routing';

const COLORS = {
  ...THEME_COLORS,
  canvas: THEME_COLORS.backgroundPrimary,
  accent: THEME_COLORS.brandCyan,
  accentSoft: THEME_COLORS.brandCyanGlow,
  accentDeep: THEME_COLORS.brandCyanSecondary,
  surfaceMuted: THEME_COLORS.backgroundSecondary,
  ink: THEME_COLORS.textPrimary,
  inkSoft: THEME_COLORS.textSecondary,
  slate: THEME_COLORS.textSecondary,
  slateSoft: THEME_COLORS.textMuted,
  slateFaint: THEME_COLORS.textMuted,
  warn: THEME_COLORS.warning,
  hudBg: THEME_COLORS.glassPrimary,
};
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

export type MapViewMode = 'default' | 'satellite' | 'terrain';

// Free, no-API-key raster tile sources — online-only (need a live fetch per
// tile), gated behind useNetworkStatus() below. Esri's public World_Imagery/
// World_Topo_Map endpoints, same ones used by many open-source map apps for
// exactly this "satellite/terrain toggle with no billing account" need.
const SATELLITE_TILE_URL = 'https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}';
const TERRAIN_TILE_URL = 'https://server.arcgisonline.com/ArcGIS/rest/services/World_Topo_Map/MapServer/tile/{z}/{y}/{x}';

// TomTom Traffic Flow tiles — also online-only, additionally gated behind
// TOMTOM_API_KEY being set (src/config/apiKeys.ts) since it's a metered key,
// not a free-forever public endpoint like the two above.
const TRAFFIC_TILE_URL = (key: string) =>
  `https://api.tomtom.com/traffic/map/4/tile/flow/relative0/{z}/{x}/{y}.png?key=${key}`;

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

const DriverTopCard = React.memo(function DriverTopCardView({
  fusedSpeedKmh,
  isStationary,
  headingDeg,
  gpsStatus,
  accuracy,
  isInertialOnly,
  gnssAgeSec,
  uncertaintyM,
  hasGyroscope,
  hasActiveRoute,
  onToggleDiagnostics,
  showDiagnostics,
  onOpenLanguage,
  currentLangCode,
  t,
  cardinalDirection,
  isDarkMode = true,
}: {
  fusedSpeedKmh: number;
  isStationary: boolean;
  headingDeg: number | null;
  gpsStatus: string;
  accuracy: number | null;
  isInertialOnly: boolean;
  gnssAgeSec: number | null;
  uncertaintyM: number | null;
  hasGyroscope: boolean | null;
  hasActiveRoute: boolean;
  onToggleDiagnostics: () => void;
  showDiagnostics: boolean;
  onOpenLanguage: () => void;
  currentLangCode: string;
  t: TranslationStrings;
  cardinalDirection: (deg: number | null) => string;
  isDarkMode?: boolean;
}) {
  return (
    <View style={[styles.driverCard, !isDarkMode && styles.driverCardLight]}>
      <View style={styles.driverCardRow}>
        {/* Speedometer */}
        <View style={[styles.speedBox, !isDarkMode && styles.speedBoxLight]}>
          <Text style={[styles.speedNumber, !isDarkMode && styles.speedNumberLight]}>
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
                { backgroundColor: isStationary ? COLORS.warn : COLORS.success },
              ]}
            />
            <Text style={[styles.statusBadgeText, !isDarkMode && styles.statusBadgeTextLight]}>
              {isStationary ? t.stopped : t.driving}
            </Text>
          </View>
          <TouchableOpacity onPress={onToggleDiagnostics} activeOpacity={0.7} hitSlop={{ top: 4, bottom: 4 }}>
            <Text style={[styles.headingText, !isDarkMode && styles.headingTextLight]}>
              🧭 {headingDeg != null ? `${Math.round(headingDeg)}° ${cardinalDirection(headingDeg)}` : t.aligning}
              <Text style={styles.calibratedTag}> · {t.calibrated}</Text>
            </Text>
          </TouchableOpacity>
          {isInertialOnly ? (
            <Text style={styles.inertialOnlyText}>
              DR MODE · {t.gnssLostInertial}{gnssAgeSec != null ? ` · ${Math.round(gnssAgeSec)}s` : ''}
              {uncertaintyM != null ? ` · ±${Math.round(uncertaintyM)}m` : ''}
              {hasGyroscope === false
                ? (hasActiveRoute ? ' · NO GYRO · road-constrained heading' : ' · NO GYRO · heading may be stale')
                : ''}
            </Text>
          ) : (
            <Text style={[styles.gpsAccuracyText, !isDarkMode && styles.gpsAccuracyTextLight]}>
              {t.gnssLive} · {gpsStatus === 'live' ? `±${Math.round(accuracy ?? 10)}m` : gpsStatus}
            </Text>
          )}
        </View>

        {/* Action Buttons (Language & Diagnostics) */}
        <View style={styles.topActionsCol}>
          <TouchableOpacity
            style={styles.langToggleBtn}
            onPress={onOpenLanguage}
            activeOpacity={0.7}
          >
            <Text style={styles.langToggleText}>🌐 {currentLangCode.toUpperCase()}</Text>
          </TouchableOpacity>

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
  const [isSidebarVisible, setIsSidebarVisible] = React.useState(false);
  const [isDarkMode, setIsDarkMode] = React.useState(true);

  // Online-only features (satellite/terrain imagery, live traffic) — none
  // of this touches routing, turn-by-turn, or position tracking below,
  // which are all already network-independent by design (see
  // useDhruvaFusion.ts). isOnline going false only hides these; it never
  // gates navigation itself.
  const isOnline = useNetworkStatus();
  const [mapViewMode, setMapViewMode] = React.useState<MapViewMode>('default');
  const [showTraffic, setShowTraffic] = React.useState(false);
  React.useEffect(() => {
    if (!isOnline) {
      // Don't strand the user on a blank/stale satellite or terrain layer
      // once tiles stop loading — fall back to the offline-capable
      // vector style automatically.
      setMapViewMode('default');
      setShowTraffic(false);
    }
  }, [isOnline]);

  // Tier 3 gyro-less fallback (DHRUVA_MASTER.md §10) needs the active
  // route's polyline, but that state doesn't exist until further down
  // this component — a ref sidesteps the ordering problem (hooks must be
  // called unconditionally in the same order every render, but a ref's
  // *contents* can be updated any time). Kept in sync by the effect right
  // after activeRoute is declared below.
  const activeRoutePolylineRef = React.useRef<[number, number][] | null>(null);
  const state = useDhruvaFusion(activeRoutePolylineRef);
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
  React.useEffect(() => {
    activeRoutePolylineRef.current = activeRoute?.coordinates ?? null;
  }, [activeRoute]);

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
      } catch {}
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
        ref={mapRef}
        style={styles.map}
        mapStyle={MAP_STYLE_URL}
        // `compass`, not `compassEnabled` — the latter isn't a prop on this
        // version of @maplibre/maplibre-react-native's Map, and using it
        // broke the typecheck and the Jest render outright. Also required:
        // it defaults to false, so omitting it hides the compass entirely.
        compass={true}
        compassPosition={{
          bottom: Math.round(insets.bottom + 420),
          left: 16,
        }}


        onTouchStart={() => setIsFollowingUser(false)}
        onPress={event => {
          if (gpsNeverFixedTimeout && !fusedLatLon) {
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
          // Tilted perspective camera — lower/higher-overhead than a full
          // horizon-level 3D view (was 60, which reads as ground-level and
          // gets disorienting while actually moving), but still clearly 3D
          // rather than flat top-down.
          pitch={40}
          duration={0}
        />
        
        {/* Dark map overrides removed to fix native MapLibre style crash */}

        {/* Online-only imagery overlays — base vector style stays the same
            underneath; satellite/terrain replace what's visible on top of
            it, traffic layers on top of everything else. All gated on
            isOnline (see the effect above that snaps back to 'default' and
            hides traffic the moment connectivity drops), so there's never
            a dead/blank tile layer left on screen while offline. */}
        {isOnline && mapViewMode === 'satellite' && (
          <RasterSource id="dhruvaSatelliteSource" tiles={[SATELLITE_TILE_URL]} tileSize={256}>
            <Layer id="dhruvaSatelliteLayer" type="raster" source="dhruvaSatelliteSource" />
          </RasterSource>
        )}
        {isOnline && mapViewMode === 'terrain' && (
          <RasterSource id="dhruvaTerrainSource" tiles={[TERRAIN_TILE_URL]} tileSize={256}>
            <Layer id="dhruvaTerrainLayer" type="raster" source="dhruvaTerrainSource" />
          </RasterSource>
        )}
        {isOnline && showTraffic && TOMTOM_API_KEY.length > 0 && (
          <RasterSource id="dhruvaTrafficSource" tiles={[TRAFFIC_TILE_URL(TOMTOM_API_KEY)]} tileSize={256}>
            <Layer id="dhruvaTrafficLayer" type="raster" source="dhruvaTrafficSource" paint={{ 'raster-opacity': 0.75 }} />
          </RasterSource>
        )}

        {confidenceCircle && (
          <GeoJSONSource id="dhruvaConfidenceSource" data={confidenceCircle}>
            <Layer
              id="dhruvaConfidenceFill"
              type="fill"
              source="dhruvaConfidenceSource"
              paint={{
                'fill-color': isInertialOnly ? THEME_COLORS.warning : THEME_COLORS.brandCyanSecondary,
                'fill-opacity': isInertialOnly ? 0.18 : 0.13,
              }}
            />
            <Layer
              id="dhruvaConfidenceOutline"
              type="line"
              source="dhruvaConfidenceSource"
              paint={{
                'line-color': isInertialOnly ? THEME_COLORS.warning : THEME_COLORS.brandCyanSecondary,
                'line-width': isInertialOnly ? 2 : 1.5,
                'line-opacity': isInertialOnly ? 0.8 : 0.55,
              }}
            />
          </GeoJSONSource>
        )}
        
        {/* Active Navigation Route (Cyan style) */}
        {activeRoute && (
          <GeoJSONSource id="dhruvaRouteSource" data={activeRoute.geoJson}>
            <Layer
              id="dhruvaRouteCasing"
              type="line"
              source="dhruvaRouteSource"
              layout={{ 'line-cap': 'round', 'line-join': 'round' }}
              paint={{
                'line-color': THEME_COLORS.brandCyanGlow,
                'line-width': 12,
                'line-opacity': 0.5,
              }}
            />
            <Layer
              id="dhruvaRouteFill"
              type="line"
              source="dhruvaRouteSource"
              layout={{ 'line-cap': 'round', 'line-join': 'round' }}
              paint={{
                'line-color': THEME_COLORS.brandCyan,
                'line-width': 4,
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
              </View>
              <View style={styles.destinationPinArrow} />
            </View>
          </Marker>
        )}

        {displayLatLon && (
          <Marker lngLat={[displayLatLon.lon, displayLatLon.lat]} anchor="center">
            <DhruvaMarker headingDeg={headingDeg} mapBearing={mapBearing} />
          </Marker>
        )}
      </MapLibreMap>



      {gpsNeverFixedTimeout && !fusedLatLon && (
        <View style={styles.noGpsPromptContainer} pointerEvents="none">
          <GlassPanel style={styles.noGpsPromptCard}>
            <Text style={styles.noGpsPromptTitle}>{t.noGpsSignalTitle}</Text>
            <Text style={styles.noGpsPromptBody}>{t.tapMapToSetLocation}</Text>
          </GlassPanel>
        </View>
      )}

      {/* Top Floating Status Bar & Navigation Header */}
      <View style={[styles.topCardContainer, { top: insets.top + 8 }]} pointerEvents="box-none">
        
        {/* Top Header Row */}
        <View style={styles.headerRow}>
          <TouchableOpacity 
            style={[styles.hamburgerBtn, !isDarkMode && styles.hamburgerBtnLight]}
            onPress={() => setIsSidebarVisible(true)}
          >
            <Text style={[styles.hamburgerIcon, !isDarkMode && styles.hamburgerIconLight]}>☰</Text>
          </TouchableOpacity>

          <View style={{ flex: 1, paddingHorizontal: 12 }}>
            <GoogleMapsSearchBar 
              isGpsOff={!fusedLatLon} 
              onSelectDestination={handleSelectDestination}
              userLat={fusedLatLon?.lat}
              userLon={fusedLatLon?.lon}
              t={t}
              isDarkMode={isDarkMode}
            />
          </View>

          <View style={[
            styles.offlineStatusPill,
            !isDarkMode && styles.offlineStatusPillLight,
            !isOnline && styles.offlineStatusPillWarn,
          ]}>
            <Text style={styles.offlineStatusIcon}>{isOnline ? '🌐' : '📡'}</Text>
            <Text style={[
              styles.offlineStatusText,
              !isDarkMode && styles.offlineStatusTextLight,
              !isOnline && styles.offlineStatusTextWarn,
            ]}>{isOnline ? 'Online' : 'Offline Mode'}</Text>
          </View>
        </View>

        {/* Driver Status Panel (styled like Route Instructions) */}
        <DriverTopCard
          fusedSpeedKmh={liveSpeed}
          isStationary={isStationary}
          headingDeg={headingDeg}
          gpsStatus={state.gpsStatus}
          accuracy={gps?.accuracy ?? null}
          isInertialOnly={isInertialOnly}
          gnssAgeSec={gnssAgeSec}
          uncertaintyM={uncertaintyM}
          hasGyroscope={state.hasGyroscope}
          hasActiveRoute={activeRoute != null}
          onToggleDiagnostics={toggleDiagnostics}
          showDiagnostics={showDiagnostics}
          onOpenLanguage={() => setShowLanguageModal(true)}
          currentLangCode={language}
          t={t}
          cardinalDirection={cardinalDirection}
          isDarkMode={isDarkMode}
        />
        {showDiagnostics && (
          <SensorHud
            accel={state.accel}
            gyro={state.gyro}
            mag={state.mag}
            gps={state.gps}
            gpsStatus={state.gpsStatus}
            fused={state.fused}
            headingDeg={state.headingDeg}
            rawHeadingDeg={state.rawHeadingDeg}
            uncertaintyM={state.uncertaintyM}
            modelStatus={state.modelStatus}
            modelVelocityKmh={state.modelVelocityKmh}
            t={t}
          />
        )}
      </View>

      {/* Right Map Controls (Vertical) */}
      <View style={[styles.rightControls, { bottom: insets.bottom + 140 }]} pointerEvents="box-none">
        <TouchableOpacity
          style={[styles.mapControlBtn, !isDarkMode && styles.mapControlBtnLight, isFollowingUser && styles.mapControlActive]}
          onPress={handleRecenter}
        >
           <Text style={[styles.mapControlIcon, !isDarkMode && styles.mapControlIconLight, isFollowingUser && styles.mapControlIconActive]}>⌖</Text>
        </TouchableOpacity>
      </View>

      {activeRoute ? (
        <BottomSheet
          destinationName={activeRoute.destination.name}
          etaStr={`${activeRoute.durationMin} min`}
          distanceStr={`${activeRoute.distanceKm} km`}
          currentInstruction="Proceed to route"
          onExit={handleExitRoute}
          exitLabel={t.exitRoute || 'Exit'}
        />
      ) : (
        <View style={[styles.bottomContainer, { bottom: insets.bottom + 16 }]}>
          <View style={styles.bottomBarRow}>
            <View style={styles.bottomBarButtonSlot}>
              <OfflinePackButton fusedLatLon={fusedLatLon} gps={gps} t={t} />
            </View>
          </View>
        </View>
      )}

      <LanguageSelectorModal
        visible={showLanguageModal}
        onClose={() => setShowLanguageModal(false)}
      />

      <Sidebar 
        isVisible={isSidebarVisible}
        onClose={() => setIsSidebarVisible(false)}
        isDarkMode={isDarkMode}
        onToggleDarkMode={() => setIsDarkMode(!isDarkMode)}
        onOpenLanguage={() => {
          setIsSidebarVisible(false);
          setShowLanguageModal(true);
        }}
        currentLangCode={language}
        t={t}
        isOnline={isOnline}
        mapViewMode={mapViewMode}
        onSetMapViewMode={setMapViewMode}
        showTraffic={showTraffic}
        onToggleTraffic={() => setShowTraffic(v => !v)}
        trafficAvailable={TOMTOM_API_KEY.length > 0}
      />
    </View>
  );
}

function App() {
  return (
    <SafeAreaProvider>
      <StatusBar barStyle="dark-content" />
      <LanguageProvider>
        <AppContent />
      </LanguageProvider>
    </SafeAreaProvider>
  );
}

const styles = StyleSheet.create({
  darkOverlay: {
    ...StyleSheet.absoluteFill,
    backgroundColor: 'rgba(2, 6, 23, 0.75)',
    zIndex: 1, // Above map but below controls
  },
  headerRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 16,
    marginBottom: 16,
    zIndex: 10,
  },
  hamburgerBtn: {
    width: 44,
    height: 44,
    borderRadius: RADIUS.full,
    backgroundColor: 'rgba(11, 18, 32, 0.75)',
    borderWidth: 1,
    borderColor: 'rgba(0, 217, 255, 0.3)',
    alignItems: 'center',
    justifyContent: 'center',
  },
  hamburgerIcon: {
    color: '#F5FAFF',
    fontSize: 20,
  },
  locationBadge: {
    flex: 1,
    marginHorizontal: 12,
    borderRadius: RADIUS.pill,
    paddingVertical: 8,
    paddingHorizontal: 16,
  },
  locationBadgeInner: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  locationBadgeIcon: {
    fontSize: 16,
    marginRight: 8,
  },
  locationBadgeTitle: {
    fontSize: 10,
    color: '#94A3B8',
  },
  locationBadgeSubtitle: {
    fontSize: 13,
    color: '#F5FAFF',
    fontWeight: '600',
  },
  offlineStatusPill: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: 'rgba(11, 18, 32, 0.75)',
    borderWidth: 1,
    borderColor: 'rgba(0, 217, 255, 0.3)',
    borderRadius: RADIUS.pill,
    paddingVertical: 6,
    paddingHorizontal: 12,
  },
  offlineStatusIcon: {
    fontSize: 12,
    marginRight: 6,
  },
  offlineStatusText: {
    fontSize: 11,
    color: COLORS.brandCyan,
    fontWeight: '700',
  },
  offlineStatusPillWarn: {
    borderColor: 'rgba(251, 191, 36, 0.4)',
    backgroundColor: 'rgba(251, 191, 36, 0.08)',
  },
  offlineStatusTextWarn: {
    color: THEME_COLORS.warning,
  },
  rightControls: {
    position: 'absolute',
    right: 16,
    zIndex: 10,
    alignItems: 'center',
  },
  mapControlBtn: {
    width: 48,
    height: 48,
    borderRadius: RADIUS.pill,
    backgroundColor: 'rgba(11, 18, 32, 0.75)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.1)',
    alignItems: 'center',
    justifyContent: 'center',
    marginBottom: 12,
  },
  mapControlActive: {
    borderColor: COLORS.brandCyan,
    backgroundColor: 'rgba(0, 217, 255, 0.15)',
  },
  mapControlIcon: {
    color: '#CBD5E1',
    fontSize: 20,
  },
  mapControlText: {
    color: '#CBD5E1',
    fontSize: 14,
    fontWeight: '700',
  },
  mapControlIconActive: {
    color: COLORS.brandCyan,
  },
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
  statusBar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 14,
    paddingVertical: 10,
  },
  statusBrandText: {
    color: COLORS.ink,
    fontSize: 16,
    fontWeight: '800',
    letterSpacing: 1.2,
  },
  statusIconsRow: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: 8,
  },
  offlineBadge: {
    paddingHorizontal: 7,
    paddingVertical: 4,
    borderRadius: RADIUS.pill,
    backgroundColor: COLORS.warn,
  },
  offlineBadgeText: {
    color: COLORS.canvas,
    fontSize: 9,
    fontWeight: '800',
  },
  statusGpsText: {
    color: COLORS.slate,
    fontSize: 11,
    fontWeight: '600',
  },
  floatingControls: {
    position: 'absolute',
    right: 16,
    alignItems: 'center',
  },
  offlineControlSpacer: {
    marginTop: 16,
  },
  glassFab: {
    width: 48,
    height: 48,
    borderRadius: RADIUS.pill,
    alignItems: 'center',
    justifyContent: 'center',
    backgroundColor: COLORS.surface,
    borderWidth: 1,
    borderColor: COLORS.borderDefault,
    elevation: 6,
  },
  glassFabActive: {
    backgroundColor: COLORS.accentSoft,
    borderColor: COLORS.accent,
  },
  glassFabIcon: {
    color: COLORS.slate,
    fontSize: 24,
  },
  glassFabIconActive: {
    color: COLORS.accentDeep,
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
    backgroundColor: COLORS.surfaceMuted,
    alignItems: 'center',
    justifyContent: 'center',
    minWidth: 54,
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
    backgroundColor: 'rgba(17, 24, 39, 0.85)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.08)',
    borderRadius: 24,
    paddingVertical: 12,
    paddingHorizontal: 16,
    alignItems: 'center',
    overflow: 'hidden',
  },
  offlineButtonComplete: {
    borderColor: '#34D399',
    backgroundColor: 'rgba(52, 211, 153, 0.1)',
  },
  offlineButtonError: {
    borderColor: '#F87171',
    backgroundColor: 'rgba(248, 113, 113, 0.1)',
  },
  offlineButtonText: {
    color: '#F5FAFF',
    fontWeight: '700',
    fontSize: 12,
    textAlign: 'center',
    letterSpacing: 1,
  },
  offlineProgressTrack: {
    marginTop: 8,
    width: '100%',
    height: 4,
    borderRadius: 2,
    backgroundColor: 'rgba(255,255,255,0.1)',
    overflow: 'hidden',
  },
  offlineProgressFill: {
    height: '100%',
    backgroundColor: '#00D9FF',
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
    borderColor: COLORS.borderDefault,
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

  /* Active navigation route card */
  noGpsPromptContainer: {
    position: 'absolute',
    top: '40%',
    left: 24,
    right: 24,
    alignItems: 'center',
  },
  noGpsPromptCard: {
    backgroundColor: COLORS.surface,
    borderRadius: RADIUS.lg,
    paddingVertical: 16,
    paddingHorizontal: 20,
    alignItems: 'center',
    borderWidth: 1.5,
    borderColor: COLORS.warn,
    shadowColor: '#0F172A',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.2,
    shadowRadius: 10,
    elevation: 7,
  },
  noGpsPromptTitle: {
    fontSize: 15,
    fontWeight: '700',
    color: COLORS.warn,
    marginBottom: 4,
  },
  noGpsPromptBody: {
    fontSize: 13,
    color: COLORS.slate,
    textAlign: 'center',
  },
  activeRouteCard: {
    marginTop: 8,
    backgroundColor: COLORS.surface,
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
    color: COLORS.accentDeep,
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
    color: COLORS.ink,
  },
  activeRouteMetrics: {
    fontSize: 12,
    fontWeight: '600',
    color: COLORS.success,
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

  /* ============ LIGHT MODE OVERRIDES ============ */
  hamburgerBtnLight: {
    backgroundColor: 'rgba(255, 255, 255, 0.92)',
    borderColor: '#E2E8F0',
  },
  hamburgerIconLight: {
    color: '#1E293B',
  },
  offlineStatusPillLight: {
    backgroundColor: 'rgba(255, 255, 255, 0.92)',
    borderColor: '#E2E8F0',
  },
  offlineStatusTextLight: {
    color: '#0F172A',
  },
  driverCardLight: {
    backgroundColor: '#FFFFFF',
    shadowColor: '#000000',
    shadowOpacity: 0.08,
    borderWidth: 1,
    borderColor: '#E2E8F0',
  },
  speedBoxLight: {
    backgroundColor: '#0F172A',
  },
  speedNumberLight: {
    color: '#FFFFFF',
  },
  statusBadgeTextLight: {
    color: '#0F172A',
  },
  headingTextLight: {
    color: '#475569',
  },
  gpsAccuracyTextLight: {
    color: '#64748B',
  },
  mapControlBtnLight: {
    backgroundColor: 'rgba(255, 255, 255, 0.92)',
    borderColor: '#E2E8F0',
  },
  mapControlIconLight: {
    color: '#334155',
  },
});

export default App;
