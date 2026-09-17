/**
 * API keys for online-only features. Every key here gates one specific
 * feature and nothing else — core navigation (routing, turn-by-turn,
 * on-device positioning) never depends on any of these and keeps working
 * with all of them blank.
 *
 * Left blank on purpose: these are free-tier developer keys tied to a
 * personal account, not something to commit as a real value. Get one and
 * fill it in locally (or wire this up to an env var / secrets manager
 * before shipping a build anyone else runs).
 */

/**
 * TomTom Traffic Flow tiles — https://developer.tomtom.com (free tier).
 * Powers the live-traffic overlay in online mode
 * (App.tsx's traffic RasterSource). Blank = traffic layer silently doesn't
 * render; nothing else is affected.
 */
export const TOMTOM_API_KEY = '';
