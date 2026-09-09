/**
 * @format
 */

import { loadSpeedModel, SpeedModel, SPEED_MODEL_WINDOW_SIZE, SpeedModelSample } from './speedModel';
import type { TensorflowModel } from 'react-native-fast-tflite';

function stationarySample(): SpeedModelSample {
  return {
    accelX: 0.1, accelY: 0.1, accelZ: 9.8,
    gravX: 0.1, gravY: 0.1, gravZ: 9.8,
    gyroX: 0.01, gyroY: -0.01, gyroZ: 0.02,
  };
}

function drivingVibrationSample(i: number): SpeedModelSample {
  const wobble = Math.sin(i) * 2.5;
  return {
    accelX: wobble, accelY: 0.2, accelZ: 9.8 + wobble,
    gravX: 0, gravY: 0, gravZ: 9.8,
    gyroX: 0.02, gyroY: 0.01, gyroZ: 0.03,
  };
}

function makeFakeModel(runSyncImpl: () => ArrayBuffer[]): TensorflowModel {
  return {
    delegates: [],
    inputs: [],
    outputs: [],
    runSync: runSyncImpl,
    run: () => Promise.resolve(runSyncImpl()),
  } as unknown as TensorflowModel;
}

describe('loadSpeedModel', () => {
  test('resolves a model created via NitroModules from the embedded base64 asset', async () => {
    const model = await loadSpeedModel();
    expect(model).toBeTruthy();
    expect(typeof (model as any).runSync).toBe('function');
  });
});

describe('SpeedModel', () => {
  test('isReady() is false until the rolling window fills to SPEED_MODEL_WINDOW_SIZE', () => {
    const model = makeFakeModel(() => [new Float32Array([0]).buffer]);
    const sm = new SpeedModel(model);
    expect(sm.isReady()).toBe(false);
    for (let i = 0; i < SPEED_MODEL_WINDOW_SIZE - 1; i++) {
      sm.pushSample(stationarySample());
    }
    expect(sm.isReady()).toBe(false);
    sm.pushSample(stationarySample());
    expect(sm.isReady()).toBe(true);
  });

  test('predictVelocityMs() returns null before the window is full', () => {
    const model = makeFakeModel(() => [new Float32Array([0]).buffer]);
    const sm = new SpeedModel(model);
    sm.pushSample(stationarySample());
    expect(sm.predictVelocityMs()).toBeNull();
  });

  test('pushSample() drops non-finite samples rather than poisoning the window', () => {
    const model = makeFakeModel(() => [new Float32Array([0]).buffer]);
    const sm = new SpeedModel(model);
    const bad: SpeedModelSample = { ...stationarySample(), accelX: NaN };
    for (let i = 0; i < SPEED_MODEL_WINDOW_SIZE; i++) {
      sm.pushSample(bad);
    }
    expect(sm.isReady()).toBe(false);
  });

  test('the rolling window slides once it exceeds SPEED_MODEL_WINDOW_SIZE (oldest sample dropped)', () => {
    const model = makeFakeModel(() => [new Float32Array([0]).buffer]);
    const sm = new SpeedModel(model);
    for (let i = 0; i < SPEED_MODEL_WINDOW_SIZE + 20; i++) {
      sm.pushSample(stationarySample());
    }
    expect(sm.isReady()).toBe(true);
  });

  test('isLikelyStationary() delegates to the stationary gate on the current rows', () => {
    const model = makeFakeModel(() => [new Float32Array([0]).buffer]);
    const smStill = new SpeedModel(model);
    for (let i = 0; i < 10; i++) smStill.pushSample(stationarySample());
    expect(smStill.isLikelyStationary()).toBe(true);

    const smMoving = new SpeedModel(model);
    for (let i = 0; i < 10; i++) smMoving.pushSample(drivingVibrationSample(i));
    expect(smMoving.isLikelyStationary()).toBe(false);
  });

  test('predictVelocityMs() returns 0 and skips inference entirely while stationary', () => {
    let called = false;
    const model = makeFakeModel(() => {
      called = true;
      return [new Float32Array([50]).buffer]; // would be a nonzero speed if it ran
    });
    const sm = new SpeedModel(model);
    for (let i = 0; i < SPEED_MODEL_WINDOW_SIZE; i++) {
      sm.pushSample(stationarySample());
    }
    expect(sm.predictVelocityMs()).toBe(0);
    expect(called).toBe(false);
  });

  test('predictVelocityMs() runs inference and converts km/h to m/s when not stationary', () => {
    const model = makeFakeModel(() => [new Float32Array([36]).buffer]); // 36 km/h -> 10 m/s
    const sm = new SpeedModel(model);
    for (let i = 0; i < SPEED_MODEL_WINDOW_SIZE; i++) {
      sm.pushSample(drivingVibrationSample(i));
    }
    expect(sm.predictVelocityMs()).toBeCloseTo(10, 5);
  });

  test('predictVelocityMs() falls back to the last known-good velocity on a non-finite model output', () => {
    let callCount = 0;
    const model = makeFakeModel(() => {
      callCount += 1;
      // First call returns a valid reading, second returns NaN.
      return callCount === 1 ? [new Float32Array([36]).buffer] : [new Float32Array([NaN]).buffer];
    });
    const sm = new SpeedModel(model);
    for (let i = 0; i < SPEED_MODEL_WINDOW_SIZE; i++) {
      sm.pushSample(drivingVibrationSample(i));
    }
    const first = sm.predictVelocityMs();
    expect(first).toBeCloseTo(10, 5);

    sm.pushSample(drivingVibrationSample(SPEED_MODEL_WINDOW_SIZE));
    const second = sm.predictVelocityMs();
    expect(second).toBe(first);
  });
});
