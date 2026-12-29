import { useEffect, useState } from 'react';
import { isAdmin, USER_INFO_CHANGED_EVENT } from '../auth';

// Keeps the derived admin flag in state and refreshes it when cached user_info
// changes in this tab (fetchAndCacheUserInfo) or in another tab (`storage`),
// or when the signed-in token changes (issue #4129). App's nav/route guards
// and the UsersPage and SystemStatusPage admin redirects share this source.
export function useUserIsAdmin(token?: string | null): boolean {
  const [userIsAdmin, setUserIsAdmin] = useState(() => isAdmin());
  const [lastToken, setLastToken] = useState(token);

  // Recompute synchronously when the signed-in token changes, before a route
  // guard can see a stale false and redirect (#3970/#4129).
  if (lastToken !== token) {
    setLastToken(token);
    setUserIsAdmin(isAdmin());
  }

  useEffect(() => {
    const refresh = () => setUserIsAdmin(isAdmin());
    const onStorage = (event: StorageEvent) => {
      if (event.key === 'user_info' || event.key === null) refresh();
    };
    window.addEventListener(USER_INFO_CHANGED_EVENT, refresh);
    window.addEventListener('storage', onStorage);
    return () => {
      window.removeEventListener(USER_INFO_CHANGED_EVENT, refresh);
      window.removeEventListener('storage', onStorage);
    };
  }, []);

  return userIsAdmin;
}
