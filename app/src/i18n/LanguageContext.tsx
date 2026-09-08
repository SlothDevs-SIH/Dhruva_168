import React, { createContext, useContext, useState } from 'react';
import {
  SupportedLanguage,
  SUPPORTED_LANGUAGES,
  LanguageMeta,
  TRANSLATIONS,
  TranslationStrings,
} from './translations';

interface LanguageContextType {
  language: SupportedLanguage;
  setLanguage: (lang: SupportedLanguage) => void;
  t: TranslationStrings;
  cardinalDirection: (deg: number | null) => string;
  languages: LanguageMeta[];
}

const LanguageContext = createContext<LanguageContextType | undefined>(undefined);

export function LanguageProvider({ children }: { children: React.ReactNode }) {
  const [language, setLanguage] = useState<SupportedLanguage>('en');

  const t = TRANSLATIONS[language] || TRANSLATIONS.en;

  const cardinalDirection = (deg: number | null): string => {
    if (deg == null) return '—';
    // `((x % n) + n) % n`, not plain `x % n` — JS's `%` preserves the
    // dividend's sign, so a negative deg would otherwise produce a negative
    // index here.
    const index = (((Math.round(deg / 45) % 8) + 8) % 8);
    return t.cardinals[index] ?? '—';
  };

  return (
    <LanguageContext.Provider
      value={{
        language,
        setLanguage,
        t,
        cardinalDirection,
        languages: SUPPORTED_LANGUAGES,
      }}
    >
      {children}
    </LanguageContext.Provider>
  );
}

export function useLanguage(): LanguageContextType {
  const context = useContext(LanguageContext);
  if (!context) {
    throw new Error('useLanguage must be used within a LanguageProvider');
  }
  return context;
}
