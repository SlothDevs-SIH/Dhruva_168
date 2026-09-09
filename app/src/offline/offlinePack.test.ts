/**
 * @format
 */

import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';

const mockCreatePack = jest.fn();
const mockDeletePack = jest.fn();
const mockGetPacks = jest.fn();

jest.mock('@maplibre/maplibre-react-native', () => ({
  OfflineManager: {
    createPack: (...args: any[]) => mockCreatePack(...args),
    deletePack: (...args: any[]) => mockDeletePack(...args),
    getPacks: (...args: any[]) => mockGetPacks(...args),
  },
}));

import { useOfflineMapPack } from './offlinePack';

function renderHook<T>(hook: () => T) {
  let latest: T;
  function Harness() {
    latest = hook();
    return null;
  }
  let renderer: ReactTestRenderer.ReactTestRenderer;
  act(() => {
    renderer = ReactTestRenderer.create(React.createElement(Harness));
  });
  return {
    get current(): T {
      return latest;
    },
    unmount: () => act(() => renderer.unmount()),
  };
}

const CENTER = { lat: 19.0, lon: 73.0 };

describe('useOfflineMapPack', () => {
  beforeEach(() => {
    mockCreatePack.mockReset();
    mockDeletePack.mockReset();
    mockGetPacks.mockReset();
    mockGetPacks.mockResolvedValue([]);
    mockDeletePack.mockResolvedValue(undefined);
  });

  test('starts idle', () => {
    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));
    expect(hook.current.state).toEqual({ phase: 'idle' });
  });

  test('reports progress then completion on a fresh download', async () => {
    let progressCb: (pack: any, status: any) => void = () => {};
    mockCreatePack.mockImplementation((_opts, onProgress) => {
      progressCb = onProgress;
      return Promise.resolve({ id: 'pack-1' });
    });

    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));

    await act(async () => {
      await hook.current.download(CENTER);
    });
    expect(hook.current.state).toEqual({ phase: 'downloading', percentage: 0, tileCount: 0 });
    expect(mockGetPacks).toHaveBeenCalled();
    expect(mockDeletePack).not.toHaveBeenCalled();

    act(() => {
      progressCb({}, { state: 'active', percentage: 42, completedTileCount: 10 });
    });
    expect(hook.current.state).toEqual({ phase: 'downloading', percentage: 42, tileCount: 10 });

    act(() => {
      progressCb({}, { state: 'complete', completedTileCount: 99 });
    });
    expect(hook.current.state).toEqual({ phase: 'complete', tileCount: 99 });
  });

  test('reports the error phase when the error callback fires', async () => {
    let errorCb: (pack: any, error: any) => void = () => {};
    mockCreatePack.mockImplementation((_opts, _onProgress, onError) => {
      errorCb = onError;
      return Promise.resolve({ id: 'pack-err' });
    });

    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));
    await act(async () => {
      await hook.current.download(CENTER);
    });

    act(() => {
      errorCb({}, { message: 'disk full' });
    });
    expect(hook.current.state).toEqual({ phase: 'error', message: 'disk full' });

    // A subsequent download is allowed again after an error resets the guard.
    mockCreatePack.mockResolvedValueOnce({ id: 'pack-retry' });
    await act(async () => {
      await hook.current.download(CENTER);
    });
    expect(hook.current.state).toEqual({ phase: 'downloading', percentage: 0, tileCount: 0 });
  });

  test('reports the error phase when createPack itself rejects', async () => {
    mockCreatePack.mockRejectedValueOnce(new Error('native crash'));

    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));
    await act(async () => {
      await hook.current.download(CENTER);
    });
    expect(hook.current.state).toEqual({ phase: 'error', message: 'native crash' });
  });

  test('ignores a second concurrent download call while one is in flight', async () => {
    let resolveCreate: (v: any) => void = () => {};
    mockCreatePack.mockImplementation(
      () =>
        new Promise(resolve => {
          resolveCreate = resolve;
        }),
    );

    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));

    let firstDone = false;
    act(() => {
      hook.current.download(CENTER).then(() => {
        firstDone = true;
      });
    });
    // Second call while the first is still in flight — should be a no-op.
    await act(async () => {
      await hook.current.download(CENTER);
    });
    expect(mockCreatePack).toHaveBeenCalledTimes(1);

    await act(async () => {
      resolveCreate({ id: 'pack-late' });
      await Promise.resolve();
    });
    expect(firstDone).toBe(true);
  });

  test('deletes a previously known pack (from this hook instance) before creating a new one', async () => {
    let firstProgressCb: (pack: any, status: any) => void = () => {};
    mockCreatePack.mockImplementationOnce((_opts, onProgress) => {
      firstProgressCb = onProgress;
      return Promise.resolve({ id: 'pack-a' });
    });
    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));

    await act(async () => {
      await hook.current.download(CENTER);
    });
    expect(mockGetPacks).toHaveBeenCalledTimes(1); // no known id yet -> looked up
    expect(mockDeletePack).not.toHaveBeenCalled(); // nothing found in the (empty) pack list
    // The download only finishes (and releases the in-flight guard) once the
    // progress callback reports 'complete' — mirrors the real native flow.
    act(() => {
      firstProgressCb({}, { state: 'complete', completedTileCount: 5 });
    });

    mockCreatePack.mockResolvedValueOnce({ id: 'pack-b' });
    await act(async () => {
      await hook.current.download(CENTER);
    });
    // Second call already knows pack-a's real id from the ref -> deletes it,
    // and does NOT need to call getPacks again.
    expect(mockGetPacks).toHaveBeenCalledTimes(1);
    expect(mockDeletePack).toHaveBeenCalledWith('pack-a');
  });

  test('recovers a pack id by metadata tag after a reload (ref empty, pack exists on disk)', async () => {
    mockGetPacks.mockResolvedValueOnce([
      { id: 'disk-pack', metadata: { id: 'dhruva-demo-area' } },
      { id: 'other-pack', metadata: { id: 'something-else' } },
    ]);
    mockCreatePack.mockResolvedValueOnce({ id: 'pack-new' });

    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));
    await act(async () => {
      await hook.current.download(CENTER);
    });
    expect(mockDeletePack).toHaveBeenCalledWith('disk-pack');
  });

  test('swallows a deletePack failure for an already-gone pack and still creates the new one', async () => {
    mockGetPacks.mockResolvedValueOnce([{ id: 'stale-pack', metadata: { id: 'dhruva-demo-area' } }]);
    mockDeletePack.mockRejectedValueOnce(new Error('already gone'));
    mockCreatePack.mockResolvedValueOnce({ id: 'pack-fresh' });

    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));
    await act(async () => {
      await hook.current.download(CENTER);
    });
    expect(hook.current.state).toEqual({ phase: 'downloading', percentage: 0, tileCount: 0 });
    expect(mockCreatePack).toHaveBeenCalledTimes(1);
  });

  test('passes bounds and zoom derived from the center point to createPack', async () => {
    mockCreatePack.mockResolvedValueOnce({ id: 'pack-opts' });
    const hook = renderHook(() => useOfflineMapPack('https://style.example/style.json'));

    await act(async () => {
      await hook.current.download(CENTER, 500);
    });

    const [opts] = mockCreatePack.mock.calls[0];
    expect(opts.mapStyle).toBe('https://style.example/style.json');
    expect(opts.minZoom).toBe(12);
    expect(opts.maxZoom).toBe(17);
    expect(opts.metadata).toMatchObject({ id: 'dhruva-demo-area' });
    expect(opts.bounds).toHaveLength(4);
    const [west, south, east, north] = opts.bounds;
    expect(west).toBeLessThan(CENTER.lon);
    expect(east).toBeGreaterThan(CENTER.lon);
    expect(south).toBeLessThan(CENTER.lat);
    expect(north).toBeGreaterThan(CENTER.lat);
  });
});
