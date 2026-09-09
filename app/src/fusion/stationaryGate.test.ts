/**
 * @format
 */

import {
  computeIsStationary,
  STATIONARY_CHECK_SAMPLES,
  STATIONARY_DYNAMIC_ACCEL_THRESHOLD,
} from './stationaryGate';

function buildRows(n: number, sample: (i: number) => number[]): number[][] {
  const rows: number[][] = [];
  for (let i = 0; i < n; i++) {
    rows.push(sample(i));
  }
  return rows;
}

describe('computeIsStationary', () => {
  test('too few samples defaults to stationary (warm-up safety)', () => {
    expect(computeIsStationary([])).toBe(true);
    expect(computeIsStationary(buildRows(1, () => [0, 0, 9.8, 0, 0, 9.8, 0, 0, 0]))).toBe(true);
    expect(
      computeIsStationary(buildRows(STATIONARY_CHECK_SAMPLES - 1, () => [0, 0, 9.8, 0, 0, 9.8, 0, 0, 0])),
    ).toBe(true);
  });

  test('exactly STATIONARY_CHECK_SAMPLES rows runs the real computation', () => {
    const rows = buildRows(STATIONARY_CHECK_SAMPLES, () => [0.1, 0.1, 9.8, 0.1, 0.1, 9.8, 0.01, 0.01, 0.01]);
    expect(computeIsStationary(rows)).toBe(true);
  });

  test('phone resting at an angle in a hand is classified stationary (real field-test case)', () => {
    const rows = buildRows(30, i => [
      0.4 + (i % 2 === 0 ? 0.02 : -0.02), 7.5, 6.0,
      0.4, 7.5, 6.0,
      0.01, -0.01, 0.02,
    ]);
    expect(computeIsStationary(rows)).toBe(true);
  });

  test('real driving vibration is NOT classified stationary', () => {
    const rows = buildRows(30, i => {
      const wobble = Math.sin(i) * 2.5;
      return [wobble, 0.2, 9.8 + wobble, 0, 0, 9.8, 0.02, 0.01, 0.03];
    });
    expect(computeIsStationary(rows)).toBe(false);
  });

  test('rotating in place with no linear acceleration IS classified stationary (gyro deliberately not a gate signal)', () => {
    const rows = buildRows(30, () => [0.1, 0.1, 9.8, 0.1, 0.1, 9.8, 0.8, 0.3, -0.5]);
    expect(computeIsStationary(rows)).toBe(true);
  });

  test('only looks at the most recent STATIONARY_CHECK_SAMPLES rows, ignoring older garbage', () => {
    const junk = buildRows(50, i => [50, 50, 50 + i, 0, 0, 0, 5, 5, 5]);
    const stationaryTail = buildRows(STATIONARY_CHECK_SAMPLES, () => [0.05, 0.05, 9.8, 0.05, 0.05, 9.8, 0, 0, 0]);
    expect(computeIsStationary([...junk, ...stationaryTail])).toBe(true);
  });

  test('dynamic acceleration above threshold flips to moving', () => {
    // linX = r[0]-r[3]=0, linY=0, linZ chosen so magnitude clears the threshold
    const rows = buildRows(STATIONARY_CHECK_SAMPLES, () => [
      0, 0, 9.8 + STATIONARY_DYNAMIC_ACCEL_THRESHOLD + 0.05, 0, 0, 9.8, 0, 0, 0,
    ]);
    expect(computeIsStationary(rows)).toBe(false);
  });

  test('accel std dev at/above vibration threshold flips to moving even with ~zero dynamic accel', () => {
    // Alternate accel magnitude between two values whose spread yields a std
    // at/above STATIONARY_ACCEL_STD_THRESHOLD, while the per-axis
    // gravity-subtracted vector stays tiny (so signal 1 stays low).
    const rows = buildRows(STATIONARY_CHECK_SAMPLES, i => {
      const z = i % 2 === 0 ? 9.8 - 2.5 : 9.8 + 2.5;
      return [0, 0, z, 0, 0, 9.8, 0, 0, 0];
    });
    expect(computeIsStationary(rows)).toBe(false);
  });

  test('missing gravity/gyro columns fall back to default gravity (0,0,9.8)', () => {
    // Rows with only the 3 accel columns present — r[3..5] are undefined,
    // exercising the `?? 0` / `?? 9.8` defaults.
    const rows = buildRows(STATIONARY_CHECK_SAMPLES, () => [0, 0, 9.8]);
    expect(computeIsStationary(rows)).toBe(true);
  });
});
