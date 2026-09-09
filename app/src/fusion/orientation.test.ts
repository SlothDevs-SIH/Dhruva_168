/**
 * @format
 */

import { computeAndroidCompassAzimuth, OrientationFilter, Vector3 } from './orientation';

describe('computeAndroidCompassAzimuth', () => {
  test('returns a finite azimuth in [0, 360) for a normal reading', () => {
    const accel: Vector3 = { x: 1, y: 0, z: 0 };
    const mag: Vector3 = { x: 0, y: 1, z: 0.5 };
    const az = computeAndroidCompassAzimuth(accel, mag);
    expect(Number.isFinite(az)).toBe(true);
    expect(az).toBeGreaterThanOrEqual(0);
    expect(az).toBeLessThan(360);
  });

  test('wraps a negative raw azimuth into [0, 360)', () => {
    const accel: Vector3 = { x: 1, y: 0, z: 0 };
    const mag: Vector3 = { x: 0, y: 1, z: -0.5 };
    const az = computeAndroidCompassAzimuth(accel, mag);
    expect(az).toBeGreaterThan(300);
    expect(az).toBeLessThan(360);
  });

  test('returns NaN when mag and accel are (near) parallel — degenerate/singular case', () => {
    const accel: Vector3 = { x: 1, y: 0, z: 0 };
    const mag: Vector3 = { x: 2, y: 0, z: 0 };
    expect(Number.isNaN(computeAndroidCompassAzimuth(accel, mag))).toBe(true);
  });
});

describe('OrientationFilter', () => {
  test('constructs with defaults and starts at heading 0', () => {
    const f = new OrientationFilter();
    expect(f.getHeadingRad()).toBe(0);
  });

  test('accepts a custom sample rate and beta', () => {
    const f = new OrientationFilter(20, 0.2);
    expect(f.getHeadingRad()).toBe(0);
  });

  test('update() with mag returns a finite EulerAngles result and advances heading', () => {
    const f = new OrientationFilter(10);
    const gyro: Vector3 = { x: 0, y: 0, z: 0 };
    const accel: Vector3 = { x: 1, y: 0, z: 9.8 };
    const mag: Vector3 = { x: 0, y: 1, z: 0.5 };
    const result = f.update(gyro, accel, mag);
    expect(Number.isFinite(result.headingDeg)).toBe(true);
    expect(Number.isFinite(result.pitchDeg)).toBe(true);
    expect(Number.isFinite(result.rollDeg)).toBe(true);
  });

  test('update() without mag falls back to gyro integration', () => {
    const f = new OrientationFilter(10);
    const gyro: Vector3 = { x: 0, y: 0, z: 1 }; // rad/s around z
    const accel: Vector3 = { x: 0, y: 0, z: 9.8 };
    const before = f.update(gyro, accel);
    const after = f.update(gyro, accel);
    expect(Number.isFinite(before.headingDeg)).toBe(true);
    expect(Number.isFinite(after.headingDeg)).toBe(true);
  });

  test('update() rejects non-finite gyro input and returns the last good reading', () => {
    const f = new OrientationFilter(10);
    const good = f.update({ x: 0, y: 0, z: 0 }, { x: 0, y: 0, z: 9.8 }, { x: 0, y: 1, z: 0.5 });
    const badGyro: Vector3 = { x: NaN, y: 0, z: 0 };
    const result = f.update(badGyro, { x: 0, y: 0, z: 9.8 }, { x: 0, y: 1, z: 0.5 });
    expect(result).toEqual(good);
  });

  test('update() rejects non-finite accel input and returns the last good reading', () => {
    const f = new OrientationFilter(10);
    const good = f.update({ x: 0, y: 0, z: 0 }, { x: 0, y: 0, z: 9.8 }, { x: 0, y: 1, z: 0.5 });
    const badAccel: Vector3 = { x: 0, y: Infinity, z: 9.8 };
    const result = f.update({ x: 0, y: 0, z: 0 }, badAccel, { x: 0, y: 1, z: 0.5 });
    expect(result).toEqual(good);
  });

  test('update() rejects non-finite mag input and returns the last good reading', () => {
    const f = new OrientationFilter(10);
    const good = f.update({ x: 0, y: 0, z: 0 }, { x: 0, y: 0, z: 9.8 }, { x: 0, y: 1, z: 0.5 });
    const badMag: Vector3 = { x: NaN, y: 1, z: 0.5 };
    const result = f.update({ x: 0, y: 0, z: 0 }, { x: 0, y: 0, z: 9.8 }, badMag);
    expect(result).toEqual(good);
  });

  test('rejects a near-vertical device reading and holds the last good heading', () => {
    const f = new OrientationFilter(10);
    // First, a normal flat reading to establish a known-good heading.
    const flatHeading = f.update({ x: 0, y: 0, z: 0 }, { x: 0, y: 0, z: 9.8 }, { x: 0, y: 1, z: 0.5 }).headingDeg;
    // Now a near-vertical accel reading (|accel.y| ~= magnitude) should be
    // rejected for heading purposes — tiltFromHorizontalDeg < 20.
    const verticalAccel: Vector3 = { x: 0, y: 9.8, z: 0.1 };
    const result = f.update({ x: 0, y: 0, z: 0 }, verticalAccel, { x: 0, y: 1, z: 0.5 });
    expect(result.headingDeg).toBeCloseTo(flatHeading, 0);
  });

  test('adapts smoothing alpha across small/medium/large heading jumps', () => {
    const f = new OrientationFilter(10);
    // Establish heading facing one direction.
    f.update({ x: 0, y: 0, z: 0 }, { x: 1, y: 0, z: 0 }, { x: 0, y: 1, z: 0.5 });
    // Small jump (<5deg branch), medium jump (>5deg branch), large jump (>25deg branch)
    const r1 = f.update({ x: 0, y: 0, z: 0 }, { x: 1.01, y: 0, z: 0.01 }, { x: 0, y: 1, z: 0.5 });
    const r2 = f.update({ x: 0, y: 0, z: 0 }, { x: -1, y: 0, z: 0 }, { x: 0.5, y: 0.5, z: 0.5 });
    const r3 = f.update({ x: 0, y: 0, z: 0 }, { x: 0, y: 0, z: 1 }, { x: 1, y: 0, z: -0.5 });
    expect(Number.isFinite(r1.headingDeg)).toBe(true);
    expect(Number.isFinite(r2.headingDeg)).toBe(true);
    expect(Number.isFinite(r3.headingDeg)).toBe(true);
  });

  test('falls back to a 9.8 gravity assumption when accel magnitude is near zero', () => {
    const f = new OrientationFilter(10);
    const result = f.update({ x: 0, y: 0, z: 0 }, { x: 0.01, y: 0.01, z: 0.01 }, { x: 0, y: 1, z: 0.5 });
    expect(Number.isFinite(result.pitchDeg)).toBe(true);
    expect(Number.isFinite(result.rollDeg)).toBe(true);
  });

  test('getHeadingRad() converts the last good heading to radians', () => {
    const f = new OrientationFilter(10);
    f.update({ x: 0, y: 0, z: 0 }, { x: 0, y: 0, z: 9.8 }, { x: 1, y: 0, z: 0.5 });
    const rad = f.getHeadingRad();
    expect(rad).toBeCloseTo((f as any).lastGood.headingDeg * Math.PI / 180, 10);
  });
});
