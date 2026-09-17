const fs = require('fs');

let content = fs.readFileSync('App.tsx', 'utf8');

const newStyles = `
  offlineButton: {
    backgroundColor: 'rgba(17, 24, 39, 0.85)',
    borderWidth: 1,
    borderColor: 'rgba(255, 255, 255, 0.08)',
    borderRadius: 24,
    paddingVertical: 12,
    paddingHorizontal: 16,
    alignItems: 'center',
    overflow: 'hidden',
  },
  offlineButtonComplete: {
    borderColor: '#34D399',
    backgroundColor: 'rgba(52, 211, 153, 0.1)',
  },
  offlineButtonError: {
    borderColor: '#F87171',
    backgroundColor: 'rgba(248, 113, 113, 0.1)',
  },
  offlineButtonText: {
    color: '#F5FAFF',
    fontWeight: '700',
    fontSize: 12,
    textAlign: 'center',
    letterSpacing: 1,
  },
  offlineProgressTrack: {
    marginTop: 8,
    width: '100%',
    height: 4,
    borderRadius: 2,
    backgroundColor: 'rgba(255,255,255,0.1)',
    overflow: 'hidden',
  },
  offlineProgressFill: {
    height: '100%',
    backgroundColor: '#00D9FF',
  },
`;

content = content.replace(/offlineButton: \{[\s\S]*?offlineProgressFill: \{[\s\S]*?\},/g, newStyles);

fs.writeFileSync('App.tsx', content);
console.log('Offline button patched');
