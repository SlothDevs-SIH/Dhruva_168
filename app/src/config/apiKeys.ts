/**
 * API keys for online-only features. Every key here gates one specific
 * feature and nothing else — core navigation (routing, turn-by-turn,
 * on-device positioning) never depends on any of these and keeps working
 * with all of them blank.
 *
 * A blank value here just means the gated feature silently doesn't render
 * (see the per-key comments below) — never a crash or broken UI state. If
 * a key below is filled in, it's a free-tier developer key from a
 * teammate's personal account, committed here for team convenience since
 * this repo is private — swap to an env var / secrets manager before ever
 * making the repo public or shipping a build outside the team.
 */

/**
 * TomTom Traffic Flow tiles — https://developer.tomtom.com (free tier).
 * Powers the live-traffic overlay in online mode
 * (App.tsx's traffic RasterSource). Blank = traffic layer silently doesn't
 * render; nothing else is affected.
 */
export const TOMTOM_API_KEY = 'KHc8w2rnwjWUOlXwQBtEiGVIriu7QQtq';
