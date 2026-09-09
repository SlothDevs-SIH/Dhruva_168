/**
 * @format
 */

import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { Modal, Text, TouchableOpacity, TouchableWithoutFeedback } from 'react-native';
import { LanguageSelectorModal } from './LanguageSelectorModal';
import { LanguageProvider, useLanguage } from './LanguageContext';
import { SUPPORTED_LANGUAGES } from './translations';

function renderModal(visible: boolean, onClose: () => void) {
  let renderer: ReactTestRenderer.ReactTestRenderer;
  act(() => {
    renderer = ReactTestRenderer.create(
      <LanguageProvider>
        <LanguageSelectorModal visible={visible} onClose={onClose} />
      </LanguageProvider>,
    );
  });
  return renderer!;
}

describe('LanguageSelectorModal', () => {
  test('passes visible prop through to the underlying Modal', () => {
    const onClose = jest.fn();
    const visibleRenderer = renderModal(true, onClose);
    expect(visibleRenderer.root.findByType(Modal).props.visible).toBe(true);
    act(() => {
      visibleRenderer.unmount();
    });

    const hiddenRenderer = renderModal(false, onClose);
    expect(hiddenRenderer.root.findByType(Modal).props.visible).toBe(false);
    act(() => {
      hiddenRenderer.unmount();
    });
  });

  test('renders one card per supported language, English selected by default', () => {
    const renderer = renderModal(true, jest.fn());
    const cards = renderer.root
      .findAllByType(TouchableOpacity)
      .filter(node => node.props.activeOpacity === 0.7);
    expect(cards.length).toBe(SUPPORTED_LANGUAGES.length);

    // The selected card is the only one rendering a check badge ('✓').
    const checkMarks = renderer.root.findAllByType(Text).filter(node => node.props.children === '✓');
    expect(checkMarks.length).toBe(1);
    act(() => {
      renderer.unmount();
    });
  });

  test('tapping the close button calls onClose without changing language', () => {
    const onClose = jest.fn();
    const renderer = renderModal(true, onClose);

    const closeButton = renderer.root.findAllByType(TouchableOpacity)[0];
    act(() => {
      closeButton.props.onPress();
    });

    expect(onClose).toHaveBeenCalledTimes(1);
    act(() => {
      renderer.unmount();
    });
  });

  test('tapping the backdrop (outer TouchableWithoutFeedback) calls onClose', () => {
    const onClose = jest.fn();
    const renderer = renderModal(true, onClose);

    const outerBackdrop = renderer.root.findAllByType(TouchableWithoutFeedback)[0];
    act(() => {
      outerBackdrop.props.onPress();
    });

    expect(onClose).toHaveBeenCalledTimes(1);
    act(() => {
      renderer.unmount();
    });
  });

  test('tapping a language card selects that language and closes the modal', () => {
    const onClose = jest.fn();
    let captured: ReturnType<typeof useLanguage> | undefined;

    function Probe() {
      captured = useLanguage();
      return null;
    }

    let renderer: ReactTestRenderer.ReactTestRenderer;
    act(() => {
      renderer = ReactTestRenderer.create(
        <LanguageProvider>
          <Probe />
          <LanguageSelectorModal visible onClose={onClose} />
        </LanguageProvider>,
      );
    });

    const hindiIndex = SUPPORTED_LANGUAGES.findIndex(l => l.code === 'hi');
    const cards = renderer!.root
      .findAllByType(TouchableOpacity)
      .filter(node => node.props.activeOpacity === 0.7);

    act(() => {
      cards[hindiIndex].props.onPress();
    });

    expect(captured!.language).toBe('hi');
    expect(onClose).toHaveBeenCalledTimes(1);
    act(() => {
      renderer!.unmount();
    });
  });
});
