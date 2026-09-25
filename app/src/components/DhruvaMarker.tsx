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
  // Calculate rotation relative to map bearing
  const effectiveRotation =
    headingDeg !== null ? headingDeg - mapBearing : 0;
  const rotationStr = `${effectiveRotation}deg`;

  return (
    <View style={styles.container}>
      {/* Navigation Arrow */}
      <View style={[styles.navArrowContainer, { transform: [{ rotate: rotationStr }] }]}>
        {/* Base transparent ellipse (rotates with arrow) */}
        <View style={styles.baseCircle} />
        <View style={styles.navArrow} />
        <View style={styles.navArrowInner} />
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
  baseCircle: {
    position: 'absolute',
    width: 44,
    height: 44,
    borderRadius: 22,
    backgroundColor: 'rgba(255, 255, 255, 0.6)',
    transform: [
      { translateY: 2 },
      { scaleY: 0.75 }
    ],
  },
  navArrowContainer: {
    justifyContent: 'center',
    alignItems: 'center',
    // Glow effect
    shadowColor: COLORS.brandCyan,
    shadowOffset: { width: 0, height: 0 },
    shadowOpacity: 0.8,
    shadowRadius: 10,
    elevation: 8,
  },
  navArrow: {
    width: 0,
    height: 0,
    backgroundColor: 'transparent',
    borderStyle: 'solid',
    borderLeftWidth: 12,
    borderRightWidth: 12,
    borderBottomWidth: 24,
    borderLeftColor: 'transparent',
    borderRightColor: 'transparent',
    borderBottomColor: '#4285F4',
  },
  navArrowInner: {
    position: 'absolute',
    width: 0,
    height: 0,
    backgroundColor: 'transparent',
    borderStyle: 'solid',
    borderLeftWidth: 2,
    borderRightWidth: 2,
    borderBottomWidth: 14,
    borderLeftColor: 'transparent',
    borderRightColor: 'transparent',
    borderBottomColor: 'white',
    bottom: 2,
  },
});
