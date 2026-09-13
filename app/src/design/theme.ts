export const COLORS = {
  // Background Colors
  backgroundPrimary: '#080D16',
  backgroundSecondary: '#0D1522',
  surface: '#111C2B',
  surfaceElevated: '#18263A',

  // Brand Colors
  brandCyan: '#00D9FF',
  brandCyanSecondary: '#22E3FF',
  brandCyanGlow: 'rgba(0, 217, 255, 0.18)',

  // Text Colors
  textPrimary: '#F5FAFF',
  textSecondary: '#8B9BB4',
  textMuted: '#5E718A',

  // Borders
  borderDefault: 'rgba(255, 255, 255, 0.08)',
  borderActive: 'rgba(0, 217, 255, 0.35)',

  // Glass Surfaces
  glassPrimary: 'rgba(17, 24, 39, 0.65)',
  glassSecondary: 'rgba(15, 23, 42, 0.55)',
  glassElevated: 'rgba(30, 41, 59, 0.70)',

  // Status Colors
  success: '#34D399',
  warning: '#FBBF24',
  danger: '#F87171',
  aiAccent: '#A78BFA',
};

export const RADIUS = {
  sm: 8,
  md: 12,
  lg: 16,
  xl: 24,
  pill: 999,
  full: 9999,
};

export const SPACING = {
  xs: 4,
  sm: 8,
  md: 16,
  lg: 24,
  xl: 32,
  xxl: 48,
};

// Reusable glassmorphism styles
export const GLASS_STYLES = {
  panel: {
    backgroundColor: COLORS.glassPrimary,
    borderColor: COLORS.borderDefault,
    borderWidth: 1,
    borderRadius: RADIUS.lg,
    // Add subtle shadow for depth
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 4 },
    shadowOpacity: 0.3,
    shadowRadius: 8,
    elevation: 5,
  },
  activePanel: {
    backgroundColor: COLORS.glassElevated,
    borderColor: COLORS.borderActive,
    borderWidth: 1,
    borderRadius: RADIUS.lg,
    shadowColor: COLORS.brandCyan,
    shadowOffset: { width: 0, height: 0 },
    shadowOpacity: 0.2,
    shadowRadius: 10,
    elevation: 8,
  }
};
