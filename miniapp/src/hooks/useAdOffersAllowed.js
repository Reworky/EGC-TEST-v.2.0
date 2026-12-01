import { useEffect, useState } from 'react';
import { getProfile } from '../api/client';

/** Предлагать ли рекламу по своей инициативе (те же правила, что в боте): не новичкам до третьего квеста и не подписчикам EGC Pass. */
export function useAdOffersAllowed() {
  const [allowed, setAllowed] = useState(false);

  useEffect(() => {
    getProfile()
      .then(p => setAllowed(!!p && !p.hasEgcPass && (p.completedQuests ?? 0) >= 3))
      .catch(() => {});
  }, []);

  return allowed;
}
