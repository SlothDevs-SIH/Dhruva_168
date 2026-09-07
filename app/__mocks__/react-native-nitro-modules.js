/**
 * Manual Jest mock for react-native-nitro-modules — same reasoning as the
 * other native-module mocks in this directory (registers a JSI hybrid
 * object that only exists inside a running app binary).
 *
 * speedModel.ts calls NitroModules.createHybridObject<TfliteModule>(...)
 * directly (see its loadSpeedModel() doc comment for why) instead of going
 * through loadTensorflowModel(), so this needs to hand back something with
 * a createModel() that matches the fake model in the
 * react-native-fast-tflite mock.
 */
function runSync() {
  return [new Float32Array([0]).buffer];
}

function run() {
  return Promise.resolve(runSync());
}

const fakeModel = {
  delegates: [],
  inputs: [],
  outputs: [],
  runSync,
  run,
};

module.exports = {
  NitroModules: {
    createHybridObject: () => ({
      createModel: () => fakeModel,
      loadAsset: () => Promise.resolve(new ArrayBuffer(0)),
    }),
  },
};
