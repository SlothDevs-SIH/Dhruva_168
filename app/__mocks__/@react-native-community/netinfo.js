/**
 * Manual Jest mock for @react-native-community/netinfo — same reason as
 * the other native-module mocks in this directory: the real module
 * requires a linked native binary, which doesn't exist under Jest.
 *
 * addEventListener never fires (no native connectivity events under Jest),
 * so useNetworkStatus() just keeps its optimistic default (isOnline=true)
 * for every test — matches how geolocation.js's mock defaults to a fixed
 * fake fix rather than simulating real state changes.
 */
module.exports = {
  addEventListener: () => () => {},
  fetch: () => Promise.resolve({ isConnected: true, isInternetReachable: true }),
};
