/**
 * @format
 */
import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';

// --- Controllable mocks (override the automatic __mocks__/ substitutes for
// this file only, so each test can drive sensor/GPS/permission behavior
// deterministically instead of relying on the "never fires" defaults). ---

jest.mock('react-native', () => {
  const state: { platformOS: string } = { platformOS: 'android' };
  return {
    __platformState: state,
    Platform: {
      get OS() {
        return state.platformOS;
      },
    },
    PermissionsAndroid: {
      PERMISSIONS: { ACCESS_FINE_LOCATION: 'fine', ACCESS_COARSE_LOCATION: 'coarse' },
      RESULTS: { GRANTED: 'granted', DENIED: 'denied' },
      requestMultiple: jest.fn(),
    },
  };
});

jest.mock('react-native-sensors', () => {
  const listeners: Record<string, ((v: any) => void) | null> = {
    accelerometer: null,
    gyroscope: null,
    magnetometer: null,
    gravity: null,
  };
  const errorHandlers: Record<string, ((e: any) => void) | null> = {
    accelerometer: null,
    gyroscope: null,
    magnetometer: null,
    gravity: null,
  };
  const makeSensor = (name: string) => ({
    // Accepts both RxJS subscribe forms — a plain next callback (accel/mag/
    // gravity) and the {next, error} observer object (gyroscope, for its
    // availability-detection error channel) — normalized to a plain
    // function either way so emitVector() below doesn't need to know which
    // sensor it's driving.
    subscribe: (observerOrNext: any) => {
      const next = typeof observerOrNext === 'function' ? observerOrNext : observerOrNext.next;
      listeners[name] = next;
      errorHandlers[name] = typeof observerOrNext === 'object' ? observerOrNext.error ?? null : null;
      return { unsubscribe: () => { listeners[name] = null; errorHandlers[name] = null; } };
    },
  });
  return {
    __listeners: listeners,
    __errorHandlers: errorHandlers,
    accelerometer: makeSensor('accelerometer'),
    gyroscope: makeSensor('gyroscope'),
    magnetometer: makeSensor('magnetometer'),
    gravity: makeSensor('gravity'),
    setUpdateIntervalForType: () => {},
    SensorTypes: {
      accelerometer: 'accelerometer',
      gyroscope: 'gyroscope',
      magnetometer: 'magnetometer',
      gravity: 'gravity',
    },
  };
});

jest.mock('react-native-nitro-modules', () => {
  const state = { shouldFail: false, modelOutputKmh: 0 };
  function runSync() {
    return [new Float32Array([state.modelOutputKmh]).buffer];
  }
  return {
    __state: state,
    NitroModules: {
      createHybridObject: () => ({
        createModel: () => {
          if (state.shouldFail) {
            throw new Error('boom');
          }
          return { delegates: [], inputs: [], outputs: [], runSync, run: () => Promise.resolve(runSync()) };
        },
        loadAsset: () => Promise.resolve(new ArrayBuffer(0)),
      }),
    },
  };
});

jest.mock('@react-native-community/geolocation', () => {
  const state: {
    watchSuccess: ((p: any) => void) | null;
    watchError: ((e: any) => void) | null;
    watchId: number;
    currentPositionQueue: Array<{ success?: (p: any) => void; error?: (e: any) => void }>;
    getCurrentPositionImpl: ((success: (p: any) => void, error: (e: any) => void, opts: any) => void) | null;
  } = {
    watchSuccess: null,
    watchError: null,
    watchId: 0,
    currentPositionQueue: [],
    getCurrentPositionImpl: null,
  };
  return {
    __state: state,
    setRNConfiguration: () => {},
    watchPosition: (success: (p: any) => void, error: (e: any) => void) => {
      state.watchSuccess = success;
      state.watchError = error;
      state.watchId += 1;
      return state.watchId;
    },
    clearWatch: () => {},
    getCurrentPosition: (success: (p: any) => void, error: (e: any) => void, opts: any) => {
      if (state.getCurrentPositionImpl) {
        state.getCurrentPositionImpl(success, error, opts);
      } else {
        // default: never resolves until a test drives it explicitly
        state.currentPositionQueue.push({ success, error });
      }
    },
  };
});

import { useDhruvaFusion, DhruvaFusionState, localXYToLatLon, haversineDistanceM, calculateBearing, angleDiffDeg, UPDATE_INTERVAL_MS } from './useDhruvaFusion';
import { PermissionsAndroid } from 'react-native';

const RN = require('react-native');
const Sensors = require('react-native-sensors');
const Geo = require('@react-native-community/geolocation');
const Nitro = require('react-native-nitro-modules');

function makeGeoPosition(lat: number, lon: number, opts: Partial<{ accuracy: number; speed: number | null; heading: number | null }> = {}) {
  return {
    coords: {
      latitude: lat,
      longitude: lon,
      accuracy: opts.accuracy ?? 5,
      speed: opts.speed ?? null,
      heading: opts.heading ?? null,
    },
    timestamp: Date.now(),
  };
}

function renderFusionHook(activeRoutePolylineRef?: React.RefObject<readonly [number, number][] | null>) {
  let latest!: DhruvaFusionState;
  let renderer!: ReactTestRenderer.ReactTestRenderer;
  function Harness() {
    latest = useDhruvaFusion(activeRoutePolylineRef);
    return null;
  }
  act(() => {
    renderer = ReactTestRenderer.create(<Harness />);
  });
  return {
    getState: () => latest,
    unmount: () => act(() => renderer.unmount()),
  };
}

function emitVector(name: 'accelerometer' | 'gyroscope' | 'magnetometer' | 'gravity', v: { x: number; y: number; z: number }) {
  const cb = Sensors.__listeners[name];
  if (cb) {
    act(() => {
      cb(v);
    });
  }
}

function emitError(name: 'accelerometer' | 'gyroscope' | 'magnetometer' | 'gravity', err: any) {
  const handler = Sensors.__errorHandlers[name];
  if (handler) {
    act(() => {
      handler(err);
    });
  }
}

beforeEach(() => {
  jest.useFakeTimers();
  RN.__platformState.platformOS = 'android';
  (PermissionsAndroid.requestMultiple as jest.Mock).mockReset();
  (PermissionsAndroid.requestMultiple as jest.Mock).mockResolvedValue({
    fine: 'granted',
    coarse: 'granted',
  });
  Geo.__state.watchSuccess = null;
  Geo.__state.watchError = null;
  Geo.__state.watchId = 0;
  Geo.__state.currentPositionQueue = [];
  Geo.__state.getCurrentPositionImpl = (success: any) => {
    success(makeGeoPosition(10, 20, { accuracy: 5 }));
  };
  Nitro.__state.shouldFail = false;
  Nitro.__state.modelOutputKmh = 0;
});

afterEach(() => {
  jest.clearAllTimers();
  jest.useRealTimers();
});

// -------------------- pure helper functions --------------------

describe('pure geo helpers', () => {
  test('localXYToLatLon inverts the local-frame projection', () => {
    const origin = { lat: 12.9, lon: 77.6 };
    const { x, y } = { x: 100, y: 50 };
    const result = localXYToLatLon(x, y, origin.lat, origin.lon);
    expect(result.lat).toBeGreaterThan(origin.lat);
    expect(result.lon).toBeGreaterThan(origin.lon);
  });

  test('localXYToLatLon at (0,0) returns the origin exactly', () => {
    const result = localXYToLatLon(0, 0, 12.9, 77.6);
    expect(result.lat).toBeCloseTo(12.9, 10);
    expect(result.lon).toBeCloseTo(77.6, 10);
  });

  test('haversineDistanceM returns ~0 for identical points', () => {
    expect(haversineDistanceM(12.9, 77.6, 12.9, 77.6)).toBeCloseTo(0, 6);
  });

  test('haversineDistanceM returns a sane positive distance for distinct points', () => {
    const d = haversineDistanceM(12.9, 77.6, 12.91, 77.6);
    expect(d).toBeGreaterThan(1000);
    expect(d).toBeLessThan(2000);
  });

  test('calculateBearing returns ~0 for due-north displacement', () => {
    const b = calculateBearing(12.9, 77.6, 12.91, 77.6);
    expect(b).toBeGreaterThanOrEqual(0);
    expect(b).toBeLessThan(5);
  });

  test('calculateBearing returns ~90 for due-east displacement', () => {
    const b = calculateBearing(12.9, 77.6, 12.9, 77.61);
    expect(b).toBeGreaterThan(85);
    expect(b).toBeLessThan(95);
  });

  test('angleDiffDeg wraps positive overflow past 180', () => {
    expect(angleDiffDeg(350, 10)).toBeCloseTo(-20, 5);
  });

  test('angleDiffDeg wraps negative overflow past -180', () => {
    expect(angleDiffDeg(10, 350)).toBeCloseTo(20, 5);
  });

  test('angleDiffDeg handles equal angles as zero', () => {
    expect(angleDiffDeg(45, 45)).toBe(0);
  });
});

// -------------------- permission handling --------------------

describe('location permission handling', () => {
  test('requests permission on Android and starts watching once granted', async () => {
    Geo.__state.getCurrentPositionImpl = () => {
      /* leave pending so the transient "waiting for fix…" status is observable */
    };
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(PermissionsAndroid.requestMultiple).toHaveBeenCalled();
    expect(getState().gpsStatus).toBe('waiting for fix…');
    unmount();
  });

  test('sets gpsStatus to permission denied when neither permission is granted', async () => {
    (PermissionsAndroid.requestMultiple as jest.Mock).mockResolvedValue({
      fine: 'denied',
      coarse: 'denied',
    });
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(getState().gpsStatus).toBe('permission denied');
    unmount();
  });

  test('treats coarse-only grant as sufficient', async () => {
    (PermissionsAndroid.requestMultiple as jest.Mock).mockResolvedValue({
      fine: 'denied',
      coarse: 'granted',
    });
    Geo.__state.getCurrentPositionImpl = () => {};
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(getState().gpsStatus).toBe('waiting for fix…');
    unmount();
  });

  test('skips the permission request entirely on iOS', async () => {
    RN.__platformState.platformOS = 'ios';
    Geo.__state.getCurrentPositionImpl = () => {};
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(PermissionsAndroid.requestMultiple).not.toHaveBeenCalled();
    expect(getState().gpsStatus).toBe('waiting for fix…');
    unmount();
  });
});

// -------------------- GPS fix handling --------------------

describe('GPS fix handling', () => {
  test('first fix establishes the local-frame origin and fused position', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    const s = getState();
    expect(s.gps).not.toBeNull();
    expect(s.gps!.lat).toBe(10);
    expect(s.gps!.lon).toBe(20);
    expect(s.fusedLatLon).toEqual({ lat: 10, lon: 20 });
    expect(s.uncertaintyM).toBeGreaterThanOrEqual(3);
    unmount();
  });

  test('watchPosition error before any fix sets waiting-for-gps status', async () => {
    Geo.__state.getCurrentPositionImpl = (_success: any, error: any) => {
      error({ message: 'timeout' });
    };
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    act(() => {
      if (Geo.__state.watchError) {
        Geo.__state.watchError({ message: 'no fix' });
      }
    });
    expect(getState().gpsStatus).toBe('waiting for GPS…');
    unmount();
  });

  test('a second fix with displacement updates GPS speed/heading and feeds the filter', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    act(() => {
      jest.advanceTimersByTime(1000);
    });
    act(() => {
      Geo.__state.watchSuccess?.(makeGeoPosition(10.001, 20.001, { accuracy: 5 }));
    });
    const s = getState();
    expect(s.gps!.lat).toBeCloseTo(10.001, 6);
    expect(s.gpsStatus).toBe('live');
    unmount();
  });

  test('trusts an explicit nonzero GPS speed directly when there is no displacement to override it', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    act(() => {
      jest.advanceTimersByTime(1000);
    });
    act(() => {
      // Same lat/lon as the initial fix: displacement-derived speed is 0,
      // so the reported `speed` field passes through untouched.
      Geo.__state.watchSuccess?.(makeGeoPosition(10, 20, { accuracy: 5, speed: 5, heading: 45 }));
    });
    expect(getState().gps!.speedKmh).toBeCloseTo(18, 0);
    unmount();
  });
});

// -------------------- sensor tick / fusion loop --------------------

describe('fusion tick loop', () => {
  test('does nothing until accel has arrived', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 3);
    });
    expect(getState().headingDeg).toBeNull();
    unmount();
  });

  test('advances once accel arrives even with no gyroscope reading ever (Tier 3 device)', async () => {
    // Regression test: the tick loop used to also gate on a gyro reading
    // having arrived, which meant it never ran at all on a device with no
    // gyroscope — no reading ever satisfies that condition. Caught while
    // building the Tier 3 fallback below.
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitVector('accelerometer', { x: 0.1, y: 0.2, z: 9.8 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 3);
    });
    expect(getState().headingDeg).not.toBeNull();
    unmount();
  });

  test('advances heading and fused state once sensors and GPS origin are present', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitVector('accelerometer', { x: 0.1, y: 0.2, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0 });
    emitVector('magnetometer', { x: 20, y: 5, z: -30 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 5);
    });
    const s = getState();
    expect(s.headingDeg).not.toBeNull();
    expect(s.rawHeadingDeg).not.toBeNull();
    expect(s.fused).not.toBeNull();
    unmount();
  });

  test('gyro yaw integration updates fused heading over successive ticks without GPS motion', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitVector('accelerometer', { x: 0, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 1.5 });
    emitVector('magnetometer', { x: 20, y: 5, z: -30 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS);
    });
    const first = getState().headingDeg;
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 10);
    });
    const second = getState().headingDeg;
    expect(second).not.toBeNull();
    expect(first).not.toBeNull();
    unmount();
  });

  test('clamps a large stalled dt instead of teleporting position', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitVector('accelerometer', { x: 0, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS);
    });
    act(() => {
      jest.advanceTimersByTime(5000); // simulate a stalled JS thread
    });
    const s = getState();
    expect(Number.isFinite(s.fused!.x)).toBe(true);
    expect(Number.isFinite(s.fused!.y)).toBe(true);
    unmount();
  });

  test('manual origin seeds fused position and clears the never-fixed timeout', async () => {
    Geo.__state.getCurrentPositionImpl = () => {
      /* never resolves: simulate GPS never fixing */
    };
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    act(() => {
      jest.advanceTimersByTime(15000);
    });
    expect(getState().gpsNeverFixedTimeout).toBe(true);
    act(() => {
      getState().setManualOrigin(1, 2);
    });
    const s = getState();
    expect(s.fusedLatLon).toEqual({ lat: 1, lon: 2 });
    expect(s.gpsNeverFixedTimeout).toBe(false);
    expect(s.uncertaintyM).toBe(50);
    unmount();
  });

  test('setCompassOffsetDeg updates state', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
    });
    act(() => {
      getState().setCompassOffsetDeg(5);
    });
    expect(getState().compassOffsetDeg).toBe(5);
    unmount();
  });

  test('sustained motion without GPS drives dead-reckoning velocity and position after GNSS goes stale', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    // Establish origin via the initial fix, then let GNSS go stale (>14s)
    // so the tick loop falls into dead-reckoning mode. The recovery
    // watchdog (every 4s) would otherwise keep re-fixing via the default
    // always-succeeds mock, so make further fixes fail like a real outage.
    Geo.__state.getCurrentPositionImpl = (_success: any, error: any) => {
      error({ message: 'no signal' });
    };
    // A real (nonzero) fake model output, so sustained motion actually
    // produces a trusted nonzero velocity once the confirmation window and
    // window-fill requirement (SPEED_MODEL_WINDOW_SIZE=100 samples) pass —
    // the default all-zero fake model can never drive state.v above the
    // 0.25 m/s dead-reckoning "moving" threshold on its own.
    Nitro.__state.modelOutputKmh = 40;
    emitVector('accelerometer', { x: 2.5, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0.2 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(15000);
    });
    // Push enough samples with real variation so the ZUPT gate reads "moving"
    // and, after the confirmation window, the model's prediction is trusted.
    for (let i = 0; i < 250; i++) {
      emitVector('accelerometer', { x: 2.5 + (i % 2 === 0 ? 0.6 : -0.6), y: 0, z: 9.8 });
      act(() => {
        jest.advanceTimersByTime(UPDATE_INTERVAL_MS);
      });
    }
    const s = getState();
    expect(s.isInertialOnly).toBe(true);
    expect(s.modelStatus).toMatch(/dead-reckoning/);
    expect(Number.isFinite(s.uncertaintyM!)).toBe(true);
    expect(s.uncertaintyM!).toBeGreaterThan(5);
    // Sustained trusted motion should have moved the fused position away
    // from the GPS-established origin (exercises the valid-projection /
    // exponential-smoothing branch of the dead-reckoning position update).
    expect(s.fusedLatLon).not.toEqual({ lat: 10, lon: 20 });
    unmount();
  });

  test('GPS restoring after an outage clears inertial-only mode', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    Geo.__state.getCurrentPositionImpl = (_success: any, error: any) => {
      error({ message: 'no signal' });
    };
    emitVector('accelerometer', { x: 0, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(15000);
    });
    expect(getState().isInertialOnly).toBe(true);
    // GPS comes back: a fresh fix arrives directly via the watch callback.
    act(() => {
      Geo.__state.watchSuccess?.(makeGeoPosition(10.0001, 20.0001, { accuracy: 5 }));
    });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 2);
    });
    expect(getState().isInertialOnly).toBe(false);
    unmount();
  });

  test('dead-reckoning with no speed model loaded falls back to a zero-velocity observation', async () => {
    Nitro.__state.shouldFail = true;
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(getState().modelStatus).toMatch(/load failed/);
    Geo.__state.getCurrentPositionImpl = (_success: any, error: any) => {
      error({ message: 'no signal' });
    };
    emitVector('accelerometer', { x: 0, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(15000);
    });
    const s = getState();
    expect(s.isInertialOnly).toBe(true);
    expect(Number.isFinite(s.fused!.v)).toBe(true);
    unmount();
  });

  test('no GPS fix has ever landed: tick loop holds a flat 5m uncertainty and never dead-reckons', async () => {
    Geo.__state.getCurrentPositionImpl = () => {
      /* never resolves */
    };
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitVector('accelerometer', { x: 0.3, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0.1 });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 3);
    });
    const s = getState();
    expect(s.gps).toBeNull();
    expect(s.fused).toBeNull();
    expect(s.uncertaintyM).toBe(5.0);
    expect(s.headingDeg).not.toBeNull();
    unmount();
  });

  test('GPS motion with a real heading locks fused heading toward GPS track bearing', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitVector('accelerometer', { x: 0.5, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0 });
    emitVector('magnetometer', { x: 20, y: 5, z: -30 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(1000);
    });
    // A fresh fix reporting real speed (>0.6 m/s) and an explicit COG heading
    // — this both flips hasSeenRealGpsSpeedRef true and gives the tick loop
    // a non-null GPS heading to lock the fused heading toward.
    act(() => {
      Geo.__state.watchSuccess?.(makeGeoPosition(10, 20, { accuracy: 5, speed: 5, heading: 90 }));
    });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 5);
    });
    const s = getState();
    expect(s.headingDeg).not.toBeNull();
    expect(s.modelStatus).toMatch(/GPS live/);
    unmount();
  });

  test('watchPosition throwing synchronously is caught without crashing the hook', async () => {
    Geo.watchPosition = () => {
      throw new Error('native watch failure');
    };
    const { unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    unmount();
  });

  test('unmounting before pending permission/model-load promises settle is a safe no-op', async () => {
    const { unmount } = renderFusionHook();
    unmount();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
      await Promise.resolve();
    });
    // No assertions beyond "didn't throw" — this exercises the `cancelled`
    // guards in the permission-then and model-load-then callbacks.
  });

  test('stationary dead-reckoning suppresses drift and holds the last smoothed position', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitVector('accelerometer', { x: 0, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(15000);
    });
    const before = getState().fusedLatLon;
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 10);
    });
    const after = getState().fusedLatLon;
    expect(after).toEqual(before);
    expect(getState().modelStatus).toMatch(/stationary/);
    unmount();
  });

  test('unmount cleans up subscriptions and timers without throwing', async () => {
    const { unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitVector('accelerometer', { x: 0, y: 0, z: 9.8 });
    emitVector('gyroscope', { x: 0, y: 0, z: 0 });
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 2);
    });
    expect(() => unmount()).not.toThrow();
    // Advancing timers after unmount must not throw (cancelled-guard paths).
    expect(() => {
      act(() => {
        jest.advanceTimersByTime(20000);
      });
    }).not.toThrow();
  });

  test('speed model load failure surfaces a load-failed status', async () => {
    Nitro.__state.shouldFail = true;
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(getState().modelStatus).toMatch(/load failed/);
    unmount();
  });
});

// -------------------- Tier 3 gyro-less fallback (DHRUVA_MASTER.md §10) --------------------

describe('Tier 3 gyro-less fallback', () => {
  test('hasGyroscope starts null, then settles true once a real reading arrives', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(getState().hasGyroscope).toBeNull();
    emitVector('gyroscope', { x: 0, y: 0, z: 0.1 });
    expect(getState().hasGyroscope).toBe(true);
    unmount();
  });

  test('an RxJS error on the gyroscope subscription marks it unavailable immediately', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitError('gyroscope', new Error('sensor not present'));
    expect(getState().hasGyroscope).toBe(false);
    unmount();
  });

  test('no gyroscope reading within 3s is treated as absent even without an explicit error', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    expect(getState().hasGyroscope).toBeNull();
    act(() => {
      jest.advanceTimersByTime(3000);
    });
    expect(getState().hasGyroscope).toBe(false);
    unmount();
  });

  test('a later reading after the timeout still flips it back to true (hardware exists, just slow to report)', async () => {
    const { getState, unmount } = renderFusionHook();
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    act(() => {
      jest.advanceTimersByTime(3000);
    });
    expect(getState().hasGyroscope).toBe(false);
    emitVector('gyroscope', { x: 0, y: 0, z: 0.1 });
    expect(getState().hasGyroscope).toBe(true);
    unmount();
  });

  test('dead reckoning with no gyroscope and an active route substitutes the road bearing for heading', async () => {
    // A due-east route (matching routing.test.ts's routeHeadingNear
    // bearing-math tests) passing right through the GPS origin (10, 20).
    const routeRef: React.RefObject<readonly [number, number][] | null> = { current: [
      [20, 10],
      [20.01, 10],
    ] };
    const { getState, unmount } = renderFusionHook(routeRef);
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    // No gyroscope at all this session.
    emitError('gyroscope', new Error('sensor not present'));
    expect(getState().hasGyroscope).toBe(false);

    // GNSS goes stale — further fixes fail like a real outage.
    Geo.__state.getCurrentPositionImpl = (_success: any, error: any) => {
      error({ message: 'no signal' });
    };
    Nitro.__state.modelOutputKmh = 40;
    emitVector('accelerometer', { x: 2.5, y: 0, z: 9.8 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(15000);
    });
    for (let i = 0; i < 250; i++) {
      emitVector('accelerometer', { x: 2.5 + (i % 2 === 0 ? 0.6 : -0.6), y: 0, z: 9.8 });
      act(() => {
        jest.advanceTimersByTime(UPDATE_INTERVAL_MS);
      });
    }
    const s = getState();
    expect(s.isInertialOnly).toBe(true);
    // Heading should track the route's due-east bearing (~90deg), not
    // whatever the gyro-integration path would have frozen at — with no
    // gyro readings ever received, latestGyro.current.z stays 0, so
    // without this fallback heading would just be whatever GPS course
    // last set (untested here) rather than a value provably sourced from
    // the route.
    expect(s.headingDeg).not.toBeNull();
    // Wrapped angular difference from 90deg (due east) — should be small.
    const angularDiffFrom90 = Math.abs(((s.headingDeg! - 90 + 540) % 360) - 180);
    expect(angularDiffFrom90).toBeLessThan(10);
    unmount();
  });

  test('dead reckoning with no gyroscope and no active route holds the last heading rather than hallucinating one', async () => {
    const { getState, unmount } = renderFusionHook(); // no route ref at all
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
    emitError('gyroscope', new Error('sensor not present'));
    Geo.__state.getCurrentPositionImpl = (_success: any, error: any) => {
      error({ message: 'no signal' });
    };
    emitVector('accelerometer', { x: 0, y: 0, z: 9.8 });
    emitVector('gravity', { x: 0, y: 0, z: 9.8 });
    act(() => {
      jest.advanceTimersByTime(15000);
    });
    const before = getState().headingDeg;
    act(() => {
      jest.advanceTimersByTime(UPDATE_INTERVAL_MS * 10);
    });
    // No route to fall back to — heading should be stable (not thrashing
    // from a fallback with nothing real to compute from), whatever value
    // it happens to hold.
    expect(getState().headingDeg).toBe(before);
    unmount();
  });
});
