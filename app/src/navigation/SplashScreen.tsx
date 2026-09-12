import React, { useEffect, useRef } from 'react';
import { View, StyleSheet, Animated, Dimensions, Text } from 'react-native';
import { useTheme } from '../theme/ThemeContext';

interface SplashScreenProps {
  onFinish: () => void;
}

const { width, height } = Dimensions.get('window');

export const SplashScreen: React.FC<SplashScreenProps> = ({ onFinish }) => {
  const { colors } = useTheme();
  
  const opacityAnim = useRef(new Animated.Value(0)).current;
  const scaleAnim = useRef(new Animated.Value(0.9)).current;
  const logoYAnim = useRef(new Animated.Value(20)).current;

  useEffect(() => {
    // 1. Fade in and scale up slightly
    Animated.parallel([
      Animated.timing(opacityAnim, {
        toValue: 1,
        duration: 800,
        useNativeDriver: true,
      }),
      Animated.spring(scaleAnim, {
        toValue: 1,
        tension: 20,
        friction: 7,
        useNativeDriver: true,
      }),
      Animated.timing(logoYAnim, {
        toValue: 0,
        duration: 800,
        useNativeDriver: true,
      }),
    ]).start(() => {
      // 2. Wait for a moment to show the logo
      setTimeout(() => {
        // 3. Fade out the splash screen
        Animated.timing(opacityAnim, {
          toValue: 0,
          duration: 500,
          useNativeDriver: true,
        }).start(() => {
          onFinish();
        });
      }, 2000);
    });
  }, [opacityAnim, scaleAnim, logoYAnim, onFinish]);

  return (
    <Animated.View
      style={[
        styles.container,
        {
          backgroundColor: colors.canvas,
          opacity: opacityAnim,
        },
      ]}
    >
      {/* Decorative background blur effect (Glassmorphism inspired) */}
      <View style={[styles.glowOrb, { backgroundColor: colors.accentSoft, top: '20%', left: '10%' }]} />
      <View style={[styles.glowOrb, { backgroundColor: 'rgba(34, 197, 94, 0.1)', bottom: '20%', right: '10%' }]} />

      <Animated.View
        style={[
          styles.content,
          {
            transform: [
              { scale: scaleAnim },
              { translateY: logoYAnim }
            ],
          },
        ]}
      >
        <Animated.Image
          source={require('../../assets/dhruva_logo.jpg')}
          style={styles.logo}
          resizeMode="cover"
        />
        <Text style={[styles.title, { color: colors.ink }]}>Dhruva</Text>
        <Text style={[styles.subtitle, { color: colors.slate }]}>Advanced Navigation System</Text>
      </Animated.View>
    </Animated.View>
  );
};

const styles = StyleSheet.create({
  container: {
    position: 'absolute',
    width: width,
    height: height,
    zIndex: 9999,
    justifyContent: 'center',
    alignItems: 'center',
  },
  content: {
    alignItems: 'center',
    justifyContent: 'center',
    padding: 30,
    borderRadius: 30,
    // Soft glass effect container
    backgroundColor: 'rgba(255, 255, 255, 0.05)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.1)',
    shadowColor: '#000',
    shadowOffset: { width: 0, height: 10 },
    shadowOpacity: 0.15,
    shadowRadius: 20,
    elevation: 5,
  },
  logo: {
    width: 140,
    height: 140,
    borderRadius: 28,
    marginBottom: 20,
  },
  title: {
    fontSize: 34,
    fontWeight: '800',
    letterSpacing: 0.5,
    marginBottom: 4,
  },
  subtitle: {
    fontSize: 14,
    fontWeight: '500',
    letterSpacing: 2,
    textTransform: 'uppercase',
  },
  glowOrb: {
    position: 'absolute',
    width: 200,
    height: 200,
    borderRadius: 100,
  },
});
