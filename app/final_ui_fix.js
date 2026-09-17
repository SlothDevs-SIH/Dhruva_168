const fs = require('fs');

const appPath = 'App.tsx';
let appCode = fs.readFileSync(appPath, 'utf8');

// 1. Remove right side buttons EXCEPT recenter
appCode = appCode.replace(/<TouchableOpacity style=\{styles\.mapControlBtn\} onPress=\{\(\) => \{ \/\* Compass.*?\n\s*<\/TouchableOpacity>\s*<TouchableOpacity style=\{styles\.mapControlBtn\} onPress=\{\(\) => \{ \/\* 3D.*?\n\s*<\/TouchableOpacity>\s*<TouchableOpacity style=\{styles\.mapControlBtn\} onPress=\{\(\) => \{ \/\* Layers.*?\n\s*<\/TouchableOpacity>\s*<TouchableOpacity style=\{styles\.mapControlBtn\} onPress=\{\(\) => \{ \/\* Zoom In.*?\n\s*<\/TouchableOpacity>\s*<TouchableOpacity style=\{styles\.mapControlBtn\} onPress=\{\(\) => \{ \/\* Zoom Out.*?\n\s*<\/TouchableOpacity>\s*/s, '');

// 2. Replace Location Badge with GoogleMapsSearchBar
appCode = appCode.replace(/<GlassPanel style=\{styles\.locationBadge\}>[\s\S]*?<\/GlassPanel>/, '<GoogleMapsSearchBar onSearch={handleSearch} destinationName={activeRoute?.destination.name} />');

// 3. Make dark mode overlay darker
appCode = appCode.replace(/backgroundColor: 'rgba\\(0, 0, 0, 0\.4\\)'/, \"backgroundColor: 'rgba(2, 6, 23, 0.75)'\");

fs.writeFileSync(appPath, appCode);
console.log('App.tsx updated.');

const sidebarPath = 'src/components/Sidebar.tsx';
let sidebarCode = fs.readFileSync(sidebarPath, 'utf8');

// Remove extra menu items, leave only Language and Dark Mode
sidebarCode = sidebarCode.replace(/<TouchableOpacity style=\{\\[styles\.menuItem, styles\.menuItemActive\\]\}>[\\s\\S]*?<View style=\{styles\.divider\} \/>/s, '');

// Remove storage footer
sidebarCode = sidebarCode.replace(/<View style=\{styles\.footer\}>[\\s\\S]*?<\\/Animated\\.View>/s, '</Animated.View>');

fs.writeFileSync(sidebarPath, sidebarCode);
console.log('Sidebar.tsx updated.');
