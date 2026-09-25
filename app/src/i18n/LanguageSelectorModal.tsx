import React from 'react';
import {
  Modal,
  StyleSheet,
  Text,
  TouchableOpacity,
  TouchableWithoutFeedback,
  View,
} from 'react-native';
import { useLanguage } from './LanguageContext';
import { SupportedLanguage } from './translations';

interface Props {
  visible: boolean;
  onClose: () => void;
  isDarkMode?: boolean;
}

export function LanguageSelectorModal({ visible, onClose, isDarkMode = false }: Props) {
  const { language, setLanguage, languages, t } = useLanguage();

  const handleSelect = (code: SupportedLanguage) => {
    setLanguage(code);
    onClose();
  };

  return (
    <Modal
      visible={visible}
      transparent
      animationType="fade"
      onRequestClose={onClose}
    >
      <TouchableWithoutFeedback onPress={onClose}>
        <View style={styles.backdrop}>
          <TouchableWithoutFeedback>
            <View style={[styles.sheetContainer, isDarkMode && styles.sheetContainerDark]}>
              <View style={[styles.headerRow, isDarkMode && styles.headerRowDark]}>
                <View>
                  <Text style={[styles.headerTitle, isDarkMode && styles.headerTitleDark]}>🌐 {t.selectLanguage}</Text>
                  <Text style={[styles.headerSubtitle, isDarkMode && styles.headerSubtitleDark]}>Regional Navigation Language</Text>
                </View>
                <TouchableOpacity
                  style={[styles.closeButton, isDarkMode && styles.closeButtonDark]}
                  onPress={onClose}
                  hitSlop={{ top: 10, bottom: 10, left: 10, right: 10 }}
                >
                  <Text style={[styles.closeButtonText, isDarkMode && styles.closeButtonTextDark]}>✕</Text>
                </TouchableOpacity>
              </View>

              <View style={styles.languageGrid}>
                {languages.map(item => {
                  const isSelected = item.code === language;
                  return (
                    <TouchableOpacity
                      key={item.code}
                      style={[
                        styles.langCard,
                        isDarkMode && styles.langCardDark,
                        isSelected && styles.langCardSelected,
                        isSelected && isDarkMode && styles.langCardSelectedDark,
                      ]}
                      onPress={() => handleSelect(item.code)}
                      activeOpacity={0.7}
                    >
                      <View style={styles.cardHeader}>
                        <Text style={styles.cardFlag}>{item.flag}</Text>
                        {isSelected && (
                          <View style={[styles.checkBadge, isDarkMode && styles.checkBadgeDark]}>
                            <Text style={[styles.checkBadgeText, isDarkMode && styles.checkBadgeTextDark]}>✓</Text>
                          </View>
                        )}
                      </View>
                      <Text
                        style={[
                          styles.langNativeText,
                          isDarkMode && styles.langNativeTextDark,
                          isSelected && styles.langNativeTextSelected,
                          isSelected && isDarkMode && styles.langNativeTextSelectedDark,
                        ]}
                      >
                        {item.nativeName}
                      </Text>
                      <Text
                        style={[
                          styles.langEnglishText,
                          isDarkMode && styles.langEnglishTextDark,
                          isSelected && styles.langEnglishTextSelected,
                          isSelected && isDarkMode && styles.langEnglishTextSelectedDark,
                        ]}
                      >
                        {item.name}
                      </Text>
                    </TouchableOpacity>
                  );
                })}
              </View>
            </View>
          </TouchableWithoutFeedback>
        </View>
      </TouchableWithoutFeedback>
    </Modal>
  );
}

const styles = StyleSheet.create({
  backdrop: {
    flex: 1,
    backgroundColor: 'rgba(15, 23, 42, 0.65)',
    justifyContent: 'flex-end',
  },
  sheetContainer: {
    backgroundColor: '#FFFFFF',
    borderTopLeftRadius: 24,
    borderTopRightRadius: 24,
    paddingHorizontal: 20,
    paddingTop: 20,
    paddingBottom: 36,
    shadowColor: '#000',
    shadowOffset: { width: 0, height: -4 },
    shadowOpacity: 0.2,
    shadowRadius: 12,
    elevation: 16,
  },
  headerRow: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    marginBottom: 20,
    paddingBottom: 12,
    borderBottomWidth: 1,
    borderBottomColor: '#F1F5F9',
  },
  headerTitle: {
    fontSize: 18,
    fontWeight: '800',
    color: '#0F172A',
  },
  headerSubtitle: {
    fontSize: 12,
    color: '#64748B',
    marginTop: 2,
    fontWeight: '500',
  },
  closeButton: {
    width: 34,
    height: 34,
    borderRadius: 17,
    backgroundColor: '#F1F5F9',
    justifyContent: 'center',
    alignItems: 'center',
  },
  closeButtonText: {
    fontSize: 16,
    fontWeight: '700',
    color: '#475569',
  },
  languageGrid: {
    flexDirection: 'row',
    flexWrap: 'wrap',
    justifyContent: 'space-between',
  },
  langCard: {
    width: '31%',
    backgroundColor: '#F8FAFC',
    borderRadius: 14,
    padding: 12,
    marginBottom: 12,
    borderWidth: 1.5,
    borderColor: '#E2E8F0',
    alignItems: 'center',
  },
  langCardSelected: {
    backgroundColor: '#EFF6FF',
    borderColor: '#2563EB',
    shadowColor: '#2563EB',
    shadowOffset: { width: 0, height: 2 },
    shadowOpacity: 0.15,
    shadowRadius: 6,
    elevation: 3,
  },
  cardHeader: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    width: '100%',
    marginBottom: 4,
  },
  cardFlag: {
    fontSize: 14,
  },
  checkBadge: {
    width: 18,
    height: 18,
    borderRadius: 9,
    backgroundColor: '#2563EB',
    justifyContent: 'center',
    alignItems: 'center',
  },
  checkBadgeText: {
    color: '#FFFFFF',
    fontSize: 11,
    fontWeight: '800',
    lineHeight: 13,
  },
  langNativeText: {
    fontSize: 16,
    fontWeight: '700',
    color: '#1E293B',
    marginTop: 4,
    textAlign: 'center',
  },
  langNativeTextSelected: {
    color: '#1D4ED8',
    fontWeight: '800',
  },
  langEnglishText: {
    fontSize: 11,
    color: '#64748B',
    marginTop: 2,
    fontWeight: '500',
    textAlign: 'center',
  },
  langEnglishTextSelected: {
    color: '#2563EB',
    fontWeight: '600',
  },
  /* Dark Mode Overrides */
  sheetContainerDark: {
    backgroundColor: '#111C2B',
  },
  headerRowDark: {
    borderBottomColor: 'rgba(255,255,255,0.08)',
  },
  headerTitleDark: {
    color: '#F5FAFF',
  },
  headerSubtitleDark: {
    color: '#8B9BB4',
  },
  closeButtonDark: {
    backgroundColor: 'rgba(255,255,255,0.1)',
  },
  closeButtonTextDark: {
    color: '#F5FAFF',
  },
  langCardDark: {
    backgroundColor: 'rgba(15, 23, 42, 0.45)',
    borderColor: 'rgba(255,255,255,0.08)',
  },
  langCardSelectedDark: {
    backgroundColor: 'rgba(0, 217, 255, 0.15)',
    borderColor: '#00D9FF',
    shadowColor: '#00D9FF',
  },
  checkBadgeDark: {
    backgroundColor: '#00D9FF',
  },
  checkBadgeTextDark: {
    color: '#000000',
  },
  langNativeTextDark: {
    color: '#F5FAFF',
  },
  langNativeTextSelectedDark: {
    color: '#00D9FF',
  },
  langEnglishTextDark: {
    color: '#8B9BB4',
  },
  langEnglishTextSelectedDark: {
    color: '#00D9FF',
  },
});
