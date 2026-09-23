/**
 * Offline map tile download — the mechanism behind the "map rendering keeps
 * working with zero network" claim. Scoped precisely: this covers map
 * *tiles* only, not search or routing (routing.ts still calls Overpass/
 * Nominatim/OSRM live — see DHRUVA_MASTER.md's Discrepancy Log and §12
 * Communication Rules for the corrected, scoped claim: "zero network calls
 * during positioning," not "during navigation"). Built without needing a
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

const DEMO_AREA_PACK_ID = 'dhruva-demo-area';

/** A generous default: the demo route isn't finalized yet (see
 * PROTOTYPE_PLAN.md), so this errs toward covering more ground than a
 * single short walk needs rather than risking a hole in coverage on the
 * day. 1.5km radius easily covers a walk/drive around one block or route
 * segment; re-run the download if the actual route ends up bigger. */
const DEFAULT_RADIUS_M = 1500;
const DEFAULT_MIN_ZOOM = 12;
const DEFAULT_MAX_ZOOM = 17; // matches App.tsx's DEFAULT_ZOOM for the live camera — no point caching zoom levels never displayed

function computeBoundsAroundPoint(center: LatLon, radiusMetres: number): LngLatBounds {
  const ne = localXYToLatLon(radiusMetres, radiusMetres, center.lat, center.lon);
  const sw = localXYToLatLon(-radiusMetres, -radiusMetres, center.lat, center.lon);
  return [sw.lon, sw.lat, ne.lon, ne.lat];
}

export type OfflinePackUiState =
  | { phase: 'idle' }
  | { phase: 'downloading'; percentage: number; tileCount: number }
  | { phase: 'complete'; tileCount: number }
  | { phase: 'error'; message: string };

export function useOfflineMapPack(mapStyleUrl: string) {
  const [state, setState] = useState<OfflinePackUiState>({ phase: 'idle' });
  const downloadingRef = useRef(false);
  // OfflineManager identifies packs by an auto-generated UUID it returns
  // from createPack() — NOT by whatever's put in `metadata`. An earlier
  // version of this hook called deletePack(DEMO_AREA_PACK_ID) using the
  // metadata string directly, which never matched any real pack id, so the
  // delete silently no-op'd (caught by an empty catch) and every
  // re-download left the previous pack's tiles orphaned on disk instead of
  // replacing them. This ref holds the *real* id so cleanup actually works.
  const realPackIdRef = useRef<string | null>(null);

  const download = useCallback(
    async (center: LatLon, radiusMetres = DEFAULT_RADIUS_M) => {
      if (downloadingRef.current) {
        return; // one download at a time — avoid double-triggering from an eager tap
      }
      downloadingRef.current = true;
      setState({ phase: 'downloading', percentage: 0, tileCount: 0 });

      try {
        // Recover the real id of a previous pack from this hook instance,
        // or (covers the app-restarted case, since this ref doesn't
        // survive a reload but the pack on disk does) look one up by our
        // own metadata tag among all persisted packs.
        let existingId = realPackIdRef.current;
        if (existingId == null) {
          const packs = await OfflineManager.getPacks();
          const match = packs.find(p => p.metadata?.id === DEMO_AREA_PACK_ID);
          existingId = match?.id ?? null;
        }
        if (existingId != null) {
          try {
            await OfflineManager.deletePack(existingId);
          } catch {
            // already gone or never existed — nothing to clean up, proceed
          }
        }

        const pack = await OfflineManager.createPack(
          {
            mapStyle: mapStyleUrl,
            bounds: computeBoundsAroundPoint(center, radiusMetres),
            minZoom: DEFAULT_MIN_ZOOM,
            maxZoom: DEFAULT_MAX_ZOOM,
            metadata: { id: DEMO_AREA_PACK_ID, createdAt: Date.now() },
          },
          (_pack, status) => {
            if (status.state === 'complete') {
              setState({ phase: 'complete', tileCount: status.completedTileCount });
              downloadingRef.current = false;
            } else {
              setState({
                phase: 'downloading',
                percentage: status.percentage,
                tileCount: status.completedTileCount,
              });
            }
          },
          (_pack, error) => {
            setState({ phase: 'error', message: error.message });
            downloadingRef.current = false;
          },
        );
        realPackIdRef.current = pack.id;
      } catch (err) {
        setState({ phase: 'error', message: (err as Error).message });
        downloadingRef.current = false;
      }
    },
    [mapStyleUrl],
  );

  return { state, download };
}
