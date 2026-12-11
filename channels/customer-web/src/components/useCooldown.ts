import { useEffect, useState } from 'react';

/** True for the number of seconds the server asked us to wait (Retry-After), so a button stays off until then. */
export function useCooldown() {
  const [until, setUntil] = useState(0);
  const [, tick] = useState(0);
  useEffect(() => {
    const left = until - Date.now();
    if (left <= 0) return;
    const id = setTimeout(() => tick((n) => n + 1), left);
    return () => clearTimeout(id);
  }, [until]);
  return { active: until > Date.now(), start: (seconds: number) => setUntil(Date.now() + seconds * 1000) };
}
