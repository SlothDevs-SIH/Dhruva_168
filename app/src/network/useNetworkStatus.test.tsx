/**
 * @format
 */
import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';

// Override the static __mocks__/ default (always "connected") so each test
// can drive NetInfo's listener callback deterministically.
let capturedListener: ((state: any) => void) | null = null;
jest.mock('@react-native-community/netinfo', () => ({
  addEventListener: (cb: (state: any) => void) => {
    capturedListener = cb;
    return () => { capturedListener = null; };
  },
}));

import { useNetworkStatus } from './useNetworkStatus';

// Tiny harness: no @testing-library/react-hooks dependency in this project
// (see useDhruvaFusion.test.tsx's own pattern) — a bare component exposing
// the hook's return value lets a plain react-test-renderer instance drive
// and observe it.
function Harness({ onRender }: { onRender: (isOnline: boolean) => void }) {
  const isOnline = useNetworkStatus();
  onRender(isOnline);
  return null;
}

function renderHarness() {
  let latest = true;
  let renderer: ReactTestRenderer.ReactTestRenderer;
  act(() => {
    renderer = ReactTestRenderer.create(<Harness onRender={v => { latest = v; }} />);
  });
  return { renderer: renderer!, get value() { return latest; } };
}

beforeEach(() => {
  capturedListener = null;
});

test('starts optimistic (online) before any NetInfo event arrives', () => {
  const { value } = renderHarness();
  expect(value).toBe(true);
});

test('goes offline when NetInfo reports isConnected=false', () => {
  const h = renderHarness();
  act(() => {
    capturedListener!({ isConnected: false, isInternetReachable: false });
  });
  expect(h.value).toBe(false);
});

test('goes offline when connected but isInternetReachable is explicitly false (captive portal, etc.)', () => {
  const h = renderHarness();
  act(() => {
    capturedListener!({ isConnected: true, isInternetReachable: false });
  });
  expect(h.value).toBe(false);
});

test('stays online when isInternetReachable is still null (not yet determined)', () => {
  const h = renderHarness();
  act(() => {
    capturedListener!({ isConnected: true, isInternetReachable: null });
  });
  expect(h.value).toBe(true);
});

test('recovers to online after a later reachable event', () => {
  const h = renderHarness();
  act(() => {
    capturedListener!({ isConnected: false, isInternetReachable: false });
  });
  expect(h.value).toBe(false);
  act(() => {
    capturedListener!({ isConnected: true, isInternetReachable: true });
  });
  expect(h.value).toBe(true);
});

test('unsubscribes the NetInfo listener on unmount', () => {
  const h = renderHarness();
  expect(capturedListener).not.toBeNull();
  act(() => {
    h.renderer.unmount();
  });
  expect(capturedListener).toBeNull();
});
