const fs = require('fs');

let content = fs.readFileSync('App.tsx', 'utf8');

// 1. Add new imports
const importAddition = `
import { COLORS, GLASS_STYLES } from './src/design/theme';
import { GlassPanel } from './src/components/GlassPanel';
import { BottomSheet } from './src/components/BottomSheet';
import { DhruvaMarker } from './src/components/DhruvaMarker';
`;
content = content.replace("import { GoogleMapsSearchBar } from './src/navigation/SearchBar';", importAddition + "import { GoogleMapsSearchBar } from './src/navigation/SearchBar';");


// 2. Replace the UI block in AppContent
// We will replace from "  return (\n    <View style={styles.container}>" 
// down to "    </View>\n  );\n}\n\nfunction App()"

const uiRegex = /return \(\s*<View style=\{styles\.container\}>([\s\S]*?)<\/View>\s*\);\s*\}/;
const newUI = `return (
    <View style={styles.container}>
      <MapLibreMap
        ref={mapRef}
        style={styles.map}
        mapStyle={MAP_STYLE_URL}
        compass={true}
        compassPosition={{
          bottom: Math.round(insets.bottom + 420),
          left: 16,
        }}
        onTouchStart={() => setIsFollowingUser(false)}
        onPress={event => {
          if (gpsNeverFixedTimeout && !fusedLatLon) {
            const [lon, lat] = event.nativeEvent.lngLat;
            setManualOrigin(lat, lon);
          }
        }}
        onRegionIsChanging={event => {
          if (Number.isFinite(event.nativeEvent.bearing)) {
            setMapBearing(event.nativeEvent.bearing);
          }
        }}
        onRegionDidChange={event => {
          if (Number.isFinite(event.nativeEvent.bearing)) {
            setMapBearing(event.nativeEvent.bearing);
          }
        }}
      >
        <MapLibreCamera
          ref={cameraRef}
          initialViewState={{
            center: [78.9629, 20.5937],
            zoom: 4,
          }}
          center={
            isFollowingUser && displayLatLon
              ? [displayLatLon.lon, displayLatLon.lat]
              : undefined
          }
          zoom={isFollowingUser && displayLatLon ? DEFAULT_ZOOM : undefined}
          pitch={60} // Tilted perspective camera
          duration={0}
        />
        
        {/* Dark map overrides & 3D buildings */}
        <Layer id="dhruva-dark-background" type="background" paint={{ 'background-color': '#080D16' }} />
        <Layer id="dhruva-dark-water" type="fill" sourceLayer="water" paint={{ 'fill-color': '#05090F' }} />
        <Layer id="dhruva-dark-buildings" type="fill-extrusion" sourceLayer="building" paint={{
          'fill-extrusion-color': '#111C2B',
          'fill-extrusion-height': ['get', 'render_height'],
          'fill-extrusion-base': ['get', 'render_min_height'],
          'fill-extrusion-opacity': 0.8
        }} />

        {confidenceCircle && (
          <GeoJSONSource id="dhruvaConfidenceSource" data={confidenceCircle}>
            <Layer
              id="dhruvaConfidenceFill"
              type="fill"
              source="dhruvaConfidenceSource"
              paint={{
                'fill-color': isInertialOnly ? COLORS.warning : COLORS.brandCyanSecondary,
                'fill-opacity': isInertialOnly ? 0.18 : 0.13,
              }}
            />
            <Layer
              id="dhruvaConfidenceOutline"
              type="line"
              source="dhruvaConfidenceSource"
              paint={{
                'line-color': isInertialOnly ? COLORS.warning : COLORS.brandCyanSecondary,
                'line-width': isInertialOnly ? 2 : 1.5,
                'line-opacity': isInertialOnly ? 0.8 : 0.55,
              }}
            />
          </GeoJSONSource>
        )}
        
        {/* Active Navigation Route (Cyan style) */}
        {activeRoute && (
          <GeoJSONSource id="dhruvaRouteSource" data={activeRoute.geoJson}>
            <Layer
              id="dhruvaRouteCasing"
              type="line"
              source="dhruvaRouteSource"
              layout={{ 'line-cap': 'round', 'line-join': 'round' }}
              paint={{
                'line-color': COLORS.brandCyanGlow,
                'line-width': 12,
                'line-opacity': 0.5,
              }}
            />
            <Layer
              id="dhruvaRouteFill"
              type="line"
              source="dhruvaRouteSource"
              layout={{ 'line-cap': 'round', 'line-join': 'round' }}
              paint={{
                'line-color': COLORS.brandCyan,
                'line-width': 4,
                'line-opacity': 1.0,
              }}
            />
          </GeoJSONSource>
        )}

        {/* Destination Pin Marker */}
        {activeRoute && (
          <Marker
            lngLat={[activeRoute.destination.lon, activeRoute.destination.lat]}
            anchor="bottom"
          >
            <View style={styles.destinationMarker}>
              <View style={styles.destinationPinBubble}>
                <Text style={styles.destinationPinIcon}>🏁</Text>
              </View>
              <View style={styles.destinationPinArrow} />
            </View>
          </Marker>
        )}

        {displayLatLon && (
          <Marker lngLat={[displayLatLon.lon, displayLatLon.lat]} anchor="center">
            <DhruvaMarker headingDeg={headingDeg} mapBearing={mapBearing} />
          </Marker>
        )}
      </MapLibreMap>

      {gpsNeverFixedTimeout && !fusedLatLon && (
        <View style={styles.noGpsPromptContainer} pointerEvents="none">
          <GlassPanel style={styles.noGpsPromptCard}>
            <Text style={styles.noGpsPromptTitle}>{t.noGpsSignalTitle}</Text>
            <Text style={styles.noGpsPromptBody}>{t.tapMapToSetLocation}</Text>
          </GlassPanel>
        </View>
      )}

      {/* Top Floating Status Bar */}
      <View style={[styles.topCardContainer, { top: insets.top + 8 }]}>
        <GlassPanel style={styles.statusBar}>
          <Text style={styles.statusBrandText}>DHRUVA</Text>
          <View style={styles.statusIconsRow}>
            {isInertialOnly && (
               <View style={styles.offlineBadge}>
                 <Text style={styles.offlineBadgeText}>OFFLINE MODE</Text>
               </View>
            )}
            <Text style={styles.statusGpsText}>
              {state.gpsStatus} {gps?.accuracy ? \`(\${gps.accuracy.toFixed(0)}m)\` : ''}
            </Text>
          </View>
        </GlassPanel>

        {!activeRoute && (
           <GoogleMapsSearchBar
             isGpsOff={isInertialOnly}
             onSelectDestination={handleSelectDestination}
             userLat={fusedLatLon?.lat}
             userLon={fusedLatLon?.lon}
             t={t}
           />
        )}
      </View>

      {/* Map Controls */}
      <View style={[styles.floatingControls, { top: insets.top + 120 }]}>
         <TouchableOpacity
           style={[styles.glassFab, isFollowingUser && styles.glassFabActive]}
           onPress={handleRecenter}
           activeOpacity={0.8}
         >
           <Text style={[styles.glassFabIcon, isFollowingUser && styles.glassFabIconActive]}>⌖</Text>
         </TouchableOpacity>
         
         <View style={{marginTop: 16}}>
            <OfflinePackButton fusedLatLon={fusedLatLon} gps={gps} t={t} />
         </View>
      </View>

      {/* Bottom Floating Navigation Sheet */}
      {activeRoute && (
        <BottomSheet
          destinationName={activeRoute.destination.name}
          etaStr={\`\${activeRoute.durationMin} min\`}
          distanceStr={\`\${activeRoute.distanceKm} km\`}
          currentInstruction={activeRoute.steps?.[0]?.instruction || 'Proceed to route'}
          nextInstruction={activeRoute.steps?.[1]?.instruction}
          onExit={handleExitRoute}
          exitLabel={t.exitRoute || 'Exit'}
        />
      )}

      {/* Driver-friendly Regional Language Switcher Modal */}
      <LanguageSelectorModal
        visible={showLanguageModal}
        onClose={() => setShowLanguageModal(false)}
      />
    </View>
  );
}`;

content = content.replace(uiRegex, newUI);

// Replace styles
const styleAppend = `

  statusBar: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingVertical: 12,
    marginBottom: 16,
  },
  statusBrandText: {
    color: '#00D9FF',
    fontSize: 16,
    fontWeight: 'bold',
    letterSpacing: 2,
  },
  statusIconsRow: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  offlineBadge: {
    backgroundColor: 'rgba(255, 0, 0, 0.2)',
    paddingHorizontal: 8,
    paddingVertical: 4,
    borderRadius: 4,
    marginRight: 8,
    borderWidth: 1,
    borderColor: 'rgba(255, 0, 0, 0.5)',
  },
  offlineBadgeText: {
    color: '#F87171',
    fontSize: 10,
    fontWeight: 'bold',
  },
  statusGpsText: {
    color: '#8B9BB4',
    fontSize: 12,
  },
  floatingControls: {
    position: 'absolute',
    right: 16,
    alignItems: 'flex-end',
    zIndex: 50,
  },
  glassFab: {
    width: 48,
    height: 48,
    borderRadius: 24,
    backgroundColor: 'rgba(17, 24, 39, 0.85)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.08)',
    justifyContent: 'center',
    alignItems: 'center',
  },
  glassFabActive: {
    borderColor: '#00D9FF',
    backgroundColor: 'rgba(30, 41, 59, 0.95)',
  },
  glassFabIcon: {
    fontSize: 24,
    color: '#F5FAFF',
  },
  glassFabIconActive: {
    color: '#00D9FF',
  },
});`;

content = content.replace(/}\);\s*$/, styleAppend);

fs.writeFileSync('App.tsx', content);
console.log('App.tsx patched successfully');
