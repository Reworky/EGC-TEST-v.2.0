import { useEffect, useState } from 'react';
import { getDonateCatalog, donatePurchase, purchaseItem } from '../api/client';
import { openStarsInvoice } from '../utils/stars';
import BackButton from '../components/BackButton';
import { errorText } from '../utils/errorText';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import { useSaved, pendingLabel } from '../hooks/useSaved';
import './QuestsPage.css';
import './ShopPage.css';

// Донат по играм (Купикод). Способы оплаты как в боте (29.11.2026): звёзды и покупка целиком за EXC прямо здесь,
// скидка за EXC и рубли через менеджера - в карточке товара в боте. Цен в рублях нет.
// Тег игры привязывается только в боте, как у квестов: без тега показываем кнопку «Открыть бота и привязать тег».

function openBotForTag(startParam) {
  const tg = window.Telegram?.WebApp;
  const url = `https://t.me/invitetogamebot?start=${startParam}`;
  if (tg) tg.openTelegramLink(url); else window.open(url, '_blank', 'noopener');
}

function PackageCard({ pkg, excItem, egcPass, tagLinked, pending, shopFresh, expanded, onToggle, onDone }) {
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const [messageOk, setMessageOk] = useState(false);
  const [excConfirm, setExcConfirm] = useState(false);
  const [userData, setUserData] = useState('');

  // 29.11.2026 (владелец): цен в рублях нет. Скидка за EXC и оплата рублями оформляются в карточке товара в боте.
  const discount = pkg.excStars > 0 && pkg.starsPrice > 0 ? Math.round(100 * (pkg.starsPrice - pkg.excStars) / pkg.starsPrice) : 0;
  const openInBot = () => openBotForTag(`buy_${pkg.gameKey}-${pkg.key}`);

  async function buyStars() {
    setBusy(true);
    setMessage(null);
    setMessageOk(false);
    try {
      const res = await donatePurchase({ gameKey: pkg.gameKey, packageKey: pkg.key, method: 'STARS' });
      if (!res.success) {
        setMessage(res.message);
        return;
      }
      const status = await openStarsInvoice(res.invoiceUrl);
      if (status === 'paid') {
        setMessage('Оплата прошла! Скоро зачислим, детали пришлёт бот.');
        setMessageOk(true);
        onDone?.();
      } else if (status === 'failed') {
        setMessage('Платёж не прошёл. Попробуйте ещё раз.');
      }
    } catch (e) {
      setMessage(e.response || e.request ? errorText(e) : e.message);
    } finally {
      setBusy(false);
    }
  }

  async function buyExc(sponsor) {
    if (excItem.userDataPrompt && !userData.trim()) {
      setMessage('Заполните поле выше.');
      setMessageOk(false);
      return;
    }
    setBusy(true);
    setMessage(null);
    setMessageOk(false);
    try {
      const res = await purchaseItem(excItem.id, userData.trim() || null, sponsor);
      setMessage(res.message);
      setMessageOk(res.success);
      if (res.success) {
        setExcConfirm(false);
        setUserData('');
        onDone?.();
      }
    } catch (e) {
      setMessage(errorText(e));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="shop-card" onClick={() => onToggle(pkg.key)}>
      <div className="shop-top">
        <div className="shop-title">{pkg.label}</div>
      </div>
      {expanded && (
        <div className="shop-detail" onClick={e => e.stopPropagation()}>
          <p className="shop-desc">+{pkg.xpBonus.toLocaleString()} XP к покупке{egcPass ? ' · цена EGC Pass' : ''}</p>
          {!tagLinked ? (
            <p className="shop-desc">Сначала укажите логин или тег (кнопка выше).</p>
          ) : (
            <>
              <button className="quest-btn" disabled={busy || !!pending} onClick={buyStars}>
                {pending ? (typeof pending === 'string' ? pending : 'Обновляем цену…') : `Оплатить ${pkg.starsPrice.toLocaleString('ru-RU')} ⭐`}
              </button>
              {discount > 0 && (
                <button className="quest-btn shop-btn-alt" style={{ marginTop: 8 }} onClick={openInBot}>
                  Со скидкой {discount}% за EXC (в боте)
                </button>
              )}
              {excItem && shopFresh && !pending && !excConfirm && (
                <button className="quest-btn shop-btn-alt" style={{ marginTop: 8 }} disabled={busy}
                  onClick={() => { setExcConfirm(true); setMessage(null); }}>
                  Оплатить {excItem.effectivePrice.toLocaleString('ru-RU')} EXC
                </button>
              )}
              {excItem && shopFresh && !pending && excConfirm && (
                <div style={{ marginTop: 12 }}>
                  {excItem.statusNote && <p className="shop-desc">{excItem.statusNote}</p>}
                  {excItem.userDataPrompt && (
                    <>
                      <p className="sheet-hint">{excItem.userDataPrompt}</p>
                      <input type="text" className="quest-text-input" value={userData}
                        onChange={e => setUserData(e.target.value)} placeholder="Введите данные" />
                    </>
                  )}
                  <button className="quest-btn" disabled={busy || excItem.locked} onClick={() => buyExc(false)}>
                    {busy ? 'Секунду...' : excItem.locked ? 'Недоступно' : `Подтвердить: ${excItem.effectivePrice.toLocaleString('ru-RU')} EXC`}
                  </button>
                  {excItem.sponsorPrice > 0 && (
                    <button className="quest-btn shop-btn-alt" style={{ marginTop: 8 }} disabled={busy} onClick={() => buyExc(true)}>
                      Подтвердить: {excItem.sponsorPrice.toLocaleString('ru-RU')} EXCASH
                    </button>
                  )}
                </div>
              )}
              <button className="quest-btn shop-btn-alt" style={{ marginTop: 8 }} onClick={openInBot}>
                Рублями: написать менеджеру (в боте)
              </button>
            </>
          )}
          {message && <div className={messageOk ? 'reward-pop' : 'quest-message'} style={{ marginTop: 10, whiteSpace: 'pre-line' }}>{messageOk && '🎉 '}{message}</div>}
        </div>
      )}
    </div>
  );
}

export default function DonateView({ gameKey, shopItems = [], shopFresh, onPurchased, onBack }) {
  const catalogState = useSaved('donateCatalog', getDonateCatalog);
  const { data: catalog, failed, reload } = catalogState;
  const [type, setType] = useState('currency');
  const [expanded, setExpanded] = useState(null);

  // Тег привязывается в боте — вернувшись в мини-апп, сразу подтягиваем свежий статус.
  useEffect(() => {
    const onVisible = () => { if (document.visibilityState === 'visible') reload(); };
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('focus', reload);
    return () => {
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('focus', reload);
    };
  }, [reload]);

  if (catalog === null) {
    return (
      <div className="category-section">
        <div style={{ marginBottom: 14 }}><BackButton label="Назад" onClick={onBack} /></div>
        {failed ? <LoadFailed text="Донат не загрузился." onRetry={reload} /> : <Skeleton />}
      </div>
    );
  }

  const game = catalog.games.find(g => g.gameKey === gameKey);
  if (!game) return <div className="page-center">Донат для этой игры пока недоступен.</div>;

  const currency = game.packages.filter(p => !p.pass);
  const passes = game.packages.filter(p => p.pass);
  const hasBoth = currency.length > 0 && passes.length > 0;
  const shown = (hasBoth ? (type === 'currency' ? currency : passes) : (currency.length ? currency : passes))
    .map(p => ({ ...p, gameKey }));

  return (
    <div className="category-section">
      <div style={{ marginBottom: 14 }}><BackButton label="Назад" onClick={onBack} /></div>
      <div className="category-header">{game.name}</div>
      {failed && <LoadFailed text="Не удалось обновить цены." onRetry={reload} />}

      {game.gameKey === 'steam_topup' && (
        <p className="shop-desc">Только Steam из стран: RU, BY, KZ, UZ, AM, KG, MD, TJ, TM. Нужен логин (не ник и не email), без пароля.</p>
      )}
      {game.tagLinked ? (
        <p className="shop-desc">{game.gameKey === 'steam_topup' ? 'Зачисление на логин Steam' : 'Зачисление на аккаунт'} <b>{game.tag}</b>.</p>
      ) : (
        <div className="shop-card" style={{ marginBottom: 12 }}>
          <p className="shop-desc">{game.gameKey === 'steam_topup' ? '🎮 Один раз укажите логин Steam в боте.' : `🏷️ Один раз привяжите тег ${game.name} в боте.`}</p>
          <button className="quest-btn" onClick={() => openBotForTag(game.tagStartParam)}>{game.gameKey === 'steam_topup' ? '🎮 Указать логин' : '🏷️ Привязать тег'}</button>
        </div>
      )}

      {catalog.egcPass && <p className="shop-desc">⭐ У вас EGC Pass — цены ниже, без наценки клуба.</p>}
      <p className="shop-desc">Способ оплаты — внутри позиции. За покупку бонус XP.</p>
      <p className="shop-desc">Оплата рублями только через менеджера: напишите ему в личные сообщения.</p>
      <p className="shop-desc">⚠️ Зачисляем вручную, не мгновенно.</p>
      <p className="shop-desc">⚠️ <b>Важно перед покупкой:</b> {catalog.warning}</p>

      {hasBoth && (
        <div className="view-toggle" style={{ margin: '12px 0' }}>
          <button className={`view-tab ${type === 'currency' ? 'active' : ''}`} onClick={() => { setType('currency'); setExpanded(null); }}>🪙 Гемы</button>
          <button className={`view-tab ${type === 'pass' ? 'active' : ''}`} onClick={() => { setType('pass'); setExpanded(null); }}>🎫 Пропуски</button>
        </div>
      )}

      {shown.map(pkg => (
        <PackageCard
          key={pkg.key}
          pkg={pkg}
          excItem={shopItems.find(i => i.id === pkg.excItemId)}
          egcPass={catalog.egcPass}
          tagLinked={game.tagLinked}
          pending={pendingLabel(catalogState)}
          shopFresh={shopFresh}
          expanded={expanded === pkg.key}
          onToggle={k => setExpanded(prev => (prev === k ? null : k))}
          onDone={() => { reload(); onPurchased?.(); }}
        />
      ))}
    </div>
  );
}
