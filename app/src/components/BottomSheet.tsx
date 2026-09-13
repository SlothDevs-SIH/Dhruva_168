import React, { useRef, useState } from 'react';
import { 
  View, 
  Text, 
  StyleSheet, 
  Animated, 
  PanResponder, 
  Dimensions, 
  TouchableOpacity 
} from 'react-native';
import { COLORS, RADIUS, SPACING, GLASS_STYLES } from '../design/theme';
import { useSafeAreaInsets } from 'react-native-safe-area-context';

const { height: SCREEN_HEIGHT } = Dimensions.get('window');

interface BottomSheetProps {
  destinationName?: string;
  etaStr?: string;
  distanceStr?: string;
  currentInstruction?: string;
  nextInstruction?: string;
  onExit?: () => void;
  exitLabel?: string;
}

export const BottomSheet: React.FC<BottomSheetProps> = ({
  destinationName = 'Destination',
  etaStr = '-- min',
  distanceStr = '-- km',
  currentInstruction = 'Proceed to route',
  nextInstruction,
  onExit,
  exitLabel = 'Exit'
}) => {
  const insets = useSafeAreaInsets();
  
  // Snap points
  const COLLAPSED_HEIGHT = 120 + insets.bottom;
  const EXPANDED_HEIGHT = 300 + insets.bottom;
  
  const [isExpanded, setIsExpanded] = useState(false);
  
  const panY = useRef(new Animated.Value(SCREEN_HEIGHT - COLLAPSED_HEIGHT)).current;
  const translateY = panY.interpolate({
    inputRange: [-1, 0, SCREEN_HEIGHT],
    outputRange: [0, 0, SCREEN_HEIGHT],
  });

  const resetPositionAnim = Animated.spring(panY, {
    toValue: isExpanded ? SCREEN_HEIGHT - EXPANDED_HEIGHT : SCREEN_HEIGHT - COLLAPSED_HEIGHT,
    useNativeDriver: true,
    tension: 50,
    friction: 8,
  });

  const panResponder = useRef(
    PanResponder.create({
      onStartShouldSetPanResponder: () => true,
      onMoveShouldSetPanResponder: () => true,
      onPanResponderMove: Animated.event([null, { moveY: panY }], {
        useNativeDriver: false,
      }),
      onPanResponderRelease: (e, gestureState) => {
        if (gestureState.dy < -50) {
          // Swipe up
          setIsExpanded(true);
          Animated.spring(panY, {
            toValue: SCREEN_HEIGHT - EXPANDED_HEIGHT,
            useNativeDriver: true,
            tension: 50,
            friction: 8,
          }).start();
        } else if (gestureState.dy > 50) {
          // Swipe down
          setIsExpanded(false);
          Animated.spring(panY, {
            toValue: SCREEN_HEIGHT - COLLAPSED_HEIGHT,
            useNativeDriver: true,
            tension: 50,
            friction: 8,
          }).start();
        } else {
          resetPositionAnim.start();
        }
      },
    })
  ).current;

  return (
    <Animated.View 
      style={[
        styles.container, 
        { transform: [{ translateY }] }
      ]}
    >
      <View style={styles.sheetContent}>
        {/* Drag Handle Area */}
        <View style={styles.dragHandleContainer} {...panResponder.panHandlers}>
          <View style={styles.dragHandle} />
        </View>

        {/* Header / Collapsed Content */}
        <View style={styles.header}>
          <Text style={styles.etaText}>{etaStr} · {distanceStr}</Text>
          <Text style={styles.destinationName} numberOfLines={1}>{destinationName}</Text>
        </View>

        <View style={styles.instructionContainer}>
          <Text style={styles.currentInstructionText} numberOfLines={2}>
            {currentInstruction}
          </Text>
        </View>

        {/* Exit Button - always visible */}
        <View style={styles.exitRow}>
          <TouchableOpacity style={styles.exitBtn} onPress={onExit} activeOpacity={0.8}>
            <Text style={styles.exitBtnText}>✕ {exitLabel}</Text>
          </TouchableOpacity>
        </View>

        {/* Expanded Content */}
        <View style={styles.expandedContent}>
          {nextInstruction && (
            <View style={styles.nextInstructionBox}>
              <Text style={styles.nextLabel}>Next:</Text>
              <Text style={styles.nextInstructionText} numberOfLines={1}>
                {nextInstruction}
              </Text>
            </View>
          )}
        </View>
      </View>
    </Animated.View>
  );
};

const styles = StyleSheet.create({
  container: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    height: SCREEN_HEIGHT,
    backgroundColor: 'transparent',
    zIndex: 100,
  },
  sheetContent: {
    ...GLASS_STYLES.panel,
    height: SCREEN_HEIGHT, // Extends beyond the screen bottom
    borderBottomLeftRadius: 0,
    borderBottomRightRadius: 0,
    borderWidth: 1,
    borderBottomWidth: 0,
    paddingHorizontal: SPACING.md,
  },
  dragHandleContainer: {
    height: 30,
    width: '100%',
    alignItems: 'center',
    justifyContent: 'center',
  },
  dragHandle: {
    width: 40,
    height: 4,
    borderRadius: RADIUS.pill,
    backgroundColor: COLORS.textMuted,
  },
  header: {
    flexDirection: 'row',
    alignItems: 'baseline',
    marginBottom: SPACING.xs,
  },
  etaText: {
    color: COLORS.brandCyan,
    fontSize: 28,
    fontWeight: '700',
    marginRight: SPACING.md,
  },
  distanceText: {
    color: COLORS.textPrimary,
    fontSize: 20,
    fontWeight: '500',
    marginRight: SPACING.md,
  },
  destinationName: {
    color: COLORS.textSecondary,
    fontSize: 14,
    flex: 1,
  },
  instructionContainer: {
    marginTop: SPACING.sm,
    marginBottom: SPACING.md,
  },
  currentInstructionText: {
    color: COLORS.textPrimary,
    fontSize: 20,
    fontWeight: '600',
  },
  expandedContent: {
    marginTop: SPACING.lg,
    borderTopWidth: 1,
    borderTopColor: COLORS.borderDefault,
    paddingTop: SPACING.md,
  },
  nextInstructionBox: {
    marginBottom: SPACING.xl,
  },
  nextLabel: {
    color: COLORS.textMuted,
    fontSize: 12,
    textTransform: 'uppercase',
    letterSpacing: 1,
    marginBottom: 4,
  },
  nextInstructionText: {
    color: COLORS.textSecondary,
    fontSize: 16,
  },
  exitRow: {
    alignItems: 'flex-end',
    marginTop: SPACING.sm,
  },
  exitBtn: {
    backgroundColor: COLORS.danger,
    paddingVertical: 6,
    paddingHorizontal: 14,
    borderRadius: RADIUS.pill,
    alignItems: 'center',
  },
  exitBtnText: {
    color: '#FFFFFF',
    fontWeight: '700',
    fontSize: 12,
  },
});
