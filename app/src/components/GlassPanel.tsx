import React from 'react';
import { View, ViewProps } from 'react-native';
import { GLASS_STYLES } from '../design/theme';

interface GlassPanelProps extends ViewProps {
  active?: boolean;
}

export const GlassPanel: React.FC<GlassPanelProps> = ({ 
  active = false, 
  style, 
  children, 
  ...props 
}) => {
  return (
    <View 
      style={[
        active ? GLASS_STYLES.activePanel : GLASS_STYLES.panel, 
        style
      ]} 
      {...props}
    >
      {children}
    </View>
  );
};
