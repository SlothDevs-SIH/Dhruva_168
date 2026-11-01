package com.dhruvaapp.kt.config

/**
 * Kotlin port of app/src/config/apiKeys.ts. Every key here gates one
 * specific online-only feature and nothing else — core navigation never
 * depends on any of these. A blank value just means the gated feature
 * silently doesn't render.
 *
 * TomTom Traffic Flow tiles — https://developer.tomtom.com (free tier).
 * Supply your own key here (never commit it) —
 * load it from local.properties or a secrets manager.
 */
const val TOMTOM_API_KEY = ""
