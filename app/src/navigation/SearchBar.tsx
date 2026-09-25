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
import { TranslationStrings } from '../i18n/translations';

interface SearchBarProps {
  isGpsOff: boolean;
  onSelectDestination: (dest: Destination) => void;
  userLat?: number;
  userLon?: number;
  t: TranslationStrings;
  isDarkMode?: boolean;
}

export const GoogleMapsSearchBar: React.FC<SearchBarProps> = ({
  isGpsOff,
  onSelectDestination,
  userLat,
  userLon,
  t,
  isDarkMode = true,
}) => {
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

  return (
    <View style={styles.container}>
      {/* Google Maps Style Floating Search Bar */}
      <TouchableOpacity
        style={[
          styles.barWrapper,
          !isDarkMode && styles.barWrapperLight,
          isGpsOff && styles.barDisabled,
          isGpsOff && !isDarkMode && styles.barDisabledLight,
        ]}
        activeOpacity={isGpsOff ? 1 : 0.85}
        onPress={() => {
          if (!isGpsOff) {
            setIsOpen(true);
          }
        }}
      >
        <View style={styles.searchIconSlot}>
          <Text style={styles.searchIcon}>{isGpsOff ? '🔒' : '🔍'}</Text>
        </View>

        <View style={styles.inputPreview}>
          <Text
            style={[
              styles.placeholderText,
              !isDarkMode && styles.placeholderTextLight,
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

      {/* Search & Suggestions Modal */}
      <Modal
        visible={isOpen && !isGpsOff}
        animationType="fade"
        transparent
        onRequestClose={() => setIsOpen(false)}
      >
        <View style={styles.modalOverlay}>
          <View style={[styles.modalCard, !isDarkMode && styles.modalCardLight]}>
            {/* Modal Search Input Header */}
            <View style={[styles.modalInputRow, !isDarkMode && styles.modalInputRowLight]}>
              <TouchableOpacity
                onPress={() => {
                  Keyboard.dismiss();
                  setIsOpen(false);
                }}
                hitSlop={{ top: 10, bottom: 10, left: 10, right: 10 }}
              >
                <Text style={[styles.backArrow, !isDarkMode && styles.backArrowLight]}>←</Text>
              </TouchableOpacity>

              <TextInput
                style={[styles.modalTextInput, !isDarkMode && styles.modalTextInputLight]}
                placeholder={t.searchDestination || 'Search destination…'}
                placeholderTextColor={!isDarkMode ? "#64748B" : "#94A3B8"}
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
                  <Text style={[styles.clearIcon, !isDarkMode && styles.clearIconLight]}>✕</Text>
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
                  <Text style={[styles.resultsSectionHeader, !isDarkMode && styles.resultsSectionHeaderLight]}>{t.nearbyPlaces || 'Nearby Places'}</Text>
                ) : undefined
              }
              renderItem={({ item }) => (
                <TouchableOpacity
                  style={[styles.resultItem, !isDarkMode && styles.resultItemLight]}
                  onPress={() => handleSelect(item)}
                  activeOpacity={0.7}
                >
                  <View style={[styles.pinCircle, !isDarkMode && styles.pinCircleLight]}>
                    <Text style={styles.pinIcon}>📍</Text>
                  </View>
                  <View style={styles.resultTextCol}>
                    <Text style={[styles.resultName, !isDarkMode && styles.resultNameLight]} numberOfLines={1}>
                      {item.name}
                    </Text>
                    <Text style={[styles.resultAddress, !isDarkMode && styles.resultAddressLight]} numberOfLines={1}>
                      {item.address}
                    </Text>
                  </View>
                </TouchableOpacity>
              )}
              ListEmptyComponent={
                <View style={styles.emptyBox}>
                  <Text style={[styles.emptyText, !isDarkMode && styles.emptyTextLight]}>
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
  barWrapper: {
    flexDirection: 'row',
    alignItems: 'center',
    backgroundColor: 'rgba(17, 24, 39, 0.65)',
    borderRadius: 24,
    height: 48,
    paddingHorizontal: 14,
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.08)',
  },
  barDisabled: {
    backgroundColor: 'rgba(15, 23, 42, 0.45)',
    borderColor: 'rgba(255, 255, 255, 0.04)',
    opacity: 0.9,
  },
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
    color: '#F5FAFF',
  },
  placeholderDisabled: {
    color: '#5E718A',
    fontStyle: 'italic',
    fontSize: 13,
  },
  /* Modal Styles */
  modalOverlay: {
    flex: 1,
    backgroundColor: 'rgba(8, 13, 22, 0.85)',
    paddingTop: 50,
    paddingHorizontal: 12,
  },
  modalCard: {
    backgroundColor: '#111C2B',
    borderRadius: 18,
    maxHeight: '80%',
    borderWidth: 1,
    borderColor: 'rgba(0, 217, 255, 0.35)',
    overflow: 'hidden',
  },
  modalInputRow: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingVertical: 12,
    borderBottomWidth: 1,
    borderBottomColor: 'rgba(255, 255, 255, 0.08)',
  },
  backArrow: {
    fontSize: 20,
    color: '#00D9FF',
    marginRight: 12,
    fontWeight: 'bold',
  },
  modalTextInput: {
    flex: 1,
    fontSize: 15,
    color: '#F5FAFF',
    paddingVertical: 4,
  },
  clearIcon: {
    fontSize: 16,
    color: '#8B9BB4',
    paddingHorizontal: 4,
  },
  resultItem: {
    flexDirection: 'row',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingVertical: 12,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: 'rgba(255, 255, 255, 0.08)',
  },
  pinCircle: {
    width: 36,
    height: 36,
    borderRadius: 18,
    backgroundColor: 'rgba(0, 217, 255, 0.18)',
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
    color: '#F5FAFF',
    marginBottom: 2,
  },
  resultAddress: {
    fontSize: 12,
    color: '#8B9BB4',
  },
  resultsSectionHeader: {
    fontSize: 11,
    fontWeight: '700',
    color: '#00D9FF',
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
    color: '#8B9BB4',
  },
  /* Light Mode Overrides */
  barWrapperLight: {
    backgroundColor: 'rgba(255, 255, 255, 0.92)',
    borderColor: '#E2E8F0',
  },
  barDisabledLight: {
    backgroundColor: 'rgba(241, 245, 249, 0.9)',
    borderColor: '#CBD5E1',
  },
  placeholderTextLight: {
    color: '#475569',
  },
  modalCardLight: {
    backgroundColor: '#FFFFFF',
    borderColor: '#E2E8F0',
  },
  modalInputRowLight: {
    borderBottomColor: '#E2E8F0',
  },
  backArrowLight: {
    color: '#0F172A',
  },
  modalTextInputLight: {
    color: '#0F172A',
  },
  clearIconLight: {
    color: '#64748B',
  },
  resultItemLight: {
    borderBottomColor: '#F1F5F9',
  },
  pinCircleLight: {
    backgroundColor: '#EFF6FF',
  },
  resultNameLight: {
    color: '#0F172A',
  },
  resultAddressLight: {
    color: '#64748B',
  },
  resultsSectionHeaderLight: {
    color: '#2563EB',
  },
  emptyTextLight: {
    color: '#64748B',
  },
});
