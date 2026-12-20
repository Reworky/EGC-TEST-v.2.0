import { useEffect, useState } from 'react';
import { getShopClosed } from '../api/client';

/** Схема «фарм + карта» (20.12.2026): магазин закрыт, вывод открывает карта банка. Флаг берём из общей статистики (кэшируется). */
export function useFarmMode() {
  const [farm, setFarm] = useState(false);
  useEffect(() => { getShopClosed().then(setFarm).catch(() => {}); }, []);
  return farm;
}
