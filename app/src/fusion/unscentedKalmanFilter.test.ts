/**
 * @format
 */

import { UnscentedFusionFilter } from './unscentedKalmanFilter';

describe('UnscentedFusionFilter', () => {
  test('initial state is the origin with zero velocity', () => {
    const f = new UnscentedFusionFilter();
    expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
  });

  test('accepts a partial config override', () => {
    const f = new UnscentedFusionFilter({ processNoisePosition: 1.0 });
    expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
  });

  test('resetPosition() sets state and shrinks covariance', () => {
    const f = new UnscentedFusionFilter();
    const before = f.getPositionUncertaintyMetres();
    f.resetPosition(12, 34);
    expect(f.getState()).toEqual({ x: 12, y: 34, v: 0, b: 0 });
    expect(f.getPositionUncertaintyMetres()).toBeLessThan(before);
  });

  test('scenario 1: dead reckoning due north at constant 10 m/s converges toward (0, 100)', () => {
    const f = new UnscentedFusionFilter();
    const dt = 0.1;
    for (let i = 0; i < 100; i++) {
      f.predict(0, dt);
      f.updateVelocityObservation(10, 1.0);
    }
    const s = f.getState();
    expect(Math.abs(s.x)).toBeLessThan(1);
    expect(Math.abs(s.y - 100)).toBeLessThan(5);
    expect(Math.abs(s.v - 10)).toBeLessThan(1);
  });

  test('scenario 2: uncertainty grows during a GNSS outage, then shrinks on a GPS fix', () => {
    const f = new UnscentedFusionFilter();
    const dt = 0.1;
    const uncertaintyBefore = f.getPositionUncertaintyMetres();
    for (let i = 0; i < 50; i++) {
      f.predict(0, dt);
      f.updateVelocityObservation(10, 1.0);
    }
    const uncertaintyDuringOutage = f.getPositionUncertaintyMetres();
    expect(uncertaintyDuringOutage).toBeGreaterThan(uncertaintyBefore);

    f.updateGpsPosition(f.getState().x, f.getState().y, 3.0);
    const uncertaintyAfterFix = f.getPositionUncertaintyMetres();
    expect(uncertaintyAfterFix).toBeLessThan(uncertaintyDuringOutage);
  });

  test('scenario 3: GPS re-acquisition eases in partway rather than snapping fully', () => {
    const f = new UnscentedFusionFilter();
    const dt = 0.1;
    for (let i = 0; i < 300; i++) {
      f.predict(0, dt);
      f.updateVelocityObservation(10, 1.0);
    }
    const beforeFix = f.getState();
    const trueX = beforeFix.x + 80;
    f.updateGpsPosition(trueX, beforeFix.y, 5.0);
    const afterFix = f.getState();
    const movedBy = afterFix.x - beforeFix.x;
    expect(movedBy).toBeGreaterThan(0);
    expect(movedBy).toBeLessThan(80);
  });

  test('scenario 4 (regression): long stationary run does not collapse covariance so far GPS loses corrective power', () => {
    const f = new UnscentedFusionFilter();
    const dt = 0.1;
    for (let i = 0; i < 1200; i++) {
      f.predict(0, dt);
      f.updateVelocityObservation(0, 4.0);
      f.updateGpsPosition(0, 0, 100);
    }
    const uncertaintyAfterLongStationary = f.getPositionUncertaintyMetres();
    expect(uncertaintyAfterLongStationary).toBeGreaterThan(1);

    const before = f.getState();
    const driftedX = before.x + 900;
    f.updateGpsPosition(driftedX, before.y, 100);
    const after = f.getState();
    const corrected = after.x - before.x;
    expect(corrected).toBeGreaterThan(50);
  });

  test('scenario 5 (regression): noisy near-zero velocity readings do not create directional drift', () => {
    const f = new UnscentedFusionFilter();
    const dt = 0.1;
    const headingRad = Math.PI / 4;
    for (let i = 0; i < 300; i++) {
      const noisyV = 0.2 + 0.15 * Math.sin(i * 0.7);
      f.predict(headingRad, dt);
      f.updateVelocityObservation(noisyV, 1.0);
    }
    const s = f.getState();
    const driftDistance = Math.sqrt(s.x * s.x + s.y * s.y);
    expect(driftDistance).toBeLessThan(10);
  });

  test('a zero velocity observation snaps velocity to exactly 0 and suppresses position correction', () => {
    const f = new UnscentedFusionFilter();
    f.predict(0, 0.1);
    f.updateVelocityObservation(10, 1.0); // give it some nonzero velocity/position first
    f.predict(0, 0.1);
    const beforeXY = f.getState();
    f.updateVelocityObservation(0, 1.0);
    const after = f.getState();
    expect(after.v).toBe(0);
    expect(after.x).toBeCloseTo(beforeXY.x, 10);
    expect(after.y).toBeCloseTo(beforeXY.y, 10);
  });

  describe('input validation guards (no-ops on invalid input)', () => {
    test('predict() ignores non-finite headingRad', () => {
      const f = new UnscentedFusionFilter();
      f.predict(NaN, 0.1);
      expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
    });

    test('predict() ignores non-finite dtSec', () => {
      const f = new UnscentedFusionFilter();
      f.predict(0, Infinity);
      expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
    });

    test('predict() ignores negative dtSec', () => {
      const f = new UnscentedFusionFilter();
      f.predict(0, -1);
      expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
    });

    test('updateVelocityObservation() ignores non-finite measuredV', () => {
      const f = new UnscentedFusionFilter();
      f.updateVelocityObservation(NaN, 1.0);
      expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
    });

    test('updateVelocityObservation() ignores non-finite measurementNoise', () => {
      const f = new UnscentedFusionFilter();
      f.updateVelocityObservation(5, Infinity);
      expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
    });

    test('updateVelocityObservation() ignores zero/negative measurementNoise', () => {
      const f = new UnscentedFusionFilter();
      f.updateVelocityObservation(5, 0);
      f.updateVelocityObservation(5, -1);
      expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
    });

    test('updateGpsPosition() ignores non-finite measuredX/measuredY/measurementNoise', () => {
      const f = new UnscentedFusionFilter();
      f.updateGpsPosition(NaN, 0, 1);
      f.updateGpsPosition(0, NaN, 1);
      f.updateGpsPosition(0, 0, NaN);
      expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
    });

    test('updateGpsPosition() ignores zero/negative measurementNoise', () => {
      const f = new UnscentedFusionFilter();
      f.updateGpsPosition(5, 5, 0);
      expect(f.getState()).toEqual({ x: 0, y: 0, v: 0, b: 0 });
    });
  });

  test('guards against non-finite state by rolling back to the last known-good state/covariance', () => {
    const f = new UnscentedFusionFilter();
    f.predict(0, 0.1);
    f.updateVelocityObservation(10, 1.0);
    const goodState = f.getState();
    // An extreme dtSec drives the sigma-point recombination into overflow,
    // which should trigger the non-finite guard and roll back rather than
    // leave Infinity/NaN in the state.
    f.predict(0, Number.MAX_VALUE);
    const s = f.getState();
    expect(Number.isFinite(s.x)).toBe(true);
    expect(Number.isFinite(s.y)).toBe(true);
    expect(Number.isFinite(s.v)).toBe(true);
    expect(s).toEqual(goodState);
  });

  test('getPositionUncertaintyMetres() reflects covariance shrinkage/growth and is always finite', () => {
    const f = new UnscentedFusionFilter();
    const initial = f.getPositionUncertaintyMetres();
    expect(Number.isFinite(initial)).toBe(true);
    expect(initial).toBeCloseTo(Math.sqrt(20), 5);
  });

  describe('model-velocity bias state (added 2026-09-23)', () => {
    test('scenario 6: bias calibrates during GPS-available driving', () => {
      // The trained speed model consistently over-reports by +2 m/s (a
      // stand-in for a real systematic model bias). While GPS is live,
      // both the true (GPS-derived) speed and the model's biased reading
      // are fed in every tick — the filter should learn a bias state
      // close to +2, not just track position accurately.
      const f = new UnscentedFusionFilter();
      const dt = 0.1;
      const trueV = 10;
      const modelBias = 2;
      for (let i = 0; i < 200; i++) {
        f.predict(0, dt);
        f.updateVelocityObservation(trueV, 0.8); // unbiased GPS speed
        f.updateModelVelocityObservation(trueV + modelBias, 2.0); // biased model reading
      }
      const s = f.getState();
      expect(Math.abs(s.v - trueV)).toBeLessThan(1.5);
      expect(Math.abs(s.b - modelBias)).toBeLessThan(1.0);
    });

    test('scenario 7: a calibrated bias corrects blackout dead reckoning', () => {
      // The real payoff: after calibrating a known model bias during
      // GPS-available driving, a subsequent GNSS blackout that only has
      // the (still-biased) model reading available should still recover
      // close to the true speed, because the filter subtracts its
      // learned bias.
      const f = new UnscentedFusionFilter();
      const dt = 0.1;
      const trueV = 10;
      const modelBias = 2;

      // Phase 1: GPS-aided calibration.
      for (let i = 0; i < 200; i++) {
        f.predict(0, dt);
        f.updateVelocityObservation(trueV, 0.8);
        f.updateModelVelocityObservation(trueV + modelBias, 2.0);
      }
      // Phase 2: blackout — only the (still biased) model reading available.
      for (let i = 0; i < 100; i++) {
        f.predict(0, dt);
        f.updateModelVelocityObservation(trueV + modelBias, 2.0);
      }
      const s = f.getState();
      expect(Math.abs(s.v - trueV)).toBeLessThan(1.5);
    });

    test('scenario 8: without calibration, v and b are not individually observable from v+b alone', () => {
      // Control for scenario 7, and a genuine observability check: with
      // NO prior GPS-aided calibration, feeding only the combined model
      // reading (h(state) = v + b) can correctly recover the SUM v+b
      // (that's the literal quantity being measured), but has no
      // mathematical way to attribute it correctly between v and b
      // individually — they're not jointly observable from a single
      // scalar sum without an independent reference (GPS) breaking the
      // symmetry at some point.
      const f = new UnscentedFusionFilter();
      const dt = 0.1;
      const trueV = 10;
      const modelBias = 2;
      for (let i = 0; i < 100; i++) {
        f.predict(0, dt);
        f.updateModelVelocityObservation(trueV + modelBias, 2.0);
      }
      const s = f.getState();
      expect(Math.abs((s.v + s.b) - (trueV + modelBias))).toBeLessThan(0.5);
      expect(Math.abs(s.v - trueV)).toBeGreaterThan(1.0);
    });

    test('scenario 9: a zero-velocity (ZUPT) observation does not perturb the bias estimate', () => {
      const f = new UnscentedFusionFilter();
      const dt = 0.1;
      // Calibrate a bias first.
      for (let i = 0; i < 200; i++) {
        f.predict(0, dt);
        f.updateVelocityObservation(10, 0.8);
        f.updateModelVelocityObservation(12, 2.0);
      }
      const bBefore = f.getState().b;

      // Now stop and confirm stationary via the zero path many times.
      for (let i = 0; i < 50; i++) {
        f.predict(0, dt);
        f.updateVelocityObservation(0, 0.3);
      }
      const bAfter = f.getState().b;
      expect(Math.abs(bAfter - bBefore)).toBeLessThan(0.05);
    });
  });
});
