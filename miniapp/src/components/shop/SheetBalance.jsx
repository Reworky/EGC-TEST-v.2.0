import { useEffect, useState } from 'react';
import { getWallet, invalidateCache } from '../../api/client';
import { rub } from '../../utils/rub';

const fmt = n => n.toLocaleString('ru-RU');

/** Строка блока: сколько есть и, если известно, сколько останется. */
function Row({ label, value, rest, rubles }) {
  return (
    <div className={`sheet-balance-row${rubles ? ' sheet-balance-rubles' : ''}`}>
      <div>
        <span>{label}</span>
        <b>{value}</b>
      </div>
      {rest != null && (
        <>
          <i aria-hidden="true">→</i>
          <div className="sheet-balance-rest">
            <span>Останется</span>
            <b>{rest}</b>
          </div>
        </>
      )}
    </div>
  );
}

/**
 * Баланс в окне покупки над кнопкой оплаты: «Твой баланс → Останется» (вариант 1, выбран владельцем 01.12).
 * Берём свежий кошелёк при открытии окна и ещё раз после покупки. fallback - баланс EXC со страницы, пока кошелёк не ответил.
 * cost/sponsorPrice без значения или больше баланса - правую часть «Останется» не показываем.
 * withRubles - этим товаром можно заплатить рублями, тогда есть и строка рублей.
 */
export default function SheetBalance({ cost, sponsorPrice = 0, withRubles = false, rublesOnly = false, fallback = null, done = false }) {
  // after: после покупки старый ответ показывать нельзя, ждём новый
  const [loaded, setLoaded] = useState({ wallet: null, after: false });

  useEffect(() => {
    let alive = true;
    invalidateCache('wallet');
    getWallet().then(wallet => { if (alive) setLoaded({ wallet, after: done }); }).catch(() => {});
    return () => { alive = false; };
  }, [done]);

  const wallet = loaded.after === done ? loaded.wallet : null;
  if (rublesOnly) {
    // магазин в рублях (17.12.2026): cost и fallback - рубли в единицах сервера, EXC в окне покупки не показываем
    const rubOnly = wallet ? wallet.sponsorCoins : done ? null : fallback;
    if (rubOnly == null) return null;
    return (
      <div className="sheet-balance">
        <Row rubles label={done ? 'Остаток' : 'Твой баланс'} value={rub(rubOnly)} rest={!done && cost > 0 && rubOnly >= cost ? rub(rubOnly - cost) : null} />
      </div>
    );
  }
  const coins = wallet ? wallet.coins : done ? null : fallback;
  if (coins == null) return null;
  const rubles = withRubles && wallet ? wallet.sponsorCoins : null;

  return (
    <div className="sheet-balance">
      <Row label={done ? 'Остаток' : 'Твой баланс'} value={done ? `${fmt(coins)} EXC` : fmt(coins)}
        rest={!done && cost > 0 && coins >= cost ? fmt(coins - cost) : null} />
      {rubles != null && (
        <Row rubles label="Рубли" value={rub(rubles)}
          rest={!done && sponsorPrice > 0 && rubles >= sponsorPrice ? rub(rubles - sponsorPrice) : null} />
      )}
    </div>
  );
}
