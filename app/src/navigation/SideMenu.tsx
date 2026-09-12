import React, { useEffect, useRef } from 'react';
import {
  View,
  Text,
  StyleSheet,
  TouchableOpacity,
  Animated,
  Dimensions,
  TouchableWithoutFeedback,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useTheme, MapViewMode } from '../theme/ThemeContext';

interface SideMenuProps {
  isOpen: boolean;
  onClose: () => void;
  onOpenLanguage: () => void;
  currentLangCode: string;
  gpsAvailable: boolean;
  onSetLocationManual: () => void;
}

const { width: SCREEN_WIDTH } = Dimensions.get('window');
const MENU_WIDTH = Math.min(SCREEN_WIDTH * 0.75, 300);

export const SideMenu: React.FC<SideMenuProps> = ({
  isOpen,
  onClose,
  onOpenLanguage,
  currentLangCode,
  gpsAvailable,
  onSetLocationManual,
}) => {
  const insets = useSafeAreaInsets();
  const { isDarkMode, toggleTheme, colors, mapViewMode, setMapViewMode } = useTheme();

  const slideAnim = useRef(new Animated.Value(-MENU_WIDTH)).current;
  const fadeAnim = useRef(new Animated.Value(0)).current;

  useEffect(() => {
    if (isOpen) {
      Animated.parallel([
        Animated.timing(slideAnim, {
          toValue: 0,
          duration: 300,
          useNativeDriver: true,
        }),
        Animated.timing(fadeAnim, {
          toValue: 1,
          duration: 300,
          useNativeDriver: true,
        }),
      ]).start();
    } else {
      Animated.parallel([
        Animated.timing(slideAnim, {
          toValue: -MENU_WIDTH,
          duration: 250,
          useNativeDriver: true,
        }),
        Animated.timing(fadeAnim, {
          toValue: 0,
          duration: 250,
          useNativeDriver: true,
        }),
      ]).start();
    }
  }, [isOpen, slideAnim, fadeAnim]);

  const styles = StyleSheet.create({
    overlay: {
      position: 'absolute',
      top: 0,
      left: 0,
      right: 0,
      bottom: 0,
      backgroundColor: 'rgba(0,0,0,0.5)',
      zIndex: 100,
    },
    menuContainer: {
      position: 'absolute',
      top: 0,
      left: 0,
      bottom: 0,
      width: MENU_WIDTH,
      backgroundColor: colors.surface,
      zIndex: 101,
      shadowColor: '#000',
      shadowOffset: { width: 4, height: 0 },
      shadowOpacity: 0.15,
      shadowRadius: 12,
      elevation: 10,
    },
    content: {
      flex: 1,
      paddingTop: insets.top + 20,
      paddingHorizontal: 20,
    },
    headerRow: {
      flexDirection: 'row',
      justifyContent: 'space-between',
      alignItems: 'center',
      marginBottom: 30,
    },
    title: {
      fontSize: 22,
      fontWeight: '800',
      color: colors.ink,
      letterSpacing: -0.5,
    },
    closeBtn: {
      padding: 8,
    },
    closeBtnText: {
      fontSize: 24,
      color: colors.slate,
    },
    sectionTitle: {
      fontSize: 12,
      fontWeight: '700',
      color: colors.slateSoft,
      textTransform: 'uppercase',
      letterSpacing: 1,
      marginTop: 20,
      marginBottom: 10,
    },
    menuItemRow: {
      flexDirection: 'row',
      alignItems: 'center',
      justifyContent: 'space-between',
      paddingVertical: 14,
      borderBottomWidth: StyleSheet.hairlineWidth,
      borderBottomColor: colors.border,
    },
    menuItemLabel: {
      flex: 1,
      fontSize: 16,
      fontWeight: '600',
      color: colors.ink,
      marginRight: 12,
    },
    button: {
      backgroundColor: colors.accentSoft,
      paddingVertical: 6,
      paddingHorizontal: 12,
      borderRadius: 16,
    },
    buttonText: {
      color: colors.accent,
      fontWeight: '700',
      fontSize: 13,
    },
    viewModeContainer: {
      flexDirection: 'row',
      backgroundColor: colors.surfaceMuted,
      borderRadius: 12,
      padding: 4,
      marginTop: 8,
    },
    viewModeBtn: {
      flex: 1,
      paddingVertical: 10,
      alignItems: 'center',
      borderRadius: 8,
    },
    viewModeBtnActive: {
      backgroundColor: colors.surface,
      shadowColor: '#000',
      shadowOffset: { width: 0, height: 2 },
      shadowOpacity: 0.1,
      shadowRadius: 4,
      elevation: 2,
    },
    viewModeText: {
      fontSize: 13,
      fontWeight: '600',
      color: colors.slate,
    },
    viewModeTextActive: {
      color: colors.ink,
      fontWeight: '700',
    },
  });

  // If the menu is fully closed (not animating out), we can unmount it or set pointerEvents
  // For performance, we keep it mounted but hide via pointerEvents if faded out
  return (
    <View style={StyleSheet.absoluteFill} pointerEvents={isOpen ? 'auto' : 'none'}>
      <TouchableWithoutFeedback onPress={onClose}>
        <Animated.View style={[styles.overlay, { opacity: fadeAnim }]} />
      </TouchableWithoutFeedback>

      <Animated.View style={[styles.menuContainer, { transform: [{ translateX: slideAnim }] }]}>
        <View style={styles.content}>
          <View style={styles.headerRow}>
            <Text style={styles.title}>Menu</Text>
            <TouchableOpacity style={styles.closeBtn} onPress={onClose} hitSlop={{ top: 10, bottom: 10, left: 10, right: 10 }}>
              <Text style={styles.closeBtnText}>✕</Text>
            </TouchableOpacity>
          </View>

          {/* Theme Settings */}
          <Text style={styles.sectionTitle}>Appearance</Text>
          <View style={styles.menuItemRow}>
            <Text style={styles.menuItemLabel}>Dark Mode</Text>
            <TouchableOpacity style={styles.button} onPress={toggleTheme}>
              <Text style={styles.buttonText}>{isDarkMode ? 'ON' : 'OFF'}</Text>
            </TouchableOpacity>
          </View>

          {/* Language */}
          <Text style={styles.sectionTitle}>Language</Text>
          <View style={styles.menuItemRow}>
            <Text style={styles.menuItemLabel}>Select Language</Text>
            <TouchableOpacity style={styles.button} onPress={onOpenLanguage}>
              <Text style={styles.buttonText}>{currentLangCode.toUpperCase()}</Text>
            </TouchableOpacity>
          </View>

          {/* Location */}
          <Text style={styles.sectionTitle}>Location</Text>
          <View style={styles.menuItemRow}>
            <Text style={styles.menuItemLabel}>Manual Location (Dead Reckoning)</Text>
            <TouchableOpacity
              style={[styles.button, gpsAvailable && { opacity: 0.5 }]}
              onPress={onSetLocationManual}
              disabled={gpsAvailable}
            >
              <Text style={styles.buttonText}>SET</Text>
            </TouchableOpacity>
          </View>

          {/* Map View Mode */}
          <Text style={styles.sectionTitle}>Map View</Text>
          <View style={styles.viewModeContainer}>
            {(['default', 'satellite', 'terrain'] as MapViewMode[]).map((mode) => (
              <TouchableOpacity
                key={mode}
                style={[styles.viewModeBtn, mapViewMode === mode && styles.viewModeBtnActive]}
                onPress={() => setMapViewMode(mode)}
              >
                <Text style={[styles.viewModeText, mapViewMode === mode && styles.viewModeTextActive]}>
                  {mode.charAt(0).toUpperCase() + mode.slice(1)}
                </Text>
              </TouchableOpacity>
            ))}
          </View>
        </View>
      </Animated.View>
    </View>
  );
};
