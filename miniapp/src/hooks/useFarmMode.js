import { useEffect, useState } from 'react';
import { getShopClosed, shopClosedInitial } from '../api/client';

/** Схема «фарм + карта» (20.12.2026): магазин закрыт, вывод открывает карта банка. Флаг берём из общей статистики (кэшируется). */
export function useFarmMode() {
  const [farm, setFarm] = useState(shopClosedInitial);
  useEffect(() => { getShopClosed().then(setFarm).catch(() => {}); }, []);
  return farm;
}
