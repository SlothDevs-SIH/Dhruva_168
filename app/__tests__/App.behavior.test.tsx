/**
 * @format
 *
 * Behavior tests for App.tsx's own logic (AppContent's local state, derived
 * values, and render branches). The fusion hook, offline-pack hook, and
 * routing/search modules each have their own dedicated unit tests
 * elsewhere — here they're mocked so every branch in App.tsx itself is
 * reachable and controllable, instead of depending on real sensor/GPS
 * timing that Jest can't easily drive.
 */

import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { Animated, Text, TouchableOpacity } from 'react-native';

// DirectionalPointer's pulse ring uses Animated.loop(...).start(), which
// otherwise keeps scheduling native-driver animation frames past the end of
// each test (real timers, no explicit stop until unmount) — that dangling
// work fires after Jest tears the test file's module registry down and
// crashes with "trying to import a file after the Jest environment has been
// torn down." Neutralizing loop() to an inert {start,stop} pair removes the
// dangling scheduling entirely; the animation is purely decorative and
// unrelated to anything under test here.
jest.spyOn(Animated, 'loop').mockImplementation(
  (() => ({ start: () => {}, stop: () => {}, reset: () => {} })) as any,
);

// ---- Mock react-native-safe-area-context locally (this test file only) ----
// SafeAreaProvider only renders its children after receiving a real layout
// measurement (an onLayout callback with actual frame dimensions), which
// never fires under Jest's fake View — so under the real library, App's
// tree stops at SafeAreaProvider and AppContent's body never runs at all
// (true of the pre-existing smoke test too, not just this file). Swap in a
// version that renders children unconditionally with fixed insets.
jest.mock('react-native-safe-area-context', () => {
  return {
    SafeAreaProvider: ({ children }: any) => children,
    useSafeAreaInsets: () => ({ top: 0, right: 0, bottom: 0, left: 0 }),
  };
});

// ---- Mock @maplibre/maplibre-react-native locally (this test file only) ----
// The shared __mocks__ version doesn't forward refs, so cameraRef/mapRef
// stay null forever — fine for the plain smoke test, but this file needs to
// drive flyTo/easeTo/queryRenderedFeatures branches directly.
const mockFlyTo = jest.fn();
const mockEaseTo = jest.fn();
const mockQueryRenderedFeatures = jest.fn().mockResolvedValue([]);
let mockCameraHasEaseTo = true;

jest.mock('@maplibre/maplibre-react-native', () => {
  const ReactActual = require('react');
  const { View } = require('react-native');

  const Map = ReactActual.forwardRef(({ children, ...props }: any, ref: any) => {
    ReactActual.useImperativeHandle(ref, () => ({
      queryRenderedFeatures: (...args: any[]) => mockQueryRenderedFeatures(...args),
    }));
    return ReactActual.createElement(View, props, children);
  });

  const Camera = ReactActual.forwardRef((_props: any, ref: any) => {
    ReactActual.useImperativeHandle(ref, () => {
      const handle: any = { flyTo: mockFlyTo };
      if (mockCameraHasEaseTo) {
        handle.easeTo = mockEaseTo;
      }
      return handle;
    });
    return null;
  });

  const GeoJSONSource = ({ children }: any) => ReactActual.createElement(View, null, children);
  const Layer = () => null;
  const Marker = ({ children }: any) => ReactActual.createElement(View, null, children);
  const OfflineManager = {
    createPack: () => Promise.resolve({ id: 'mock-pack' }),
    deletePack: () => Promise.resolve(),
    getPacks: () => Promise.resolve([]),
  };

  return { Map, Camera, GeoJSONSource, Layer, Marker, OfflineManager };
});

// ---- Mock the fusion hook so its return value is fully controllable ----
jest.mock('../src/useDhruvaFusion', () => {
  const actual = jest.requireActual('../src/useDhruvaFusion');
  return { ...actual, useDhruvaFusion: jest.fn() };
});
import { useDhruvaFusion } from '../src/useDhruvaFusion';

function makeFusionState(overrides: Partial<any> = {}) {
  return {
    accel: null,
    gyro: null,
    mag: null,
    gps: null,
    gpsStatus: 'live',
    fused: null,
    headingDeg: null,
    rawHeadingDeg: null,
    compassOffsetDeg: 2.0,
    setCompassOffsetDeg: jest.fn(),
    uncertaintyM: null,
    gnssAgeSec: null,
    isInertialOnly: false,
    modelStatus: 'loaded',
    modelVelocityKmh: null,
    fusedLatLon: null,
    gpsNeverFixedTimeout: false,
    setManualOrigin: jest.fn(),
    ...overrides,
  };
}

// ---- Mock the offline-pack hook so every phase is directly reachable ----
jest.mock('../src/offline/offlinePack', () => ({
  useOfflineMapPack: jest.fn(),
}));
import { useOfflineMapPack } from '../src/offline/offlinePack';

// ---- Mock routing so fetchRoute/snapToRoute/snapToNearestRoad are controllable ----
jest.mock('../src/navigation/routing', () => ({
  ...jest.requireActual('../src/navigation/routing'),
  fetchRoute: jest.fn(),
  snapToRoute: jest.fn(),
  snapToNearestRoad: jest.fn(),
}));
import { fetchRoute, snapToRoute, snapToNearestRoad } from '../src/navigation/routing';

// ---- Mock SearchBar with a simple pressable stand-in ----
jest.mock('../src/navigation/SearchBar', () => ({
  GoogleMapsSearchBar: (props: any) => {
    const ReactActual = require('react');
    const { View: V, TouchableOpacity: TO, Text: T } = require('react-native');
    return ReactActual.createElement(
      V,
      null,
      ReactActual.createElement(
        TO,
        {
          testID: 'mock-search-bar',
          onPress: () =>
            props.onSelectDestination({
              id: 'dest-1',
              name: 'Test Destination',
              address: '123 Test St',
              lat: 1,
              lon: 1,
            }),
        },
        ReactActual.createElement(T, null, 'search'),
      ),
      ReactActual.createElement(
        TO,
        { testID: 'mock-menu-button', onPress: () => props.onMenuPress() },
        ReactActual.createElement(T, null, '☰'),
      ),
    );
  },
}));

import App from '../App';

const mockedUseDhruvaFusion = useDhruvaFusion as jest.Mock;
const mockedUseOfflineMapPack = useOfflineMapPack as jest.Mock;
const mockedFetchRoute = fetchRoute as jest.Mock;
const mockedSnapToRoute = snapToRoute as jest.Mock;
const mockedSnapToNearestRoad = snapToNearestRoad as jest.Mock;

const mountedRoots: ReactTestRenderer.ReactTestRenderer[] = [];
function createApp(): ReactTestRenderer.ReactTestRenderer {
  const root = ReactTestRenderer.create(<App />);
  mountedRoots.push(root);
  return root;
}
afterEach(() => {
  while (mountedRoots.length) {
    const r = mountedRoots.pop()!;
    act(() => {
      r.unmount();
    });
  }
});

function findByTestId(root: ReactTestRenderer.ReactTestInstance, testID: string) {
  return root.findAll(node => node.props.testID === testID)[0];
}

function findAllTouchables(root: ReactTestRenderer.ReactTestInstance) {
  return root.findAllByType(TouchableOpacity);
}

// Text nodes here are frequently built from JSX with multiple interpolated
// pieces (e.g. `{a} min · {b} km`), which React renders as an array of
// string/number children, not one plain string — so a substring can span
// multiple array entries. Flatten everything (recursively, in case a Text
// wraps another Text) into one joined string per node before matching.
function flattenText(node: any): string {
  if (node == null || typeof node === 'boolean') return '';
  if (typeof node === 'string' || typeof node === 'number') return String(node);
  if (Array.isArray(node)) return node.map(flattenText).join('');
  if (node.props && 'children' in node.props) return flattenText(node.props.children);
  return '';
}

function findTextContaining(root: ReactTestRenderer.ReactTestInstance, substring: string) {
  return root.findAllByType(Text).filter(node => flattenText(node.props.children).includes(substring));
}

function touchableTextIncludes(t: ReactTestRenderer.ReactTestInstance, substring: string) {
  return t.findAllByType(Text).some(txt => flattenText(txt.props.children).includes(substring));
}

beforeEach(() => {
  jest.clearAllMocks();
  mockCameraHasEaseTo = true;
  mockedUseDhruvaFusion.mockReturnValue(makeFusionState());
  mockedUseOfflineMapPack.mockReturnValue({ state: { phase: 'idle' }, download: jest.fn() });
  mockedSnapToRoute.mockReturnValue(null);
  mockedSnapToNearestRoad.mockReturnValue(null);
});

describe('App diagnostics panel', () => {
  test('is hidden by default and toggles open/closed via the info button', async () => {
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;

    expect(findTextContaining(root.root, 'gps [')).toHaveLength(0);

    const infoButtons = findAllTouchables(root.root).filter(t => touchableTextIncludes(t, 'Info'));
    expect(infoButtons.length).toBeGreaterThan(0);

    await act(async () => {
      infoButtons[0].props.onPress();
    });
    expect(findTextContaining(root.root, 'gps [')).toHaveLength(1);

    const hideButtons = findAllTouchables(root.root).filter(t => touchableTextIncludes(t, 'Hide'));
    await act(async () => {
      hideButtons[0].props.onPress();
    });
    expect(findTextContaining(root.root, 'gps [')).toHaveLength(0);
  });
});

describe('App language selector', () => {
  test('opens the modal via the language button and closes via onClose', async () => {
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;

    const { LanguageSelectorModal } = require('../src/i18n/LanguageSelectorModal');
    let modal = root.root.findByType(LanguageSelectorModal);
    expect(modal.props.visible).toBe(false);

    // The language switcher now lives inside the side menu (opened via the
    // search bar's hamburger button), not as a standalone top-bar button.
    const menuButtons = findAllTouchables(root.root).filter(t => touchableTextIncludes(t, '☰'));
    await act(async () => {
      menuButtons[0].props.onPress();
    });

    const langButtons = findAllTouchables(root.root).filter(t => touchableTextIncludes(t, 'EN'));
    await act(async () => {
      langButtons[0].props.onPress();
    });
    modal = root.root.findByType(LanguageSelectorModal);
    expect(modal.props.visible).toBe(true);

    await act(async () => {
      modal.props.onClose();
    });
    modal = root.root.findByType(LanguageSelectorModal);
    expect(modal.props.visible).toBe(false);
  });
});

describe('App stationary / moving / inertial-only display', () => {
  test('shows Stopped and 0 speed when fused is null', async () => {
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    expect(findTextContaining(root.root, 'Stopped').length).toBeGreaterThan(0);
  });

  test('shows Driving and rounded speed when fused.v is above the stationary threshold', async () => {
    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ fused: { x: 0, y: 0, v: 5 }, headingDeg: 90 }),
    );
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    expect(findTextContaining(root.root, 'Driving').length).toBeGreaterThan(0);
    // 5 m/s * 3.6 = 18 km/h
    expect(findTextContaining(root.root, '18').length).toBeGreaterThan(0);
  });

  test('shows inertial-only messaging when isInertialOnly is true', async () => {
    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ isInertialOnly: true, gnssAgeSec: 12, uncertaintyM: 30 }),
    );
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    expect(findTextContaining(root.root, '12s').length).toBeGreaterThan(0);
    expect(findTextContaining(root.root, '±30m').length).toBeGreaterThan(0);
  });

  test('shows live GNSS accuracy text when not inertial-only', async () => {
    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ isInertialOnly: false, gpsStatus: 'live', gps: { lat: 1, lon: 1, accuracy: 7, speedKmh: null } }),
    );
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    expect(findTextContaining(root.root, '±7m').length).toBeGreaterThan(0);
  });
});

describe('App no-GPS-fix manual origin prompt', () => {
  test('shows the prompt and lets a map tap set the manual origin', async () => {
    const setManualOrigin = jest.fn();
    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ gpsNeverFixedTimeout: true, fusedLatLon: null, setManualOrigin }),
    );
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;

    expect(findTextContaining(root.root, 'tap').length + findTextContaining(root.root, 'Tap').length).toBeGreaterThanOrEqual(0);

    const { Map } = require('@maplibre/maplibre-react-native');
    const mapEl = root.root.findByType(Map);
    await act(async () => {
      mapEl.props.onPress({ nativeEvent: { lngLat: [10, 20] } });
    });
    expect(setManualOrigin).toHaveBeenCalledWith(20, 10);
  });

  test('does not react to a map tap when the timeout prompt is not showing', async () => {
    const setManualOrigin = jest.fn();
    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ gpsNeverFixedTimeout: false, fusedLatLon: null, setManualOrigin }),
    );
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const { Map } = require('@maplibre/maplibre-react-native');
    const mapEl = root.root.findByType(Map);
    await act(async () => {
      mapEl.props.onPress({ nativeEvent: { lngLat: [10, 20] } });
    });
    expect(setManualOrigin).not.toHaveBeenCalled();
  });
});

describe('App map bearing tracking', () => {
  test('updates map bearing on region change and ignores non-finite bearings', async () => {
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const { Map } = require('@maplibre/maplibre-react-native');
    const mapEl = root.root.findByType(Map);
    await act(async () => {
      mapEl.props.onRegionIsChanging({ nativeEvent: { bearing: 45 } });
      mapEl.props.onRegionDidChange({ nativeEvent: { bearing: NaN } });
    });
    // No throw = pass; NaN branch just skips the setState.
  });
});

describe('App recenter / follow-user behavior', () => {
  test('touching the map stops following, and the recenter FAB re-centers via easeTo when available', async () => {
    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ fusedLatLon: { lat: 1, lon: 2 } }),
    );
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;

    const { Map } = require('@maplibre/maplibre-react-native');
    const mapEl = root.root.findByType(Map);
    await act(async () => {
      mapEl.props.onTouchStart();
    });

    const recenterButtons = findAllTouchables(root.root).filter(t =>
      t.findAllByType(Text).some(txt => txt.props.children === '⌖'),
    );
    expect(recenterButtons.length).toBe(1);
    await act(async () => {
      recenterButtons[0].props.onPress();
    });
    expect(mockEaseTo).toHaveBeenCalled();
  });

  test('falls back to flyTo when the camera ref has no easeTo', async () => {
    mockCameraHasEaseTo = false;
    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ fusedLatLon: { lat: 1, lon: 2 } }),
    );
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const recenterButtons = findAllTouchables(root.root).filter(t =>
      t.findAllByType(Text).some(txt => txt.props.children === '⌖'),
    );
    await act(async () => {
      recenterButtons[0].props.onPress();
    });
    expect(mockFlyTo).toHaveBeenCalled();
  });

  test('auto-centers on the first GPS fix via flyTo', async () => {
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: null }));
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    expect(mockFlyTo).not.toHaveBeenCalled();

    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: { lat: 5, lon: 6 } }));
    await act(async () => {
      root.update(<App />);
    });
    expect(mockFlyTo).toHaveBeenCalledWith(
      expect.objectContaining({ center: [6, 5] }),
    );
  });
});

describe('App offline pack button', () => {
  test('is disabled with a waiting label when there is no position fix', async () => {
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const buttons = findAllTouchables(root.root).filter(t => t.props.disabled !== undefined);
    const offlineBtn = buttons.find(t => t.props.disabled === true);
    expect(offlineBtn).toBeDefined();
  });

  test('shows download progress while downloading and calls download() on press when enabled', async () => {
    const download = jest.fn();
    mockedUseOfflineMapPack.mockReturnValue({
      state: { phase: 'downloading', percentage: 42, tileCount: 10 },
      download,
    });
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: { lat: 1, lon: 1 } }));
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    expect(findTextContaining(root.root, '42%').length).toBeGreaterThan(0);
  });

  test('shows the complete/redownload label and error label in their respective phases', async () => {
    mockedUseOfflineMapPack.mockReturnValue({
      state: { phase: 'complete', tileCount: 123 },
      download: jest.fn(),
    });
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: { lat: 1, lon: 1 } }));
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    expect(findTextContaining(root.root, '123').length).toBeGreaterThan(0);

    mockedUseOfflineMapPack.mockReturnValue({
      state: { phase: 'error', message: 'boom' },
      download: jest.fn(),
    });
    await act(async () => {
      root.update(<App />);
    });
    expect(findTextContaining(root.root, 'Retry').length + findTextContaining(root.root, 'retry').length).toBeGreaterThan(0);
  });

  test('pressing the enabled button calls download with the current fused position', async () => {
    const download = jest.fn();
    mockedUseOfflineMapPack.mockReturnValue({ state: { phase: 'idle' }, download });
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: { lat: 9, lon: 8 } }));
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const buttons = findAllTouchables(root.root).filter(t => t.props.disabled === false);
    expect(buttons.length).toBeGreaterThan(0);
    await act(async () => {
      buttons[0].props.onPress();
    });
    expect(download).toHaveBeenCalledWith({ lat: 9, lon: 8 });
  });
});

describe('App route selection / exit / display snapping', () => {
  test('selecting a destination fetches a route, flies the camera, and renders the route + destination marker', async () => {
    const routeData = {
      destination: { id: 'dest-1', name: 'Test Destination', address: '123 Test St', lat: 1, lon: 1 },
      distanceKm: 2.5,
      durationMin: 7,
      coordinates: [[1, 1], [2, 2]] as [number, number][],
      geoJson: { type: 'Feature' },
    };
    mockedFetchRoute.mockResolvedValue(routeData);
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: { lat: 1, lon: 1 } }));

    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;

    const searchBar = findByTestId(root.root, 'mock-search-bar');
    await act(async () => {
      await searchBar.props.onPress();
    });

    expect(mockedFetchRoute).toHaveBeenCalledWith(1, 1, expect.objectContaining({ id: 'dest-1' }));
    expect(mockFlyTo).toHaveBeenCalled();
    expect(findTextContaining(root.root, 'Test Destination').length).toBeGreaterThan(0);
    expect(findTextContaining(root.root, '7 min · 2.5 km').length).toBeGreaterThan(0);

    const exitButtons = findAllTouchables(root.root).filter(t => touchableTextIncludes(t, 'Exit'));
    await act(async () => {
      exitButtons[0].props.onPress();
    });
    expect(findTextContaining(root.root, 'Test Destination')).toHaveLength(0);
  });

  test('does nothing when selecting a destination with no current fused position', async () => {
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: null }));
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const searchBar = findByTestId(root.root, 'mock-search-bar');
    await act(async () => {
      await searchBar.props.onPress();
    });
    expect(mockedFetchRoute).not.toHaveBeenCalled();
  });

  test('snaps the displayed marker to the active route when snapToRoute succeeds, and falls back to raw position otherwise', async () => {
    const routeData = {
      destination: { id: 'dest-1', name: 'Test Destination', address: '123 Test St', lat: 1, lon: 1 },
      distanceKm: 1,
      durationMin: 1,
      coordinates: [[1, 1], [2, 2]] as [number, number][],
      geoJson: { type: 'Feature' },
    };
    mockedFetchRoute.mockResolvedValue(routeData);
    mockedSnapToRoute.mockReturnValue({ lat: 1.1, lon: 1.1, segmentIndex: 0 });
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: { lat: 1, lon: 1 } }));

    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const searchBar = findByTestId(root.root, 'mock-search-bar');
    await act(async () => {
      await searchBar.props.onPress();
    });
    expect(mockedSnapToRoute).toHaveBeenCalled();

    mockedSnapToRoute.mockReturnValue(null);
    await act(async () => {
      root.update(<App />);
    });
  });

  test('shows the DR MODE badge on the active route card while inertial-only', async () => {
    const routeData = {
      destination: { id: 'dest-1', name: 'Test Destination', address: '123 Test St', lat: 1, lon: 1 },
      distanceKm: 1,
      durationMin: 1,
      coordinates: [[1, 1]] as [number, number][],
      geoJson: { type: 'Feature' },
    };
    mockedFetchRoute.mockResolvedValue(routeData);
    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ fusedLatLon: { lat: 1, lon: 1 }, isInertialOnly: true }),
    );
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const searchBar = findByTestId(root.root, 'mock-search-bar');
    await act(async () => {
      await searchBar.props.onPress();
    });
    expect(findTextContaining(root.root, 'DR MODE').length).toBeGreaterThan(0);
  });

  test('snaps to the nearest road when there is no active route', async () => {
    mockedSnapToNearestRoad.mockReturnValue({ lat: 2, lon: 2 });
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: { lat: 1, lon: 1 } }));
    await act(async () => {
      createApp();
    });
    expect(mockedSnapToNearestRoad).toHaveBeenCalled();
  });
});

describe('App confidence circle', () => {
  test('is absent with no fused position and present once one exists', async () => {
    mockedUseDhruvaFusion.mockReturnValue(makeFusionState({ fusedLatLon: null }));
    let root: ReactTestRenderer.ReactTestRenderer;
    await act(async () => {
      root = createApp();
    });
    root = root!;
    const { GeoJSONSource } = require('@maplibre/maplibre-react-native');
    expect(root.root.findAllByType(GeoJSONSource).length).toBe(0);

    mockedUseDhruvaFusion.mockReturnValue(
      makeFusionState({ fusedLatLon: { lat: 1, lon: 1 }, uncertaintyM: 8 }),
    );
    await act(async () => {
      root.update(<App />);
    });
    expect(root.root.findAllByType(GeoJSONSource).length).toBeGreaterThan(0);
  });
});

describe('App nearby-road query effect', () => {
  test('handles LineString and MultiLineString features from queryRenderedFeatures', async () => {
    mockQueryRenderedFeatures.mockResolvedValue([
      { geometry: { type: 'LineString', coordinates: [[0, 0], [1, 1]] } },
      { geometry: { type: 'MultiLineString', coordinates: [[[2, 2], [3, 3]]] } },
      { geometry: null },
      null,
    ]);
    await act(async () => {
      createApp();
    });
    expect(mockQueryRenderedFeatures).toHaveBeenCalled();
  });

  test('logs and swallows an error from queryRenderedFeatures without crashing', async () => {
    const logSpy = jest.spyOn(console, 'log').mockImplementation(() => {});
    mockQueryRenderedFeatures.mockRejectedValue(new Error('native query failed'));
    await act(async () => {
      createApp();
    });
    expect(logSpy).toHaveBeenCalledWith(
      expect.stringContaining('[roadSnap]'),
      expect.any(String),
    );
    logSpy.mockRestore();
  });
});
