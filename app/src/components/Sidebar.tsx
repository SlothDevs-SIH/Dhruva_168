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

interface SidebarProps {
  isVisible: boolean;
  onClose: () => void;
  isDarkMode: boolean;
  onToggleDarkMode: () => void;
  onOpenLanguage: () => void;
  currentLangCode: string;
  t: TranslationStrings;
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
  sectionLabel: {
    fontSize: 11,
    fontWeight: '700',
    color: '#64748B',
    textTransform: 'uppercase',
    letterSpacing: 1,
    marginBottom: 10,
    paddingLeft: 2,
  },
  sectionLabelLight: {
    color: '#94A3B8',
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
