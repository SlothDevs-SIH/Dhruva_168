import React, { createContext, useContext, useState, useEffect, ReactNode } from 'react';
import { useColorScheme } from 'react-native';

export type MapViewMode = 'default' | 'satellite' | 'terrain';

export interface ThemeColors {
  accent: string;
  accentDeep: string;
  accentSoft: string;
  ink: string;
  inkSoft: string;
  slate: string;
  slateSoft: string;
  slateFaint: string;
  border: string;
  surface: string;
  surfaceMuted: string;
  canvas: string;
  success: string;
  warn: string;
  danger: string;
  hudBg: string;
  // Glassmorphism additions
  glassBg: string;
  glassBorder: string;
}

interface ThemeContextProps {
  isDarkMode: boolean;
  toggleTheme: () => void;
  colors: ThemeColors;
  mapViewMode: MapViewMode;
  setMapViewMode: (mode: MapViewMode) => void;
}

const lightColors: ThemeColors = {
  accent: '#1976D2',
  accentDeep: '#0F5FB8',
  accentSoft: 'rgba(25, 118, 210, 0.14)',
  ink: '#0F172A',
  inkSoft: '#1E293B',
  slate: '#475569',
  slateSoft: '#64748B',
  slateFaint: '#94A3B8',
  border: '#E2E8F0',
  surface: '#FFFFFF',
  surfaceMuted: '#F1F5F9',
  canvas: '#E8EAED',
  success: '#22A559',
  warn: '#F59E0B',
  danger: '#DC2626',
  hudBg: 'rgba(12, 18, 32, 0.94)',
  glassBg: 'rgba(255, 255, 255, 0.85)',
  glassBorder: 'rgba(255, 255, 255, 0.5)',
};

const darkColors: ThemeColors = {
  accent: '#C084FC', // Lighter purple accent for buttons
  accentDeep: '#A855F7',
  accentSoft: 'rgba(192, 132, 252, 0.14)',
  ink: '#F8FAFC',
  inkSoft: '#E2E8F0',
  slate: '#94A3B8',
  slateSoft: '#64748B',
  slateFaint: '#475569',
  border: '#334155',
  surface: '#1E293B', // Dark Grey surface
  surfaceMuted: '#0F172A', // Black/darker grey surface muted
  canvas: '#0B0F19', // Deep dark for canvas
  success: '#22C55E', // Green
  warn: '#F59E0B',
  danger: '#EF4444',
  hudBg: 'rgba(15, 23, 42, 0.94)',
  glassBg: 'rgba(30, 41, 59, 0.85)',
  glassBorder: 'rgba(148, 163, 184, 0.15)',
};

const ThemeContext = createContext<ThemeContextProps | undefined>(undefined);

export const ThemeProvider = ({ children }: { children: ReactNode }) => {
  const systemColorScheme = useColorScheme();
  const [isDarkMode, setIsDarkMode] = useState<boolean>(systemColorScheme === 'dark');
  const [mapViewMode, setMapViewMode] = useState<MapViewMode>('default');

  useEffect(() => {
    setIsDarkMode(systemColorScheme === 'dark');
  }, [systemColorScheme]);

  const toggleTheme = () => setIsDarkMode(prev => !prev);
  const colors = isDarkMode ? darkColors : lightColors;

  return (
    <ThemeContext.Provider value={{ isDarkMode, toggleTheme, colors, mapViewMode, setMapViewMode }}>
      {children}
    </ThemeContext.Provider>
  );
};

export const useTheme = () => {
  const context = useContext(ThemeContext);
  if (!context) {
    throw new Error('useTheme must be used within a ThemeProvider');
  }
  return context;
};
