import { rub } from '../utils/rub';
import { useRef, useState } from 'react';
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
import GameLinkForm, { DONATE_LINK } from '../components/quests/GameLinkForm';
import './QuestsPage.css';
import './ShopPage.css';

// Донат по играм (Купикод). Способы оплаты как в боте (17.12.2026): звёзды и покупка целиком рублями с баланса прямо здесь,
// скидка за рубли и менеджер - в карточке товара в боте.
// Тег игры и логин Steam вводятся прямо здесь (GameLinkForm).

const STEAM_COUNTRIES = 'RU, BY, KZ, UZ, AM, KG, MD, TJ, TM';

// Рубли тратятся только на сайте (17.12.2026, владелец): в Telegram платёж за цифровые товары - звёздами
function openSiteShop() {
  const tg = window.Telegram?.WebApp;
  const url = 'https://egc-club.online/shop';
  if (tg?.openLink) tg.openLink(url); else window.open(url, '_blank', 'noopener');
}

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

  // скидка за рубли и менеджер оформляются в карточке товара в боте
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

  async function buyRub() {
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
      const res = await purchaseItem(excItem.id, userData.trim() || null, true);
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
  // магазин в рублях (17.12.2026): balance - рубли с баланса (единицы сервера), цена - sponsorPrice
  const rubItem = excItem && excItem.rubleShop && excItem.sponsorPrice > 0 ? excItem : null;
  const rubShort = rubItem && shopFresh && !pending && balance != null && rubItem.sponsorPrice > balance;

  return (
    <>
      <Tile cover image={image} title={pkg.label} sub={`+${pkg.xpBonus.toLocaleString('ru-RU')} XP`} onClick={() => onToggle(pkg.key)} />
      {expanded && (
        <DonateSheet busy={busy} onClose={() => onToggle(pkg.key)}>
          <img className="sheet-image sheet-image-cover" src={image} alt="" />
          <div className="sheet-title">{pkg.label}</div>
          <div className="sheet-subtitle">+{pkg.xpBonus.toLocaleString('ru-RU')} XP к покупке{egcPass ? ' · цена EGC Pass' : ''}</div>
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
              {rubItem && (
                <SheetBalance rublesOnly cost={rubItem.sponsorPrice} fallback={balance ?? null} done={messageOk && !excConfirm && boughtExc} />
              )}
              <button className="quest-btn" disabled={busy || !!pending} onClick={buyStars}>
                {pending ? (typeof pending === 'string' ? pending : 'Обновляем цену…') : `Оплатить ${pkg.starsPrice.toLocaleString('ru-RU')} ⭐`}
              </button>
              {pkg.sponsorPart > 0 && discount > 0 && (
                <button className="quest-btn shop-btn-alt" onClick={openSiteShop}>Со скидкой {discount}% за рубли: на сайте</button>
              )}
              {rubItem && shopFresh && !pending && !excConfirm && (
                <button className="quest-btn shop-btn-alt" disabled={busy || rubShort}
                  onClick={() => { setExcConfirm(true); setMessage(null); }}>
                  Оплатить {rub(rubItem.sponsorPrice)}
                </button>
              )}
              {rubShort && <Shortfall rubles balance={balance} cost={rubItem.sponsorPrice} />}
              {rubItem && shopFresh && !pending && excConfirm && (
                <div style={{ marginTop: 12 }}>
                  {excItem.statusNote && <p className="shop-desc">{excItem.statusNote}</p>}
                  {excItem.userDataPrompt && (
                    <>
                      <p className="sheet-hint">{excItem.userDataPrompt}</p>
                      <input type="text" className="quest-text-input" value={userData}
                        onChange={e => setUserData(e.target.value)} placeholder="Введите данные" />
                    </>
                  )}
                  <button className="quest-btn" disabled={busy || excItem.locked} onClick={buyRub}>
                    {busy ? 'Секунду...' : excItem.locked ? 'Недоступно' : `Подтвердить: ${rub(rubItem.sponsorPrice)}`}
                  </button>
                </div>
              )}
              <button className="quest-btn shop-btn-alt" onClick={openInBot}>Написать менеджеру (в боте)</button>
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
        DONATE_LINK[game.gameKey] && (
          <div style={{ marginBottom: 12 }}>
            <GameLinkForm key={game.gameKey} link={DONATE_LINK[game.gameKey]} onLinked={reload} />
          </div>
        )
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
