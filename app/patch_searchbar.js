const fs = require('fs');

let content = fs.readFileSync('src/navigation/SearchBar.tsx', 'utf8');

const newStyles = `const styles = StyleSheet.create({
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
});`;

content = content.replace(/const styles = StyleSheet\.create\({[\s\S]*\}\);/, newStyles);

fs.writeFileSync('src/navigation/SearchBar.tsx', content);
console.log('SearchBar patched successfully');
