/**
 * @format
 */

import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import { LanguageProvider, useLanguage } from './LanguageContext';
import { TRANSLATIONS, SUPPORTED_LANGUAGES } from './translations';

function Consumer({ onRender }: { onRender: (ctx: ReturnType<typeof useLanguage>) => void }) {
  const ctx = useLanguage();
  onRender(ctx);
  return null;
}

function renderWithProvider(onRender: (ctx: ReturnType<typeof useLanguage>) => void) {
  let renderer: ReactTestRenderer.ReactTestRenderer;
  act(() => {
    renderer = ReactTestRenderer.create(
      <LanguageProvider>
        <Consumer onRender={onRender} />
      </LanguageProvider>,
    );
  });
  return renderer!;
}

describe('LanguageProvider / useLanguage', () => {
  test('throws when useLanguage is used outside a LanguageProvider', () => {
    // React logs the thrown error to console.error during the render attempt;
    // suppress that noise for this expected-failure assertion.
    const spy = jest.spyOn(console, 'error').mockImplementation(() => {});
    const Bare = () => {
      useLanguage();
      return null;
    };
    expect(() => {
      act(() => {
        ReactTestRenderer.create(<Bare />);
      });
    }).toThrow('useLanguage must be used within a LanguageProvider');
    spy.mockRestore();
  });

  test('defaults to English language, translations, and full language list', () => {
    let captured: ReturnType<typeof useLanguage> | undefined;
    renderWithProvider(ctx => {
      captured = ctx;
    });
    expect(captured!.language).toBe('en');
    expect(captured!.t).toBe(TRANSLATIONS.en);
    expect(captured!.languages).toBe(SUPPORTED_LANGUAGES);
  });

  test('setLanguage switches the active language and translation strings', () => {
    let captured: ReturnType<typeof useLanguage> | undefined;
    const renderer = renderWithProvider(ctx => {
      captured = ctx;
    });

    act(() => {
      captured!.setLanguage('hi');
    });

    expect(captured!.language).toBe('hi');
    expect(captured!.t).toBe(TRANSLATIONS.hi);
    act(() => {
      renderer.unmount();
    });
  });

  test('falls back to English translations if language somehow has no matching table', () => {
    // SupportedLanguage is a closed union, so this branch is unreachable
    // through the typed public API — force it via an unsafe cast, the same
    // way an unexpected/corrupted persisted value could in principle reach
    // setLanguage at runtime.
    let captured: ReturnType<typeof useLanguage> | undefined;
    renderWithProvider(ctx => {
      captured = ctx;
    });

    act(() => {
      (captured!.setLanguage as (lang: string) => void)('xx-not-a-real-language');
    });

    expect(captured!.t).toBe(TRANSLATIONS.en);
  });

  describe('cardinalDirection', () => {
    function getCardinalFn(): (deg: number | null) => string {
      let captured: ReturnType<typeof useLanguage> | undefined;
      renderWithProvider(ctx => {
        captured = ctx;
      });
      return captured!.cardinalDirection;
    }

    test('returns the em-dash placeholder for null', () => {
      expect(getCardinalFn()(null)).toBe('—');
    });

    test.each([
      [0, 'N'],
      [45, 'NE'],
      [90, 'E'],
      [135, 'SE'],
      [180, 'S'],
      [225, 'SW'],
      [270, 'W'],
      [315, 'NW'],
      [360, 'N'], // wraps back to index 0
      [22, 'N'], // rounds down toward the nearer bucket
      [23, 'NE'], // rounds up just past the 22.5 boundary
      [-45, 'NW'], // negative degrees must not produce a negative array index
      [-360, 'N'],
    ])('cardinalDirection(%d) === %s', (deg, expected) => {
      expect(getCardinalFn()(deg)).toBe(expected);
    });
  });
});
