/**
 * Offline map tile download — the mechanism behind the "zero network calls
 * during navigation" claim in DHRUVA_PROJECT_CONTEXT.md, without needing a
 * custom OSM-to-MBTiles pipeline or an on-device tile server.
 *
 * @maplibre/maplibre-react-native ships a built-in OfflineManager: it
 * downloads every tile/resource needed for a bounding box + zoom range from
 * the app's configured map style URL into MapLibre-native's own local
 * SQLite cache, and transparently serves from that cache afterward. This
 * is a better-scoped answer than hand-rolling MBTiles generation (which
 * needs external tiling tools like tilemaker/planetiler this dev machine
 * doesn't have installed, plus an on-device tile server to actually serve
 * a raw .mbtiles file to MapLibre) — same end-user guarantee ("pre-download
 * once while online, then works with zero network"), built on a mechanism
 * the library already ships and maintains.
 *
 * Honest scope note: this downloads from MAP_STYLE_URL (see App.tsx), same
 * style as the live map render. Swapping in a production/self-hosted style
 * later doesn't change anything about *this* file; the offline mechanism is
 * identical either way.
 *
 * ONE CONSTRAINT ON THAT STYLE URL, confirmed the hard way (a real crash
 * reproduced on-device, Sept 6): it must NOT have its `glyphs` field hosted
 * on demotiles.maplibre.org. That hits a currently-open upstream bug
 * (maplibre-native#4403) where OfflineManager.createPack's internal URL
 * canonicalization builds an invalid std::regex from that glyph URL's
 * un-escaped {fontstack}/{range} placeholders and SIGABRTs the whole app on
 * MapLibre-native's own background thread — no JS-level try/catch can
 * intercept it. See App.tsx's MAP_STYLE_URL comment for the full
 * explanation. Don't point this at any MapLibre-hosted demo style without
 * first checking where its glyphs are served from.
 */

import { useCallback, useRef, useState } from 'react';
import { OfflineManager } from '@maplibre/maplibre-react-native';
import type { LngLatBounds } from '@maplibre/maplibre-react-native';
import { localXYToLatLon, LatLon } from '../useDhruvaFusion';

const DEMO_AREA_PACK_ID_LIGHT = 'dhruva-demo-area-light';
const DEMO_AREA_PACK_ID_DARK = 'dhruva-demo-area-dark';

const DEFAULT_RADIUS_M = 10000; // 10 km
const DEFAULT_MIN_ZOOM = 10;
const DEFAULT_MAX_ZOOM = 16;

export type OfflinePackUiState =
  | { phase: 'idle' }
  | { phase: 'downloading'; percentage: number; tileCount: number }
  | { phase: 'complete'; tileCount: number }
  | { phase: 'error'; message: string };

function computeBoundsAroundPoint(center: LatLon, radiusMetres: number): LngLatBounds {
  const latDelta = radiusMetres / 111320;
  const lonDelta = radiusMetres / (111320 * Math.cos(center.lat * Math.PI / 180));
  return [
    center.lon - lonDelta, // west
    center.lat - latDelta, // south
    center.lon + lonDelta, // east
    center.lat + latDelta, // north
  ];
}

export function useOfflineMapPack(lightStyleUrl: string, darkStyleUrl: string) {
  const [state, setState] = useState<OfflinePackUiState>({ phase: 'idle' });
  const downloadingRef = useRef(false);

  const download = useCallback(
    async (center: LatLon, radiusMetres = DEFAULT_RADIUS_M) => {
      if (downloadingRef.current) {
        return;
      }
      downloadingRef.current = true;
      setState({ phase: 'downloading', percentage: 0, tileCount: 0 });

      try {
        const packs = await OfflineManager.getPacks();
        const existingLight = packs.find(p => p.metadata?.id === DEMO_AREA_PACK_ID_LIGHT);
        const existingDark = packs.find(p => p.metadata?.id === DEMO_AREA_PACK_ID_DARK);

        if (existingLight?.id) {
          try { await OfflineManager.deletePack(existingLight.id); } catch {}
        }
        if (existingDark?.id) {
          try { await OfflineManager.deletePack(existingDark.id); } catch {}
        }

        const bounds = computeBoundsAroundPoint(center, radiusMetres);

        let lightCompleted = false;
        let darkCompleted = false;
        let lightProgress = 0;
        let darkProgress = 0;
        let lightTiles = 0;
        let darkTiles = 0;

        const updateProgress = () => {
          if (!lightCompleted || !darkCompleted) {
            setState({
              phase: 'downloading',
              percentage: (lightProgress + darkProgress) / 2,
              tileCount: lightTiles + darkTiles,
            });
          }
        };

        const createPackPromise = (url: string, id: string, isLight: boolean) => {
          return new Promise<void>((resolve, reject) => {
            OfflineManager.createPack(
              {
                mapStyle: url,
                bounds,
                minZoom: DEFAULT_MIN_ZOOM,
                maxZoom: DEFAULT_MAX_ZOOM,
                metadata: { id, createdAt: Date.now() },
              },
              (_pack, status) => {
                if (isLight) {
                  lightProgress = status.percentage;
                  lightTiles = status.completedTileCount;
                } else {
                  darkProgress = status.percentage;
                  darkTiles = status.completedTileCount;
                }
                updateProgress();

                if (status.state === 'complete') {
                  if (isLight) lightCompleted = true;
                  else darkCompleted = true;

                  if (lightCompleted && darkCompleted) {
                    setState({ phase: 'complete', tileCount: lightTiles + darkTiles });
                    downloadingRef.current = false;
                    setTimeout(() => {
                      setState({ phase: 'idle' });
                    }, 3000);
                  }
                  resolve();
                }
              },
              (_pack, error) => {
                reject(error);
              },
            ).catch(reject);
          });
        };

        await Promise.all([
          createPackPromise(lightStyleUrl, DEMO_AREA_PACK_ID_LIGHT, true),
          createPackPromise(darkStyleUrl, DEMO_AREA_PACK_ID_DARK, false)
        ]);

      } catch (err) {
        setState({ phase: 'error', message: (err as Error).message });
        downloadingRef.current = false;
      }
    },
    [lightStyleUrl, darkStyleUrl],
  );

  return { state, download };
}
