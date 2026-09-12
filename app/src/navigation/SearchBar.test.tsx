/**
 * @format
 */

import React from 'react';
import ReactTestRenderer, { act } from 'react-test-renderer';
import {
  FlatList,
  Keyboard,
  Modal,
  Text,
  TextInput,
  TouchableOpacity,
} from 'react-native';
import { GoogleMapsSearchBar } from './SearchBar';
import { TRANSLATIONS } from '../i18n/translations';
import { Destination } from './routing';
import { ThemeProvider } from '../theme/ThemeContext';

jest.mock('./routing', () => ({
  searchDestinations: jest.fn(),
}));
// eslint-disable-next-line @typescript-eslint/no-var-requires
const { searchDestinations } = require('./routing');

const t = TRANSLATIONS.en;

const DEST_A: Destination = { id: 'a', name: 'Cafe A', address: '1 Main St', lat: 1, lon: 1 };
const DEST_B: Destination = { id: 'b', name: 'Park B', address: '2 Main St', lat: 2, lon: 2 };

// Advances fake timers and flushes the microtask queue so an already-fired
// setTimeout callback's awaited promise (and the state updates after it)
// settle before assertions run.
async function flushDebounce(ms = 300) {
  await act(async () => {
    await jest.advanceTimersByTimeAsync(ms);
  });
}

// Reads the string rendered inside <View><Text>{...}</Text></View> without
// spinning up a second renderer (FlatList's own render output only reflects
// FlatList's internal virtualization, not this prop's static element tree).
function emptyComponentText(node: React.ReactElement): unknown {
  return (node.props as any).children.props.children;
}

beforeEach(() => {
  jest.useFakeTimers();
  (searchDestinations as jest.Mock).mockReset();
  (searchDestinations as jest.Mock).mockResolvedValue([]);
});

afterEach(() => {
  jest.useRealTimers();
});

function renderBar(props?: Partial<React.ComponentProps<typeof GoogleMapsSearchBar>>) {
  const onSelectDestination = jest.fn();
  let renderer: ReactTestRenderer.ReactTestRenderer;
  act(() => {
    renderer = ReactTestRenderer.create(
      <ThemeProvider>
        <GoogleMapsSearchBar
          isGpsOff={false}
          onSelectDestination={onSelectDestination}
          userLat={12.9}
          userLon={77.6}
          t={t}
          onMenuPress={jest.fn()}
          {...props}
        />
      </ThemeProvider>,
    );
  });
  return { renderer: renderer!, onSelectDestination };
}

describe('GoogleMapsSearchBar', () => {
  test('when GPS is off, shows the locked/disabled state and the modal never opens', () => {
    const { renderer } = renderBar({ isGpsOff: true });

    const texts = renderer.root.findAllByType(Text).map(n => n.props.children);
    expect(texts).toContain('🔒');
    expect(texts).toContain(t.searchDisabledOffline);

    const bar = renderer.root.findAllByProps({ activeOpacity: 1 })[0];
    act(() => {
      bar.props.onPress();
    });

    expect(renderer.root.findByType(Modal).props.visible).toBe(false);
    act(() => {
      renderer.unmount();
    });
  });

  test('when GPS is on, shows the search prompt and tapping the bar opens the modal', () => {
    const { renderer } = renderBar({ isGpsOff: false });

    const texts = renderer.root.findAllByType(Text).map(n => n.props.children);
    expect(texts).toContain('🔍');
    expect(texts).toContain(t.searchDestination);

    const bar = renderer.root.findAllByProps({ activeOpacity: 0.85 })[0];
    act(() => {
      bar.props.onPress();
    });

    expect(renderer.root.findByType(Modal).props.visible).toBe(true);
    act(() => {
      renderer.unmount();
    });
  });

  test('shows "Searching…" while a debounced lookup is in flight, then real results', async () => {
    (searchDestinations as jest.Mock).mockResolvedValue([DEST_A]);
    const { renderer } = renderBar();

    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });

    let flatList = renderer.root.findByType(FlatList);
    expect(flatList.props.data).toEqual([]);
    expect(emptyComponentText(flatList.props.ListEmptyComponent)).toBe(t.searching);

    await flushDebounce();

    flatList = renderer.root.findByType(FlatList);
    expect(flatList.props.data).toEqual([DEST_A]);
    expect(searchDestinations).toHaveBeenLastCalledWith('', 12.9, 77.6);
    act(() => {
      renderer.unmount();
    });
  });

  test('shows "No destinations found" once loading finishes with an empty result set', async () => {
    (searchDestinations as jest.Mock).mockResolvedValue([]);
    const { renderer } = renderBar();

    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });
    await flushDebounce();

    const flatList = renderer.root.findByType(FlatList);
    expect(emptyComponentText(flatList.props.ListEmptyComponent)).toBe(t.noDestinationsFound);
    act(() => {
      renderer.unmount();
    });
  });

  test('shows a "Nearby Places" header only for an empty query with nonempty results', async () => {
    (searchDestinations as jest.Mock).mockResolvedValue([DEST_A, DEST_B]);
    const { renderer } = renderBar();

    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });
    await flushDebounce();

    let flatList = renderer.root.findByType(FlatList);
    expect(flatList.props.ListHeaderComponent).toBeTruthy();

    const input = renderer.root.findByType(TextInput);
    act(() => {
      input.props.onChangeText('cafe');
    });
    await flushDebounce();

    flatList = renderer.root.findByType(FlatList);
    expect(flatList.props.ListHeaderComponent).toBeUndefined();
    act(() => {
      renderer.unmount();
    });
  });

  test('typing then quickly changing the query only searches for the final value (debounce cancel)', async () => {
    (searchDestinations as jest.Mock).mockResolvedValue([DEST_A]);
    const { renderer } = renderBar();

    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });
    await flushDebounce(); // flush the initial empty-query lookup from opening

    (searchDestinations as jest.Mock).mockClear();

    const input = renderer.root.findByType(TextInput);
    act(() => {
      input.props.onChangeText('c');
    });
    act(() => {
      jest.advanceTimersByTime(100); // well under the 300ms debounce
    });
    act(() => {
      input.props.onChangeText('ca');
    });
    await flushDebounce();

    expect(searchDestinations).toHaveBeenCalledTimes(1);
    expect(searchDestinations).toHaveBeenCalledWith('ca', 12.9, 77.6);
    act(() => {
      renderer.unmount();
    });
  });

  test('the clear (x) button only appears once text has been typed, and clears the query', async () => {
    const { renderer } = renderBar();
    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });
    await flushDebounce();

    expect(() => renderer.root.findByProps({ children: '✕' })).toThrow();

    const input = renderer.root.findByType(TextInput);
    act(() => {
      input.props.onChangeText('museum');
    });
    expect(input.props.value).toBe('museum');

    const clearButtons = renderer.root
      .findAllByType(TouchableOpacity)
      .filter(node => {
        const child = node.props.children;
        return child && child.props && child.props.children === '✕';
      });
    expect(clearButtons.length).toBe(1);

    act(() => {
      clearButtons[0].props.onPress();
    });
    expect(renderer.root.findByType(TextInput).props.value).toBe('');
    await flushDebounce();
    act(() => {
      renderer.unmount();
    });
  });

  test('selecting a result dismisses the keyboard, closes the modal, resets the query, and reports the pick', async () => {
    const dismissSpy = jest.spyOn(Keyboard, 'dismiss').mockImplementation(() => {});
    (searchDestinations as jest.Mock).mockResolvedValue([DEST_A]);
    const { renderer, onSelectDestination } = renderBar();

    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });
    await flushDebounce();

    const flatList = renderer.root.findByType(FlatList);
    const itemElement = flatList.props.renderItem({ item: DEST_A });
    act(() => {
      itemElement.props.onPress();
    });

    expect(dismissSpy).toHaveBeenCalled();
    expect(onSelectDestination).toHaveBeenCalledWith(DEST_A);
    expect(renderer.root.findByType(Modal).props.visible).toBe(false);

    // Modal's mock only renders its children while visible, so reopen it to
    // confirm the query was actually reset by handleSelect.
    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });
    expect(renderer.root.findByType(TextInput).props.value).toBe('');
    await flushDebounce();

    dismissSpy.mockRestore();
    act(() => {
      renderer.unmount();
    });
  });

  test('the back arrow dismisses the keyboard and closes the modal without selecting anything', async () => {
    const dismissSpy = jest.spyOn(Keyboard, 'dismiss').mockImplementation(() => {});
    const { renderer, onSelectDestination } = renderBar();

    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });
    await flushDebounce();

    const backButton = renderer.root.findAllByType(TouchableOpacity).find(node => {
      const child = node.props.children;
      return child && child.props && child.props.children === '←';
    })!;
    act(() => {
      backButton.props.onPress();
    });

    expect(dismissSpy).toHaveBeenCalled();
    expect(onSelectDestination).not.toHaveBeenCalled();
    expect(renderer.root.findByType(Modal).props.visible).toBe(false);

    dismissSpy.mockRestore();
    act(() => {
      renderer.unmount();
    });
  });

  test('tracks the latest userLat/userLon in a ref without restarting the debounce effect', async () => {
    (searchDestinations as jest.Mock).mockResolvedValue([]);
    const { renderer } = renderBar({ userLat: 10, userLon: 20 });

    act(() => {
      renderer.root.findAllByProps({ activeOpacity: 0.85 })[0].props.onPress();
    });

    // Position changes mid-flight (e.g. a live GPS/fusion tick) must not
    // cancel the in-progress debounce timer — only the ref updates.
    act(() => {
      renderer.update(
        <ThemeProvider>
          <GoogleMapsSearchBar
            isGpsOff={false}
            onSelectDestination={jest.fn()}
            userLat={99}
            userLon={88}
            t={t}
            onMenuPress={jest.fn()}
          />
        </ThemeProvider>,
      );
    });

    await flushDebounce();

    expect(searchDestinations).toHaveBeenCalledTimes(1);
    expect(searchDestinations).toHaveBeenCalledWith('', 99, 88);
    act(() => {
      renderer.unmount();
    });
  });
});
