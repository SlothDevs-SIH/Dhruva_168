package com.dhruvaapp.kt.config

/**
 * Kotlin port of app/src/config/apiKeys.ts. Every key here gates one
 * specific online-only feature and nothing else — core navigation never
 * depends on any of these. A blank value just means the gated feature
 * silently doesn't render.
 *
 * TomTom Traffic Flow tiles — https://developer.tomtom.com (free tier).
 * Same free-tier developer key already committed in the RN app's
 * apiKeys.ts for team convenience (this repo is private) — swap to a
 * secrets manager before ever making the repo public.
 */
const val TOMTOM_API_KEY = "KHc8w2rnwjWUOlXwQBtEiGVIriu7QQtq"
