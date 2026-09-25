import { useEffect, useState } from 'react';
import NetInfo from '@react-native-community/netinfo';

/**
 * Online/offline detection for gating online-only features (satellite
 * imagery, live traffic) — separate from GNSS availability
 * (useDhruvaFusion's isInertialOnly), which already drives dead-reckoning
 * regardless of network state and needs no change here.
 *
 * isInternetReachable starts as `null` (NetInfo hasn't run its reachability
 * probe yet) and stays `null` on some platforms/configurations even once
 * settled — treated as "assume reachable" (optimistic) rather than flashing
 * an "offline" state on cold start. Only an explicit `false` means offline.
 */
export function useNetworkStatus(): boolean {
  const [isOnline, setIsOnline] = useState(true);

  useEffect(() => {
    const unsubscribe = NetInfo.addEventListener(state => {
      const reachable = state.isConnected && state.isInternetReachable !== false;
      setIsOnline(Boolean(reachable));
    });
    return unsubscribe;
  }, []);

  return isOnline;
}
