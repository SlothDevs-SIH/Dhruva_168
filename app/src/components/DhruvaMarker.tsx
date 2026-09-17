import React, { useEffect, useRef } from 'react';
import { View, StyleSheet, Animated } from 'react-native';
import { COLORS } from '../design/theme';

interface DhruvaMarkerProps {
  headingDeg: number | null;
  mapBearing?: number;
}

export const DhruvaMarker: React.FC<DhruvaMarkerProps> = ({
  headingDeg,
  mapBearing = 0,
}) => {
  const pulse = useRef(new Animated.Value(0)).current;

  useEffect(() => {
    const loop = Animated.loop(
      Animated.sequence([
        Animated.timing(pulse, {
          toValue: 1,
          duration: 2000,
          useNativeDriver: true,
        }),
        Animated.timing(pulse, {
          toValue: 0,
          duration: 0,
          useNativeDriver: true,
        }),
      ])
    );
    loop.start();
    return () => loop.stop();
  }, [pulse]);

  const scale = pulse.interpolate({
    inputRange: [0, 1],
    outputRange: [1, 2.5],
  });

  const opacity = pulse.interpolate({
    inputRange: [0, 0.7, 1],
    outputRange: [0.6, 0.1, 0],
  });

  // Calculate rotation relative to map bearing
  const effectiveRotation =
    headingDeg !== null ? headingDeg - mapBearing : 0;
  const rotationStr = `${effectiveRotation}deg`;

  return (
    <View style={styles.container}>
      {/* Pulse effect */}
      <Animated.View
        style={[
          styles.pulseRing,
          { transform: [{ scale }], opacity },
        ]}
      />

      {/* Center Marker */}
      <View style={styles.markerCenter}>
        {/* Directional Arrow inside center */}
        {headingDeg !== null && (
          <View style={[styles.arrowWrapper, { transform: [{ rotate: rotationStr }] }]}>
            <View style={styles.arrow} />
          </View>
        )}
      </View>
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    width: 60,
    height: 60,
    justifyContent: 'center',
    alignItems: 'center',
  },
  pulseRing: {
    position: 'absolute',
    width: 24,
    height: 24,
    borderRadius: 12,
    backgroundColor: COLORS.brandCyan,
  },
  markerCenter: {
    width: 20,
    height: 20,
    borderRadius: 10,
    backgroundColor: COLORS.backgroundPrimary,
    borderWidth: 2,
    borderColor: COLORS.brandCyan,
    justifyContent: 'center',
    alignItems: 'center',
    // Glow effect
    shadowColor: COLORS.brandCyan,
    shadowOffset: { width: 0, height: 0 },
    shadowOpacity: 0.8,
    shadowRadius: 10,
    elevation: 8,
  },
  arrowWrapper: {
    position: 'absolute',
    width: 20,
    height: 20,
    justifyContent: 'flex-start',
    alignItems: 'center',
  },
  arrow: {
    width: 0,
    height: 0,
    backgroundColor: 'transparent',
    borderStyle: 'solid',
    borderLeftWidth: 4,
    borderRightWidth: 4,
    borderBottomWidth: 6,
    borderLeftColor: 'transparent',
    borderRightColor: 'transparent',
    borderBottomColor: COLORS.textPrimary,
    marginTop: -2,
  },
});
