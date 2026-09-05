/**
 * DHRUVA — prototype app shell.
 *
 * Day 1 target (see PROTOTYPE_PLAN.md): map renders, raw sensor streams
 * flow into JS, AND the orientation + fusion filters run live with GPS
 * speed standing in for the trained model's velocity observation (Day 2's
 * job, per the Integration Engineer's task, is swapping that placeholder
 * for the real TFLite model output). The fused local x/y/heading/
 * uncertainty are shown numerically in the HUD; reprojecting them onto the
 * map as their own marker is Day 2 scope, not done here.
 *
 * @format
 */

import React, { useEffect, useRef, useState } from 'react';
import {
  PermissionsAndroid,
  Platform,
  StatusBar,
  StyleSheet,
  Text,
  View,
} from 'react-native';
import {
  SafeAreaProvider,
  useSafeAreaInsets,
} from 'react-native-safe-area-context';
import { Map as MapLibreMap, Camera as MapLibreCamera } from '@maplibre/maplibre-react-native';
import {
  accelerometer,
  gyroscope,
  magnetometer,
  setUpdateIntervalForType,
  SensorTypes,
} from 'react-native-sensors';
import Geolocation from '@react-native-community/geolocation';
import { OrientationFilter } from './src/fusion/orientation';
import { SimpleFusionFilter, FusionState } from './src/fusion/kalmanFilter';

// TARGET_UPDATE_HZ matches the problem statement's 10Hz mobile update rate
// (see DHRUVA_PROJECT_CONTEXT.md "Mandated benchmarks").
const TARGET_UPDATE_HZ = 10;
const UPDATE_INTERVAL_MS = 1000 / TARGET_UPDATE_HZ;

setUpdateIntervalForType(SensorTypes.accelerometer, UPDATE_INTERVAL_MS);
setUpdateIntervalForType(SensorTypes.gyroscope, UPDATE_INTERVAL_MS);
setUpdateIntervalForType(SensorTypes.magnetometer, UPDATE_INTERVAL_MS);

// PLACEHOLDER map style — MapLibre's public demo tiles, used only so the
// map renders during scaffolding. This makes a live network call, which
// contradicts the "zero network calls during navigation" thesis in
// DHRUVA_PROJECT_CONTEXT.md — the Systems/Infra Engineer's offline MBTiles
// extract replaces this before the real demo. Do not present this build
// as the offline claim.
const PLACEHOLDER_MAP_STYLE =
  'https://demotiles.maplibre.org/style.json';

type Vector3 = { x: number; y: number; z: number };
type GpsFix = {
  lat: number;
  lon: number;
  accuracy: number;
  speedKmh: number | null;
};

const EARTH_RADIUS_M = 6371000;

/** Equirectangular local-frame projection around a fixed origin — same
 * approach as ml/baseline_position_plot.py's latlon_to_local_xy, kept
 * consistent so field-test comparisons between the app and the offline
 * analysis scripts mean the same thing. Fine for a short demo route, not
 * for anything spanning a large area. */
function latLonToLocalXY(lat: number, lon: number, originLat: number, originLon: number) {
  const lat0 = (originLat * Math.PI) / 180;
  const lon0 = (originLon * Math.PI) / 180;
  const latR = (lat * Math.PI) / 180;
  const lonR = (lon * Math.PI) / 180;
  const x = EARTH_RADIUS_M * (lonR - lon0) * Math.cos(lat0);
  const y = EARTH_RADIUS_M * (latR - lat0);
  return { x, y };
}

/** GPS accuracy (metres, 1-sigma-ish per Android's reporting) converted to
 * a measurement noise variance for the Kalman update — larger accuracy
 * numbers (worse fixes) get trusted less. Rule-based, not learned — see the
 * "GNSS trust weighting" row in dhruva_prototype_showcase.html's component
 * inventory for why this is a documented v1 simplification. */
function gpsAccuracyToNoiseVariance(accuracyMetres: number): number {
  return Math.max(accuracyMetres * accuracyMetres, 4);
}

async function requestLocationPermission(): Promise<boolean> {
  if (Platform.OS !== 'android') {
    return true;
  }
  const granted = await PermissionsAndroid.request(
    PermissionsAndroid.PERMISSIONS.ACCESS_FINE_LOCATION,
    {
      title: 'DHRUVA needs your location',
      message:
        'Used as the GNSS correction input to the fusion filter — never sent off the device.',
      buttonPositive: 'Allow',
    },
  );
  return granted === PermissionsAndroid.RESULTS.GRANTED;
}

function SensorHud() {
  const [accel, setAccel] = useState<Vector3 | null>(null);
  const [gyro, setGyro] = useState<Vector3 | null>(null);
  const [mag, setMag] = useState<Vector3 | null>(null);
  const [gps, setGps] = useState<GpsFix | null>(null);
  const [gpsStatus, setGpsStatus] = useState('requesting permission…');
  const [fused, setFused] = useState<FusionState | null>(null);
  const [headingDeg, setHeadingDeg] = useState<number | null>(null);
  const [uncertaintyM, setUncertaintyM] = useState<number | null>(null);

  // Latest raw readings, kept in refs (not state) so the 10Hz fusion tick
  // always reads the freshest value without re-subscribing every render.
  const latestAccel = useRef<Vector3 | null>(null);
  const latestGyro = useRef<Vector3 | null>(null);
  const latestMag = useRef<Vector3 | null>(null);
  const latestGpsSpeedMs = useRef<number | null>(null);
  const originRef = useRef<{ lat: number; lon: number } | null>(null);
  const lastTickMsRef = useRef<number | null>(null);

  const orientationFilterRef = useRef<OrientationFilter | undefined>(undefined);
  const fusionFilterRef = useRef<SimpleFusionFilter | undefined>(undefined);
  if (!orientationFilterRef.current) {
    orientationFilterRef.current = new OrientationFilter(TARGET_UPDATE_HZ);
  }
  if (!fusionFilterRef.current) {
    fusionFilterRef.current = new SimpleFusionFilter();
  }

  // Throttled console logging so the JS thread isn't spammed at 10Hz*3
  // sensors — still enough to eyeball real values during Day 1 smoke tests.
  const lastLogRef = useRef(0);

  useEffect(() => {
    const accelSub = accelerometer.subscribe(v => {
      latestAccel.current = v;
      setAccel(v);
      maybeLog('accel', v);
    });
    const gyroSub = gyroscope.subscribe(v => {
      latestGyro.current = v;
      setGyro(v);
      maybeLog('gyro', v);
    });
    const magSub = magnetometer.subscribe(v => {
      latestMag.current = v;
      setMag(v);
      maybeLog('mag', v);
    });

    function maybeLog(label: string, v: Vector3) {
      const now = Date.now();
      if (now - lastLogRef.current > 1000) {
        console.log(
          `[sensor] ${label} x=${v.x.toFixed(2)} y=${v.y.toFixed(2)} z=${v.z.toFixed(2)}`,
        );
        lastLogRef.current = now;
      }
    }

    // The fusion loop — runs at TARGET_UPDATE_HZ regardless of GPS
    // availability. This is the one piece of code in the whole app that
    // directly demonstrates "GNSS enters only as a correction, never the
    // process model": nothing here branches on whether `gps` is null.
    const tickInterval = setInterval(() => {
      const now = Date.now();
      const dt = lastTickMsRef.current ? (now - lastTickMsRef.current) / 1000 : UPDATE_INTERVAL_MS / 1000;
      lastTickMsRef.current = now;

      if (!latestAccel.current || !latestGyro.current) {
        return; // no sensor data yet
      }

      const euler = orientationFilterRef.current!.update(
        latestGyro.current,
        latestAccel.current,
        latestMag.current ?? undefined,
        dt,
      );
      const headingRad = (euler.headingDeg * Math.PI) / 180;
      setHeadingDeg(euler.headingDeg);

      fusionFilterRef.current!.predict(headingRad, dt);

      // PLACEHOLDER velocity observation: raw GPS speed stands in for the
      // trained CNN-LSTM speed model's output until the Integration
      // Engineer wires the real TFLite model in (Day 2). Using 0 when GPS
      // speed is unavailable is intentional — it's what "no velocity
      // observation this tick" looks like for this stub, not a real
      // dead-reckoning speed estimate.
      const placeholderSpeedMs = latestGpsSpeedMs.current ?? 0;
      fusionFilterRef.current!.updateVelocityObservation(placeholderSpeedMs, 4.0);

      setFused(fusionFilterRef.current!.getState());
      setUncertaintyM(fusionFilterRef.current!.getPositionUncertaintyMetres());
    }, UPDATE_INTERVAL_MS);

    let watchId: number | null = null;
    requestLocationPermission().then(granted => {
      if (!granted) {
        setGpsStatus('permission denied');
        return;
      }
      setGpsStatus('waiting for fix…');
      watchId = Geolocation.watchPosition(
        position => {
          const { latitude, longitude, accuracy, speed } = position.coords;
          latestGpsSpeedMs.current = speed;
          setGps({
            lat: latitude,
            lon: longitude,
            accuracy,
            speedKmh: speed != null ? speed * 3.6 : null,
          });
          setGpsStatus('live');
          console.log(
            `[sensor] gps lat=${latitude.toFixed(6)} lon=${longitude.toFixed(6)} acc=${accuracy?.toFixed(1)}m`,
          );

          if (!originRef.current) {
            originRef.current = { lat: latitude, lon: longitude };
          }
          const { x, y } = latLonToLocalXY(
            latitude, longitude,
            originRef.current.lat, originRef.current.lon,
          );
          fusionFilterRef.current!.updateGpsPosition(x, y, gpsAccuracyToNoiseVariance(accuracy));
        },
        error => setGpsStatus(`error: ${error.message}`),
        { enableHighAccuracy: true, distanceFilter: 0, interval: UPDATE_INTERVAL_MS },
      );
    });

    return () => {
      accelSub.unsubscribe();
      gyroSub.unsubscribe();
      magSub.unsubscribe();
      clearInterval(tickInterval);
      if (watchId != null) {
        Geolocation.clearWatch(watchId);
      }
    };
  }, []);

  return (
    <View style={styles.hud} pointerEvents="none">
      <Text style={styles.hudTitle}>DHRUVA — sensor + fusion plumbing check</Text>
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
        heading: {headingDeg != null ? `${headingDeg.toFixed(1)}°` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        fused x,y: {fused ? `${fused.x.toFixed(1)}m, ${fused.y.toFixed(1)}m` : '—'}
      </Text>
      <Text style={styles.hudLine}>
        fused v: {fused ? `${(fused.v * 3.6).toFixed(1)} km/h (placeholder input)` : '—'}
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

function AppContent() {
  const insets = useSafeAreaInsets();

  return (
    <View style={styles.container}>
      <MapLibreMap style={styles.map} mapStyle={PLACEHOLDER_MAP_STYLE}>
        <MapLibreCamera initialViewState={{ zoom: 14, center: [0, 0] }} />
      </MapLibreMap>
      <View style={[styles.hudContainer, { top: insets.top + 8 }]}>
        <SensorHud />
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
  hudDivider: {
    marginTop: 6,
    paddingTop: 6,
    borderTopWidth: StyleSheet.hairlineWidth,
    borderTopColor: 'rgba(255,255,255,0.2)',
  },
});

export default App;
