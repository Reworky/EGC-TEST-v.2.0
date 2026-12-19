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

const RATIO_KEY = 'egc_fund_ratio';

function savedRatio() {
  try {
    const v = parseFloat(localStorage.getItem(RATIO_KEY));
    return Number.isFinite(v) ? v : null;
  } catch { return null; }
}

/** Процент состояния фонда. Последнее известное значение берётся из localStorage сразу (рубли в подписях видны без паузы, 19.12.2026), свежее подтягивается в фоне. null - пока значения нет вовсе: тогда подписи просто не показываются. */
export function useFundRatio() {
  const [ratio, setRatio] = useState(savedRatio);
  useEffect(() => {
    let alive = true;
    getFundRatioPercent().then(r => {
      if (r == null) return;
      try { localStorage.setItem(RATIO_KEY, String(r)); } catch { /* без хранилища просто не запоминаем */ }
      if (alive) setRatio(r);
    }).catch(() => {});
    return () => { alive = false; };
  }, []);
  return ratio;
}
