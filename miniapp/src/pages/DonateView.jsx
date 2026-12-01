import { rub } from '../utils/rub';
import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { getDonateCatalog, donatePurchase, purchaseItem } from '../api/client';
import { openStarsInvoice } from '../utils/stars';
import BackButton from '../components/BackButton';
import Tile from '../components/shop/Tile';
import Shortfall from '../components/shop/Shortfall';
import SheetBalance from '../components/shop/SheetBalance';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { asset } from '../utils/shopImages';
import { errorText } from '../utils/errorText';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import { useSaved, pendingLabel } from '../hooks/useSaved';
import './QuestsPage.css';
import './ShopPage.css';

// Донат по играм (Купикод). Способы оплаты как в боте (29.11.2026): звёзды и покупка целиком за EXC прямо здесь,
// скидка за EXC и рубли через менеджера - в карточке товара в боте. Цен в рублях нет.
// Тег игры привязывается только в боте, как у квестов: без тега показываем кнопку «Открыть бота и привязать тег».

const STEAM_COUNTRIES = 'RU, BY, KZ, UZ, AM, KG, MD, TJ, TM';

function openBotForTag(startParam) {
  const tg = window.Telegram?.WebApp;
  const url = `https://t.me/invitetogamebot?start=${startParam}`;
  if (tg) tg.openTelegramLink(url); else window.open(url, '_blank', 'noopener');
}

function PackageCard({ pkg, excItem, egcPass, tagLinked, pending, shopFresh, balance, account, note, warning, expanded, onToggle, onDone }) {
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const [messageOk, setMessageOk] = useState(false);
  const [excConfirm, setExcConfirm] = useState(false);
  const [userData, setUserData] = useState('');
  const [boughtExc, setBoughtExc] = useState(false);

  // 29.11.2026 (владелец): цен в рублях нет. Скидка за EXC и оплата рублями оформляются в карточке товара в боте.
  const discount = pkg.excStars > 0 && pkg.starsPrice > 0 ? Math.round(100 * (pkg.starsPrice - pkg.excStars) / pkg.starsPrice) : 0;
  const openInBot = () => openBotForTag(`buy_${pkg.gameKey}-${pkg.key}`);

  const sending = useRef(false);

  async function buyStars() {
    if (sending.current) return;
    sending.current = true;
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
      sending.current = false;
      setBusy(false);
    }
  }

  async function buyExc(sponsor) {
    if (excItem.userDataPrompt && !userData.trim()) {
      setMessage('Заполните поле выше.');
      setMessageOk(false);
      return;
    }
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setMessage(null);
    setMessageOk(false);
    try {
      const res = await purchaseItem(excItem.id, userData.trim() || null, sponsor);
      setMessage(res.message);
      setMessageOk(res.success);
      if (res.success) {
        setBoughtExc(true);
        setExcConfirm(false);
        setUserData('');
        onDone?.();
      }
    } catch (e) {
      setMessage(errorText(e));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  const kind = pkg.pass ? (pkg.key.toLowerCase().includes('plus') ? '_passplus' : '_pass') : '';
  const image = asset(`donate/${pkg.gameKey}${kind}.jpg`);
  const excShort = excItem && shopFresh && !pending && balance != null && excItem.effectivePrice > balance;

  return (
    <>
      <Tile cover image={image} title={pkg.label} sub={`+${pkg.xpBonus.toLocaleString('ru-RU')} XP`} onClick={() => onToggle(pkg.key)} />
      {expanded && (
        <DonateSheet busy={busy} onClose={() => onToggle(pkg.key)}>
          <img className="sheet-image sheet-image-cover" src={image} alt="" />
          <div className="sheet-title">{pkg.label}</div>
          <div className="sheet-subtitle">+{pkg.xpBonus.toLocaleString('ru-RU')} XP к покупке{egcPass ? ' · цена EGC Pass' : ''}</div>
          {excItem && (
            <div style={{ marginTop: 10 }}>
              <SheetBalance cost={tagLinked ? excItem.effectivePrice : null} sponsorPrice={tagLinked ? excItem.sponsorPrice || 0 : 0}
                fallback={balance ?? null} done={messageOk && !excConfirm && boughtExc} />
            </div>
          )}
          {!tagLinked ? (
            <p className="sheet-hint">Сначала укажите логин или тег (кнопка на экране игры).</p>
          ) : (
            <>
              <div className="cs2-warning" style={{ marginTop: 10 }}>
                {account && <>Зачисление на <b>{account}</b>.<br /></>}
                {note && <>{note}<br /></>}
                ⚠️ Зачисляем вручную, не мгновенно.<br />
                {warning}
              </div>
              <button className="quest-btn" disabled={busy || !!pending} onClick={buyStars}>
                {pending ? (typeof pending === 'string' ? pending : 'Обновляем цену…') : `Оплатить ${pkg.starsPrice.toLocaleString('ru-RU')} ⭐`}
              </button>
              {discount > 0 && (
                <button className="quest-btn shop-btn-alt" onClick={openInBot}>Со скидкой {discount}% за EXC (в боте)</button>
              )}
              {excItem && shopFresh && !pending && !excConfirm && (
                <button className="quest-btn shop-btn-alt" disabled={busy || excShort}
                  onClick={() => { setExcConfirm(true); setMessage(null); }}>
                  Оплатить {excItem.effectivePrice.toLocaleString('ru-RU')} EXC
                </button>
              )}
              {excShort && <Shortfall balance={balance} cost={excItem.effectivePrice} />}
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
                    <button className="quest-btn shop-btn-alt" disabled={busy} onClick={() => buyExc(true)}>
                      Оплатить рублями: {rub(excItem.sponsorPrice)}
                    </button>
                  )}
                </div>
              )}
              <button className="quest-btn shop-btn-alt" onClick={openInBot}>Рублями: менеджер (в боте)</button>
            </>
          )}
          {message && <div className={messageOk ? 'sheet-success' : 'quest-message sheet-error'}>{messageOk && '🎉 '}{message}</div>}
        </DonateSheet>
      )}
    </>
  );
}

/** Окно пакета доната: несколько способов оплаты, поэтому отдельное от PurchaseSheet. */
function DonateSheet({ busy, onClose, children }) {
  const close = () => { if (!busy) onClose(); };
  useTelegramBack(true, close);
  return createPortal(
    <div className="sheet-overlay" onClick={e => { e.stopPropagation(); close(); }}>
      <div className="sheet" onClick={e => e.stopPropagation()}>
        {children}
        <button className="sheet-close" disabled={busy} onClick={close}>Закрыть</button>
      </div>
    </div>,
    document.body,
  );
}

export default function DonateView({ gameKey, shopItems = [], shopFresh, balance, onPurchased, onBack, header }) {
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
      {header && <div className="section-balance">{header}</div>}
      {failed && <LoadFailed text="Не удалось обновить цены." onRetry={reload} />}

      {game.tagLinked ? (
        <div className="chip-line">
          <span className="chip">{game.gameKey === 'steam_topup' ? 'Логин Steam' : 'Аккаунт'}: <b>{game.tag}</b></span>
          {catalog.egcPass && <span className="chip">⭐ Цены EGC Pass</span>}
        </div>
      ) : (
        <div className="shop-card" style={{ marginBottom: 12 }}>
          <p className="shop-desc">{game.gameKey === 'steam_topup' ? '🎮 Один раз укажите логин Steam в боте.' : `🏷️ Один раз привяжите тег ${game.name} в боте.`}</p>
          <button className="quest-btn" onClick={() => openBotForTag(game.tagStartParam)}>{game.gameKey === 'steam_topup' ? '🎮 Указать логин' : '🏷️ Привязать тег'}</button>
        </div>
      )}
      {game.gameKey === 'steam_topup' && <p className="sheet-hint">Только Steam из стран: {STEAM_COUNTRIES}.</p>}

      {hasBoth && (
        <div className="view-toggle" style={{ margin: '12px 0' }}>
          <button className={`view-tab ${type === 'currency' ? 'active' : ''}`} onClick={() => { setType('currency'); setExpanded(null); }}>Гемы</button>
          <button className={`view-tab ${type === 'pass' ? 'active' : ''}`} onClick={() => { setType('pass'); setExpanded(null); }}>Пропуски</button>
        </div>
      )}

      <div className="tile-grid">
      {shown.map(pkg => (
        <PackageCard
          key={pkg.key}
          pkg={pkg}
          excItem={shopItems.find(i => i.id === pkg.excItemId)}
          egcPass={catalog.egcPass}
          tagLinked={game.tagLinked}
          pending={pendingLabel(catalogState)}
          balance={balance}
          account={game.tag}
          note={game.gameKey === 'steam_topup' ? `Только страны ${STEAM_COUNTRIES}. Нужен логин (не ник и не email), пароль не нужен.` : null}
          warning={catalog.warning}
          shopFresh={shopFresh}
          expanded={expanded === pkg.key}
          onToggle={k => setExpanded(prev => (prev === k ? null : k))}
          onDone={() => { reload(); onPurchased?.(); }}
        />
      ))}
      </div>
    </div>
  );
}
