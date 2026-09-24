/**
 * On-device inference wrapper for the trained CNN-LSTM speed model — Stage 2
 * of the architecture (see DHRUVA_PROJECT_CONTEXT.md "Stage 2 — Speed &
 * vibration filter"). This is the "Integration Engineer" piece flagged in
 * PROTOTYPE_PLAN.md as the single highest-risk task: getting the trained
 * model (ml/speed_model.tflite, ml/train_speed_model.py) actually running
 * inference inside the live app, replacing the placeholder GPS-speed input
 * that App.tsx used through Day 1.
 *
 * Uses react-native-fast-tflite (Nitro-modules based, JSI, zero-copy
 * ArrayBuffers) rather than an older bridge-based TFLite binding — see
 * PROTOTYPE_PLAN.md's risk note on this exact integration step.
 *
 * ---
 * INPUT CHANNEL ORDER — must exactly match ml/schema.py's
 * SPEED_MODEL_INPUT_COLUMNS, since the model was trained on that column
 * order and has no way to know if channels are swapped:
 *   accel_x, accel_y, accel_z, gravity_x, gravity_y, gravity_z,
 *   gyro_1, gyro_2, gyro_3
 *
 * accel_x/y/z <-> react-native-sensors' `accelerometer` (Android
 * TYPE_ACCELEROMETER, m/s^2, includes gravity — matches the training
 * data's "ACCELEROMETER X/Y/Z" columns exactly).
 *
 * gravity_x/y/z <-> react-native-sensors' `gravity` (Android TYPE_GRAVITY,
 * m/s^2, a separate virtual sensor estimating just the gravity component —
 * confirmed the native Android module actually implements TYPE_GRAVITY,
 * not just accelerometer under another name).
 *
 * gyro_1/2/3 <-> react-native-sensors' `gyroscope` .x/.y/.z (Android
 * TYPE_GYROSCOPE, rad/s), fed in that raw axis order.
 *
 * IMPORTANT CARRIED-FORWARD ASSUMPTION: the synchronised training files
 * (Structure 1) label these three gyro columns "Yaw/Pitch/Roll" rather
 * than "X/Y/Z" — but ml/schema.py already flags that whether that's a
 * true world-frame yaw/pitch/roll decomposition or just an alternate name
 * for the same raw device-frame X/Y/Z axes is UNVERIFIED (see
 * DHRUVA_PROJECT_CONTEXT.md section 6 and ml/README.md's "gyro/orientation
 * axis convention" section). This code makes the same assumption schema.py
 * already makes implicitly: gyro_1/2/3 are the raw per-axis gyro readings
 * in whatever order the training data had them, and device gyro x/y/z are
 * fed in directly in that same column position order. If this assumption
 * is wrong, the fix is re-verifying axis semantics in the dataset, not
 * changing this file.
 */

import { TensorflowModel } from 'react-native-fast-tflite';
import type { TfliteModule } from 'react-native-fast-tflite/src/specs/Tflite.nitro';
import { NitroModules } from 'react-native-nitro-modules';
import { computeIsStationary } from './stationaryGate';
import { SPEED_MODEL_BASE64 } from '../assets/speedModelData';

const BASE64_CHARS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';

/** Dependency-free base64 -> ArrayBuffer decode. Hermes doesn't reliably
 * provide atob/Buffer, so this avoids pulling in a polyfill just to decode
 * a constant embedded at build time (see loadSpeedModel()'s doc comment). */
function base64ToArrayBuffer(base64: string): ArrayBuffer {
  const clean = base64.replace(/=+$/, '');
  const byteLength = Math.floor((clean.length * 6) / 8);
  const bytes = new Uint8Array(byteLength);
  let bitBuffer = 0;
  let bitCount = 0;
  let byteIndex = 0;
  for (let i = 0; i < clean.length; i++) {
    const value = BASE64_CHARS.indexOf(clean[i]);
    bitBuffer = (bitBuffer << 6) | value;
    bitCount += 6;
    if (bitCount >= 8) {
      bitCount -= 8;
      bytes[byteIndex++] = (bitBuffer >> bitCount) & 0xff;
    }
  }
  return bytes.buffer;
}

export const SPEED_MODEL_WINDOW_SIZE = 20; // matches --window-size in ml/train_speed_model.py (2s@10Hz — shortened from the original 10s per prior-art window-size research, validated via ml/pipeline_eval.py: drift 60.9%->49.8%)
const N_CHANNELS = 9;

export type SpeedModelSample = {
  accelX: number; accelY: number; accelZ: number;
  gravX: number; gravY: number; gravZ: number;
  gyroX: number; gyroY: number; gyroZ: number;
};

function isFiniteSample(s: SpeedModelSample): boolean {
  return (
    Number.isFinite(s.accelX) && Number.isFinite(s.accelY) && Number.isFinite(s.accelZ) &&
    Number.isFinite(s.gravX) && Number.isFinite(s.gravY) && Number.isFinite(s.gravZ) &&
    Number.isFinite(s.gyroX) && Number.isFinite(s.gyroY) && Number.isFinite(s.gyroZ)
  );
}

/**
 * Loads speed_model.tflite from an embedded base64 constant (src/assets/
 * speedModelData.ts, generated from ml/speed_model.tflite) rather than via
 * loadTensorflowModel(require(...)).
 *
 * Root cause of the switch (confirmed on-device, Sept 6/7, release build):
 * loadTensorflowModel()'s require() path resolves the asset via RN's
 * Image.resolveAssetSource(), then hands that URI to react-native-fast-tflite's
 * native AssetLoader, which does a bare `URL(path).readBytes()` — i.e. it
 * only ever handles real http(s)/file URLs. In a DEBUG build,
 * resolveAssetSource() returns a real http://localhost:8081/... URL (Metro
 * serves the asset), so it works. In a RELEASE build, Android packages a
 * non-image asset like a raw resource, and resolveAssetSource() returns a
 * bare resource name with no scheme at all (e.g. "src_assets_speed_model")
 * — `URL(...)` throws MalformedURLException: no protocol. This is a real
 * gap in the library for non-image bundled assets in release mode, not a
 * config mistake on this app's side.
 *
 * Fix: skip the URL-based AssetLoader entirely. Decode the model's own
 * bytes from a plain JS string constant (produced once via
 * `Buffer.toString('base64')`, see the generation command in
 * speedModelData.ts) and hand them straight to TfliteModule.createModel(),
 * which is the same lower-level call loadTensorflowModel() itself ends
 * with — just without the asset-resolution step that breaks in release.
 * Works identically in debug and release since no Metro/asset-system
 * involvement is needed at all.
 */
export async function loadSpeedModel(): Promise<TensorflowModel> {
  const tfliteModule = NitroModules.createHybridObject<TfliteModule>('TfliteModule');
  const modelData = base64ToArrayBuffer(SPEED_MODEL_BASE64);
  return tfliteModule.createModel(modelData, []) as unknown as TensorflowModel;
}

/**
 * Maintains a rolling window of the last SPEED_MODEL_WINDOW_SIZE sensor
 * samples and runs the trained model over it on demand. Unlike
 * ml/edge_engine.py's batch inference (which strides sparsely through a
 * whole recorded file), this runs continuously: every new sample slides
 * the window forward by one step, so predict() can be called every tick
 * for a fresh (though heavily overlapping) estimate — this is what an
 * actual live navigation UI needs, not what the offline analysis script
 * needs.
 */
export class SpeedModel {
  private model: TensorflowModel;
  private rows: number[][] = [];
  private lastGoodVelocityMs = 0;

  constructor(model: TensorflowModel) {
    this.model = model;
  }

  pushSample(sample: SpeedModelSample): void {
    if (!isFiniteSample(sample)) {
      return; // drop a corrupted sensor read rather than poison the window
    }
    this.rows.push([
      sample.accelX, sample.accelY, sample.accelZ,
      sample.gravX, sample.gravY, sample.gravZ,
      sample.gyroX, sample.gyroY, sample.gyroZ,
    ]);
    if (this.rows.length > SPEED_MODEL_WINDOW_SIZE) {
      this.rows.shift();
    }
  }

  isReady(): boolean {
    return this.rows.length >= SPEED_MODEL_WINDOW_SIZE;
  }

  /** Zero-velocity update gate — see stationaryGate.ts for the full
   * explanation of why this exists and what it's compensating for. */
  isLikelyStationary(): boolean {
    return computeIsStationary(this.rows);
  }

  /**
   * Runs inference over the current window and returns predicted velocity
   * in m/s (converted from the model's trained km/h output — see
   * SPEED_MODEL_LABEL_COLUMN = "v_velocity_kmh" in ml/schema.py), or null
   * if the window isn't full yet.
   *
   * Uses runSync rather than the async run() — this is called from a
   * 10Hz setInterval tick in App.tsx, and the model is small (194KB,
   * dynamic-range quantized), so a synchronous call avoids adding promise
   * scheduling overhead to a real-time loop. Falls back to the last known
   * good value (mirroring OrientationFilter's and UnscentedFusionFilter's
   * NaN-guarding pattern) if the model ever produces a non-finite output —
   * defends against the same class of bug already found live on-device in
   * the orientation filter (see src/fusion/README.md).
   */
  predictVelocityMs(): number | null {
    if (!this.isReady()) {
      return null;
    }

    if (this.isLikelyStationary()) {
      this.lastGoodVelocityMs = 0;
      return 0; // skips running the model entirely — see isLikelyStationary()'s doc comment
    }

    const flat = new Float32Array(SPEED_MODEL_WINDOW_SIZE * N_CHANNELS);
    for (let t = 0; t < SPEED_MODEL_WINDOW_SIZE; t++) {
      const row = this.rows[t];
      for (let c = 0; c < N_CHANNELS; c++) {
        flat[t * N_CHANNELS + c] = row[c];
      }
    }

    const outputs = this.model.runSync([flat.buffer]);
    const predictedKmh = new Float32Array(outputs[0])[0];

    if (!Number.isFinite(predictedKmh)) {
      return this.lastGoodVelocityMs;
    }
    const velocityMs = predictedKmh / 3.6;
    this.lastGoodVelocityMs = velocityMs;
    return velocityMs;
  }
}
