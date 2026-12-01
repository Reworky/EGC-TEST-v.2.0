import { useEffect, useState } from 'react';
import { getWallet, invalidateCache } from '../../api/client';
import { rub } from '../../utils/rub';

const fmt = n => n.toLocaleString('ru-RU');

/**
 * Баланс в окне покупки: сколько есть и сколько останется. Берём свежий кошелёк при открытии окна и ещё раз после покупки.
 * fallback - баланс EXC со страницы, пока кошелёк не ответил. cost/sponsorPrice без значения - строку «после покупки» не пишем.
 */
export default function SheetBalance({ cost, sponsorPrice = 0, fallback = null, done = false }) {
  // after: после покупки старый ответ показывать нельзя, ждём новый
  const [loaded, setLoaded] = useState({ wallet: null, after: false });

  useEffect(() => {
    let alive = true;
    invalidateCache('wallet');
    getWallet().then(wallet => { if (alive) setLoaded({ wallet, after: done }); }).catch(() => {});
    return () => { alive = false; };
  }, [done]);

  const wallet = loaded.after === done ? loaded.wallet : null;
  const coins = wallet ? wallet.coins : done ? null : fallback;
  // рубли показываем, только когда ими можно оплатить этот товар
  const rubles = sponsorPrice > 0 && wallet ? wallet.sponsorCoins : null;
  if (coins == null) return null;

  return (
    <div className="sheet-balance">
      <div>
        <span>{done ? 'Остаток' : 'Твой баланс'}</span>
        <b>{fmt(coins)} EXC</b>
      </div>
      {!done && cost > 0 && coins >= cost && <small>после покупки {fmt(coins - cost)} EXC</small>}
      {rubles != null && (
        <>
          <div>
            <span>Рубли</span>
            <b className="sheet-balance-rub">{rub(rubles)}</b>
          </div>
          {!done && rubles >= sponsorPrice && <small>после оплаты рублями {rub(rubles - sponsorPrice)}</small>}
        </>
      )}
    </div>
  );
}
