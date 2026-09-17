import React, { useRef, useEffect } from 'react';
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
import { COLORS, RADIUS } from '../design/theme';
import { TranslationStrings } from '../i18n/translations';

export type MapViewMode = 'default' | 'satellite' | 'terrain';

interface SidebarProps {
  isVisible: boolean;
  onClose: () => void;
  isDarkMode: boolean;
  onToggleDarkMode: () => void;
  onOpenLanguage: () => void;
  currentLangCode: string;
  t: TranslationStrings;
  /** Whether the device currently has a working network connection — gates
   * every online-only feature below (satellite/terrain imagery, live
   * traffic). Core navigation is never gated by this. */
  isOnline: boolean;
  mapViewMode: MapViewMode;
  onSetMapViewMode: (mode: MapViewMode) => void;
  showTraffic: boolean;
  onToggleTraffic: () => void;
  /** False when no traffic API key is configured (src/config/apiKeys.ts) —
   * independent of isOnline, since a missing key can't be fixed by
   * reconnecting. */
  trafficAvailable: boolean;
}

const { width } = Dimensions.get('window');
const SIDEBAR_WIDTH = width * 0.75;

export const Sidebar: React.FC<SidebarProps> = ({
  isVisible,
  onClose,
  isDarkMode,
  onToggleDarkMode,
  onOpenLanguage,
  currentLangCode,
  t,
  isOnline,
  mapViewMode,
  onSetMapViewMode,
  showTraffic,
  onToggleTraffic,
  trafficAvailable,
}) => {
  const insets = useSafeAreaInsets();
  const slideAnim = useRef(new Animated.Value(-SIDEBAR_WIDTH)).current;
  const fadeAnim = useRef(new Animated.Value(0)).current;

  useEffect(() => {
    if (isVisible) {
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
          toValue: -SIDEBAR_WIDTH,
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
  }, [isVisible, slideAnim, fadeAnim]);

  if (!isVisible && (slideAnim as any)._value === -SIDEBAR_WIDTH) {
    return null; // completely unmounted when hidden
  }

  return (
    <View style={[StyleSheet.absoluteFill, { zIndex: 999 }]} pointerEvents={isVisible ? 'auto' : 'none'}>
      {/* Backdrop */}
      <TouchableWithoutFeedback onPress={onClose}>
        <Animated.View style={[styles.backdrop, { opacity: fadeAnim }]} />
      </TouchableWithoutFeedback>

      {/* Sidebar Panel */}
      <Animated.View
        style={[
          styles.sidebarContainer,
          !isDarkMode && styles.sidebarContainerLight,
          {
            paddingTop: insets.top + 24,
            paddingBottom: insets.bottom + 24,
            transform: [{ translateX: slideAnim }],
          },
        ]}
      >
        <View style={styles.header}>
          <Text style={[styles.brandTitle, !isDarkMode && styles.brandTitleLight]}>DHRUVA</Text>
          <Text style={styles.brandSubtitle}>NAVIGATION BEYOND CONNECTIVITY</Text>
        </View>

        <View style={styles.menuContainer}>

          <TouchableOpacity style={styles.menuItem} onPress={onOpenLanguage}>
            <Text style={styles.menuIcon}>🌐</Text>
            <View style={styles.menuTextCol}>
              <Text style={[styles.menuText, !isDarkMode && styles.menuTextLight]}>{t.language || 'Language'}</Text>
              <Text style={[styles.menuSubtext, !isDarkMode && styles.menuSubtextLight]}>{currentLangCode.toUpperCase()}</Text>
            </View>
            <Text style={[styles.menuChevron, !isDarkMode && styles.menuChevronLight]}>›</Text>
          </TouchableOpacity>

          <View style={styles.divider} />

          {/* Theme Segmented Control */}
          <Text style={[styles.sectionLabel, !isDarkMode && styles.sectionLabelLight]}>
            {t.darkMode || 'Appearance'}
          </Text>
          <View style={[styles.segmentedControl, !isDarkMode && styles.segmentedControlLight]}>
            <TouchableOpacity
              style={[
                styles.segmentBtn,
                !isDarkMode && styles.segmentBtnActiveLight,
              ]}
              onPress={() => { if (isDarkMode) onToggleDarkMode(); }}
              activeOpacity={0.7}
            >
              <Text style={styles.segmentIcon}>☀️</Text>
              <Text style={[
                styles.segmentText,
                !isDarkMode && styles.segmentTextActiveLight,
              ]}>Light</Text>
            </TouchableOpacity>

            <TouchableOpacity
              style={[
                styles.segmentBtn,
                isDarkMode && styles.segmentBtnActiveDark,
              ]}
              onPress={() => { if (!isDarkMode) onToggleDarkMode(); }}
              activeOpacity={0.7}
            >
              <Text style={styles.segmentIcon}>🌙</Text>
              <Text style={[
                styles.segmentText,
                isDarkMode && styles.segmentTextActiveDark,
              ]}>Dark</Text>
            </TouchableOpacity>
          </View>

          <View style={styles.divider} />

          {/* Online-only: satellite/terrain imagery, live traffic. Disabled
              (not hidden) while offline, so it's clear these exist and
              explains why they're greyed out, rather than looking removed. */}
          <View style={styles.sectionLabelRow}>
            <Text style={[styles.sectionLabel, !isDarkMode && styles.sectionLabelLight]}>
              {t.map || 'Map View'}
            </Text>
            {!isOnline && (
              <Text style={styles.onlineOnlyBadge}>ONLINE ONLY</Text>
            )}
          </View>
          <View
            style={[styles.segmentedControl, !isDarkMode && styles.segmentedControlLight]}
            pointerEvents={isOnline ? 'auto' : 'none'}
          >
            {(['default', 'satellite', 'terrain'] as MapViewMode[]).map(mode => (
              <TouchableOpacity
                key={mode}
                style={[
                  styles.segmentBtn,
                  mapViewMode === mode && (isDarkMode ? styles.segmentBtnActiveDark : styles.segmentBtnActiveLight),
                  !isOnline && styles.segmentBtnDisabled,
                ]}
                onPress={() => onSetMapViewMode(mode)}
                activeOpacity={0.7}
                disabled={!isOnline}
              >
                <Text style={[
                  styles.segmentText,
                  mapViewMode === mode && (isDarkMode ? styles.segmentTextActiveDark : styles.segmentTextActiveLight),
                ]}>{mode === 'default' ? 'Map' : mode === 'satellite' ? 'Satellite' : 'Terrain'}</Text>
              </TouchableOpacity>
            ))}
          </View>

          <TouchableOpacity
            style={[
              styles.menuItem,
              (!isOnline || !trafficAvailable) && styles.menuItemDisabled,
            ]}
            onPress={onToggleTraffic}
            disabled={!isOnline || !trafficAvailable}
            activeOpacity={0.7}
          >
            <Text style={styles.menuIcon}>🚦</Text>
            <View style={styles.menuTextCol}>
              <Text style={[styles.menuText, !isDarkMode && styles.menuTextLight]}>Live Traffic</Text>
              <Text style={[styles.menuSubtext, !isDarkMode && styles.menuSubtextLight]}>
                {!isOnline ? 'Needs a connection' : !trafficAvailable ? 'No traffic API key configured' : showTraffic ? 'On' : 'Off'}
              </Text>
            </View>
            <View style={[styles.trafficToggleTrack, showTraffic && isOnline && trafficAvailable && styles.trafficToggleTrackOn]}>
              <View style={[styles.trafficToggleThumb, showTraffic && isOnline && trafficAvailable && styles.trafficToggleThumbOn]} />
            </View>
          </TouchableOpacity>

        </View>

      </Animated.View>
    </View>
  );
};

const styles = StyleSheet.create({
  backdrop: {
    position: 'absolute',
    left: 0,
    right: 0,
    top: 0,
    bottom: 0,
    backgroundColor: 'rgba(0,0,0,0.6)',
  },
  sidebarContainer: {
    position: 'absolute',
    top: 0,
    bottom: 0,
    left: 0,
    width: SIDEBAR_WIDTH,
    backgroundColor: '#05090F', // deep space dark
    borderRightWidth: 1,
    borderRightColor: 'rgba(0, 217, 255, 0.1)',
    shadowColor: COLORS.brandCyan,
    shadowOffset: { width: 5, height: 0 },
    shadowOpacity: 0.1,
    shadowRadius: 15,
    elevation: 20,
    flexDirection: 'column',
  },
  header: {
    alignItems: 'center',
    marginBottom: 40,
  },
  brandTitle: {
    fontSize: 24,
    fontWeight: '800',
    color: '#F5FAFF',
    letterSpacing: 4,
    marginBottom: 4,
  },
  brandSubtitle: {
    fontSize: 8,
    fontWeight: '700',
    color: COLORS.brandCyan,
    letterSpacing: 2,
    textAlign: 'center',
  },
  menuContainer: {
    flex: 1,
    paddingHorizontal: 20,
  },
  menuItem: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingVertical: 16,
    borderRadius: RADIUS.md,
  },
  menuItemActive: {
    backgroundColor: 'rgba(0, 217, 255, 0.1)',
    borderWidth: 1,
    borderColor: 'rgba(0, 217, 255, 0.2)',
    paddingHorizontal: 12,
    marginLeft: -12, // Offset padding
  },
  menuIcon: {
    fontSize: 20,
    marginRight: 16,
    width: 24,
    textAlign: 'center',
  },
  menuTextCol: {
    flex: 1,
  },
  menuText: {
    fontSize: 15,
    fontWeight: '500',
    color: '#CBD5E1',
  },
  menuTextActive: {
    color: COLORS.brandCyan,
    fontWeight: '600',
  },
  menuSubtext: {
    fontSize: 11,
    color: '#64748B',
    marginTop: 2,
  },
  menuChevron: {
    fontSize: 20,
    color: '#64748B',
  },
  divider: {
    height: 1,
    backgroundColor: 'rgba(255, 255, 255, 0.05)',
    marginVertical: 16,
  },
  footer: {
    paddingHorizontal: 20,
  },
  storageBox: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: 'rgba(255, 255, 255, 0.03)',
    borderRadius: RADIUS.md,
    padding: 12,
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.05)',
  },
  storageIcon: {
    fontSize: 20,
    marginRight: 12,
  },
  storageTitle: {
    fontSize: 11,
    color: '#94A3B8',
    fontWeight: '500',
  },
  storageValue: {
    fontSize: 11,
    color: '#F5FAFF',
    fontWeight: '700',
    marginTop: 2,
  },
  storageBar: {
    height: 3,
    backgroundColor: 'rgba(255, 255, 255, 0.1)',
    borderRadius: 2,
    marginTop: -8, // tuck under the box
    marginHorizontal: 12,
  },
  storageFill: {
    height: '100%',
    backgroundColor: COLORS.brandCyan,
    borderRadius: 2,
  },
  /* ---- Light Mode Overrides ---- */
  sidebarContainerLight: {
    backgroundColor: '#F8FAFC',
    borderRightColor: '#E2E8F0',
    shadowColor: '#000000',
  },
  brandTitleLight: {
    color: '#0F172A',
  },
  menuTextLight: {
    color: '#1E293B',
  },
  menuSubtextLight: {
    color: '#64748B',
  },
  menuChevronLight: {
    color: '#94A3B8',
  },
  /* ---- Segmented Control ---- */
  sectionLabelRow: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    marginBottom: 10,
  },
  sectionLabel: {
    fontSize: 11,
    fontWeight: '700',
    color: '#64748B',
    textTransform: 'uppercase',
    letterSpacing: 1,
    paddingLeft: 2,
  },
  sectionLabelLight: {
    color: '#94A3B8',
  },
  onlineOnlyBadge: {
    fontSize: 9,
    fontWeight: '700',
    color: COLORS.warning,
    backgroundColor: 'rgba(251, 191, 36, 0.12)',
    borderWidth: 1,
    borderColor: 'rgba(251, 191, 36, 0.3)',
    borderRadius: RADIUS.pill,
    paddingVertical: 2,
    paddingHorizontal: 8,
    overflow: 'hidden',
  },
  segmentBtnDisabled: {
    opacity: 0.4,
  },
  menuItemDisabled: {
    opacity: 0.4,
  },
  trafficToggleTrack: {
    width: 40,
    height: 22,
    borderRadius: 11,
    backgroundColor: 'rgba(255, 255, 255, 0.1)',
    padding: 2,
    justifyContent: 'center',
  },
  trafficToggleTrackOn: {
    backgroundColor: 'rgba(0, 217, 255, 0.35)',
  },
  trafficToggleThumb: {
    width: 18,
    height: 18,
    borderRadius: 9,
    backgroundColor: '#94A3B8',
  },
  trafficToggleThumbOn: {
    backgroundColor: COLORS.brandCyan,
    transform: [{ translateX: 18 }],
  },
  segmentedControl: {
    flexDirection: 'row',
    backgroundColor: 'rgba(255, 255, 255, 0.06)',
    borderRadius: 12,
    padding: 3,
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.08)',
  },
  segmentedControlLight: {
    backgroundColor: '#E2E8F0',
    borderColor: '#CBD5E1',
  },
  segmentBtn: {
    flex: 1,
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'center',
    paddingVertical: 10,
    borderRadius: 10,
    gap: 6,
  },
  segmentBtnActiveLight: {
    backgroundColor: '#FFFFFF',
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 1 },
    shadowOpacity: 0.1,
    shadowRadius: 3,
    elevation: 2,
  },
  segmentBtnActiveDark: {
    backgroundColor: 'rgba(0, 217, 255, 0.15)',
    borderWidth: 1,
    borderColor: 'rgba(0, 217, 255, 0.3)',
  },
  segmentIcon: {
    fontSize: 14,
  },
  segmentText: {
    fontSize: 13,
    fontWeight: '600',
    color: '#64748B',
  },
  segmentTextActiveLight: {
    color: '#0F172A',
    fontWeight: '700',
  },
  segmentTextActiveDark: {
    color: '#00D9FF',
    fontWeight: '700',
  },
});
