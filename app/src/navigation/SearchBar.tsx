import React, { useState, useEffect, useRef } from 'react';
import {
  View,
  Text,
  TextInput,
  TouchableOpacity,
  StyleSheet,
  FlatList,
  Modal,
  Keyboard,
} from 'react-native';
import { Destination, searchDestinations } from './routing';
import { BlurView } from '@react-native-community/blur';
import { TranslationStrings } from '../i18n/translations';
import { useTheme } from '../theme/ThemeContext';

interface SearchBarProps {
  isGpsOff: boolean;
  onSelectDestination: (dest: Destination) => void;
  userLat?: number;
  userLon?: number;
  t: TranslationStrings;
  onMenuPress: () => void;
}

export const GoogleMapsSearchBar: React.FC<SearchBarProps> = ({
  isGpsOff,
  onSelectDestination,
  userLat,
  userLon,
  t,
  onMenuPress,
}) => {
  const { colors, isDarkMode } = useTheme();
  const [isOpen, setIsOpen] = useState(false);
  const [query, setQuery] = useState('');
  const [results, setResults] = useState<Destination[]>([]);
  const [loading, setLoading] = useState(false);

  // Real bug (2026-09-08, live report): userLat/userLon are the live fused
  // GPS position, which changes on essentially every fusion tick (~10Hz)
  // while tracking. Having them in the debounce effect's dependency array
  // below meant the effect tore down and restarted every ~100ms — the
  // 300ms debounce timer never survived long enough to fire, and worse,
  // the (up to several seconds) nearby-places fetch never survived long
  // enough to complete before being cancelled and restarted, forever. That
  // showed up as "Searching…" that never updates. A typed query against
  // Nominatim (usually a ~1s response) could occasionally win the race
  // against a restart and appear to "work", which is why the empty-query
  // nearby-places case broke far more visibly than typing did. Track the
  // latest position in a ref instead, read only when the debounced fetch
  // actually fires, so position updates don't affect this effect's
  // lifecycle at all.
  const userLocationRef = useRef({ lat: userLat, lon: userLon });
  useEffect(() => {
    userLocationRef.current = { lat: userLat, lon: userLon };
  }, [userLat, userLon]);

  useEffect(() => {
    if (!isOpen) return;

    // Guards against a stale response landing after a fresher one: clearing
    // the debounce timer only protects against a query that hasn't fired
    // its request yet, not one that's already in flight when a later
    // keystroke starts a second, faster-resolving request.
    let cancelled = false;
    // Set immediately, not inside the debounce timeout below: without a
    // query yet (results now come from a real nearby-places lookup, not an
    // instant hardcoded list) there'd otherwise be a ~300ms flash of "No
    // destinations found" before the fetch even starts.
    setLoading(true);

    const timer = setTimeout(async () => {
      const { lat, lon } = userLocationRef.current;
      const res = await searchDestinations(query, lat, lon);
      if (!cancelled) {
        setResults(res);
        setLoading(false);
      }
    }, 300);

    return () => {
      cancelled = true;
      clearTimeout(timer);
    };
  }, [query, isOpen]);

  const handleSelect = (dest: Destination) => {
    Keyboard.dismiss();
    setIsOpen(false);
    setQuery('');
    onSelectDestination(dest);
  };

  const dynamicStyles = {
    barWrapper: {
      backgroundColor: 'rgba(255, 255, 255, 0.1)', // Literal glass transparent base
      borderColor: colors.glassBorder,
      borderWidth: 1,
      overflow: 'hidden' as 'hidden', // Contain the blur view
    },
    barDisabled: {
      backgroundColor: colors.surfaceMuted,
      borderColor: colors.border,
      opacity: 0.9,
    },
    placeholderText: {
      color: colors.ink,
    },
    modalOverlay: {
      backgroundColor: 'rgba(0,0,0,0.6)',
    },
    modalCard: {
      backgroundColor: colors.surface,
    },
    modalInputRow: {
      borderBottomColor: colors.border,
    },
    backArrow: {
      color: colors.ink,
    },
    modalTextInput: {
      color: colors.ink,
    },
    resultItem: {
      borderBottomColor: colors.border,
    },
    pinCircle: {
      backgroundColor: colors.surfaceMuted,
    },
    resultName: {
      color: colors.ink,
    },
    resultAddress: {
      color: colors.slate,
    },
    emptyText: {
      color: colors.slateSoft,
    },
  };

  return (
    <View style={styles.container}>
      {/* Google Maps Style Floating Search Bar */}
      <View style={styles.row}>
        {/* Hamburger Menu Icon */}
        <TouchableOpacity
          onPress={onMenuPress}
          style={styles.menuIconSlot}
          hitSlop={{ top: 10, bottom: 10, left: 10, right: 10 }}
        >
          <Text style={[styles.menuIcon, { color: colors.ink }]}>☰</Text>
        </TouchableOpacity>

        <TouchableOpacity
          style={[
            styles.barWrapper,
            dynamicStyles.barWrapper,
            isGpsOff && dynamicStyles.barDisabled,
          ]}
          activeOpacity={isGpsOff ? 1 : 0.85}
          onPress={() => {
            if (!isGpsOff) {
              setIsOpen(true);
            }
          }}
        >
          <BlurView
            style={StyleSheet.absoluteFill}
            blurType={isDarkMode ? 'dark' : 'light'}
            blurAmount={15}
            reducedTransparencyFallbackColor={colors.glassBg}
          />
          <View style={styles.searchIconSlot}>
            <Text style={styles.searchIcon}>{isGpsOff ? '🔒' : '🔍'}</Text>
          </View>

          <View style={styles.inputPreview}>
            <Text
              style={[
                styles.placeholderText,
                dynamicStyles.placeholderText,
                isGpsOff && styles.placeholderDisabled,
              ]}
              numberOfLines={1}
            >
              {isGpsOff
                ? t.searchDisabledOffline || 'Search disabled (GPS off)'
                : t.searchDestination || 'Search destination…'}
            </Text>
          </View>
        </TouchableOpacity>
      </View>

      {/* Search & Suggestions Modal */}
      <Modal
        visible={isOpen && !isGpsOff}
        animationType="fade"
        transparent
        onRequestClose={() => setIsOpen(false)}
      >
        <View style={[styles.modalOverlay, dynamicStyles.modalOverlay]}>
          <View style={[styles.modalCard, dynamicStyles.modalCard]}>
            {/* Modal Search Input Header */}
            <View style={[styles.modalInputRow, dynamicStyles.modalInputRow]}>
              <TouchableOpacity
                onPress={() => {
                  Keyboard.dismiss();
                  setIsOpen(false);
                }}
                hitSlop={{ top: 10, bottom: 10, left: 10, right: 10 }}
              >
                <Text style={[styles.backArrow, dynamicStyles.backArrow]}>←</Text>
              </TouchableOpacity>

              <TextInput
                style={[styles.modalTextInput, dynamicStyles.modalTextInput]}
                placeholder={t.searchDestination || 'Search destination…'}
                placeholderTextColor={colors.slateFaint}
                value={query}
                onChangeText={setQuery}
                autoFocus
                returnKeyType="search"
              />

              {query.length > 0 && (
                <TouchableOpacity
                  onPress={() => setQuery('')}
                  hitSlop={{ top: 10, bottom: 10, left: 10, right: 10 }}
                >
                  <Text style={styles.clearIcon}>✕</Text>
                </TouchableOpacity>
              )}
            </View>

            {/* Results List */}
            <FlatList
              data={results}
              keyExtractor={item => item.id}
              keyboardShouldPersistTaps="handled"
              ListHeaderComponent={
                query.trim().length === 0 && results.length > 0 ? (
                  <Text style={styles.resultsSectionHeader}>{t.nearbyPlaces || 'Nearby Places'}</Text>
                ) : undefined
              }
              renderItem={({ item }) => (
                <TouchableOpacity
                  style={[styles.resultItem, dynamicStyles.resultItem]}
                  onPress={() => handleSelect(item)}
                  activeOpacity={0.7}
                >
                  <View style={[styles.pinCircle, dynamicStyles.pinCircle]}>
                    <Text style={styles.pinIcon}>📍</Text>
                  </View>
                  <View style={styles.resultTextCol}>
                    <Text style={[styles.resultName, dynamicStyles.resultName]} numberOfLines={1}>
                      {item.name}
                    </Text>
                    <Text style={[styles.resultAddress, dynamicStyles.resultAddress]} numberOfLines={1}>
                      {item.address}
                    </Text>
                  </View>
                </TouchableOpacity>
              )}
              ListEmptyComponent={
                <View style={styles.emptyBox}>
                  <Text style={[styles.emptyText, dynamicStyles.emptyText]}>
                    {loading
                      ? (t.searching || 'Searching…')
                      : (t.noDestinationsFound || 'No destinations found')}
                  </Text>
                </View>
              }
            />
          </View>
        </View>
      </Modal>
    </View>
  );
};

const styles = StyleSheet.create({
  container: {
    width: '100%',
    paddingHorizontal: 12,
    marginBottom: 8,
  },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
  },
  menuIconSlot: {
    marginRight: 12,
    padding: 8,
    borderRadius: 8,
    backgroundColor: 'rgba(128,128,128,0.1)',
  },
  menuIcon: {
    fontSize: 22,
    fontWeight: 'bold',
  },
  barWrapper: {
    flex: 1,
    flexDirection: 'row',
    alignItems: 'center',
    borderRadius: 24,
    height: 48,
    paddingHorizontal: 14,
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 3 },
    shadowOpacity: 0.18,
    shadowRadius: 6,
    elevation: 6,
  },
  barDisabled: {},
  searchIconSlot: {
    marginRight: 10,
  },
  searchIcon: {
    fontSize: 16,
  },
  inputPreview: {
    flex: 1,
    justifyContent: 'center',
  },
  placeholderText: {
    fontSize: 14,
    fontWeight: '500',
    color: '#334155',
  },
  placeholderDisabled: {
    color: '#64748B',
    fontStyle: 'italic',
    fontSize: 13,
  },
  /* Modal Styles */
  modalOverlay: {
    flex: 1,
    backgroundColor: 'rgba(15, 23, 42, 0.45)',
    paddingTop: 50,
    paddingHorizontal: 12,
  },
  modalCard: {
    backgroundColor: '#FFFFFF',
    borderRadius: 18,
    maxHeight: '80%',
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 6 },
    shadowOpacity: 0.25,
    shadowRadius: 12,
    elevation: 12,
    overflow: 'hidden',
  },
  modalInputRow: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingVertical: 12,
    borderBottomWidth: 1,
    borderBottomColor: '#F1F5F9',
  },
  backArrow: {
    fontSize: 20,
    color: '#334155',
    marginRight: 12,
    fontWeight: 'bold',
  },
  modalTextInput: {
    flex: 1,
    fontSize: 15,
    color: '#0F172A',
    paddingVertical: 4,
  },
  clearIcon: {
    fontSize: 16,
    color: '#94A3B8',
    paddingHorizontal: 4,
  },
  resultItem: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingVertical: 12,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: '#F1F5F9',
  },
  pinCircle: {
    width: 36,
    height: 36,
    borderRadius: 18,
    backgroundColor: '#EFF6FF',
    justifyContent: 'center',
    alignItems: 'center',
    marginRight: 12,
  },
  pinIcon: {
    fontSize: 16,
  },
  resultTextCol: {
    flex: 1,
  },
  resultName: {
    fontSize: 14,
    fontWeight: '600',
    color: '#1E293B',
    marginBottom: 2,
  },
  resultAddress: {
    fontSize: 12,
    color: '#64748B',
  },
  resultsSectionHeader: {
    fontSize: 11,
    fontWeight: '700',
    color: '#94A3B8',
    textTransform: 'uppercase',
    letterSpacing: 0.5,
    paddingHorizontal: 16,
    paddingTop: 12,
    paddingBottom: 6,
  },
  emptyBox: {
    padding: 24,
    alignItems: 'center',
  },
  emptyText: {
    fontSize: 13,
    color: '#94A3B8',
  },
});
