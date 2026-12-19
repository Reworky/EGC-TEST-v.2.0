import { useEffect, useState } from 'react';
import { getFundRatioPercent } from '../api/client';

/** «~6,6 ₽» - приблизительный эквивалент суммы EXC в рублях по текущему курсу фонда (19.12.2026, владелец: вместо звёзд; как в боте; только подпись, ничего не начисляет). До 10 ₽ один знак после запятой, дальше целое. */
export function starsApprox(exc, ratioPercent) {
  if (!exc || exc <= 0 || ratioPercent == null) return '';
  const rub = exc * (ratioPercent / 100) / 100;
  if (rub < 0.1) return '~меньше 0,1 ₽';
  if (rub < 10) return `~${rub.toFixed(1).replace('.', ',')} ₽`;
  return `~${Math.round(rub).toLocaleString('ru-RU')} ₽`;
}

/** Процент состояния фонда (null, пока не загрузился или при ошибке: тогда подписи просто не показываются). */
export function useFundRatio() {
  const [ratio, setRatio] = useState(null);
  useEffect(() => {
    let alive = true;
    getFundRatioPercent().then(r => { if (alive) setRatio(r); }).catch(() => {});
    return () => { alive = false; };
  }, []);
  return ratio;
}
