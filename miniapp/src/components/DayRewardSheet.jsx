import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { getWallet, claimDailyBonus, openChest, invalidateCache, getStarsInvoiceLink, getStarsPrices, requestAdWatch, restoreStreakByAd } from '../api/client';
import { openStarsInvoice } from '../utils/stars';
import chestRegularImg from '../assets/chests/regular.webp';
import chestPremiumImg from '../assets/chests/premium.webp';
import RewardAdButton from './RewardAdButton';
import { useAdsgram } from '../hooks/useAdsgram';
import { useParticles } from './ParticlesContext';
import { errorText } from '../utils/errorText';
import '../pages/QuestsPage.css';
import '../pages/ShopPage.css';
import '../pages/WalletPage.css';

// Ежедневный бонус и сундук дня: окна из «Заданий дня» (12.12.2026, владелец: перенесено из кошелька).

// Запасной вариант на случай недоступности /api/stars/prices — реальная цена подтягивается через
// getStarsPrices() в BalanceView (см. chestRerollPrice), не отсюда.
const CHEST_REROLL_STARS_PRICE = 15;

const CHEST_PRIZES = [
  { label: '🎉 250 EXC (джекпот)', chance: '2%' },
  { label: '🎟️ Билет колеса фортуны', chance: '8%' },
  { label: '✨ 75-125 EXC', chance: '25%' },
  { label: '🪙 40-60 EXC', chance: '65%' },
];

const CHEST_REROLL_PRIZES = [
  { label: '🎉 2 000 EXC (джекпот)', chance: '5%' },
  { label: '🎟️ 2 билета колеса фортуны', chance: '15%' },
  { label: '✨ 400-600 EXC', chance: '40%' },
  { label: '🪙 200-350 EXC', chance: '40%' },
];

function ChestPrizesModal({ price, onClose }) {
  useEffect(() => {
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => { document.body.style.overflow = prevOverflow; };
  }, []);

  return (
    <div className="fund-modal-overlay" onClick={onClose} style={{ backdropFilter: 'none', background: 'rgba(8,8,14,0.88)', overscrollBehavior: 'contain' }}>
      <div
        className="fund-modal"
        onClick={e => e.stopPropagation()}
        style={{ maxWidth: 340, maxHeight: '80vh', overflowY: 'auto', WebkitOverflowScrolling: 'touch', overscrollBehavior: 'contain' }}
      >
        <div className="fund-modal-title">📋 Призы сундука дня</div>
        <p className="fund-modal-text" style={{ opacity: 0.6, marginTop: 0 }}>Бесплатно (раз в сутки):</p>
        {CHEST_PRIZES.map(p => (
          <p key={p.label} className="fund-modal-text">{p.label} — {p.chance}</p>
        ))}
        <p className="fund-modal-text" style={{ opacity: 0.6, marginTop: 12 }}>Реролл за {price}⭐ (можно сколько угодно раз):</p>
        {CHEST_REROLL_PRIZES.map(p => (
          <p key={p.label} className="fund-modal-text">{p.label} — {p.chance}</p>
        ))}
        <button className="fund-modal-close" onClick={onClose}>Понятно</button>
      </div>
    </div>
  );
}


// Начисление после оплаты Stars приходит на сервер отдельно от ответа Telegram: перепроверяем кошелёк несколько раз.
async function waitForWallet(isReady) {
  for (let attempt = 0; attempt < 6; attempt++) {
    await new Promise(r => setTimeout(r, 1200));
    try {
      invalidateCache('wallet');
      const fresh = await getWallet();
      if (isReady(fresh)) return fresh;
    } catch {
      // повторим на следующем круге
    }
  }
  return null;
}

// Сбой до оплаты: у ошибок запроса текст английский, у ошибок Telegram - наш русский.
function payErrorText(e) {
  return !e?.isAxiosError && e?.message ? e.message : errorText(e, 'Не получилось открыть оплату. Попробуй ещё раз.');
}

const BONUS_NO_ANSWER = 'Не получили ответ. Обнови баланс: бонус мог уже начислиться.';
const CHEST_NO_ANSWER = 'Не получили ответ. Обнови баланс: сундук мог уже открыться.';

function DailyBonusPanel({ wallet, onChanged }) {
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const [messageOk, setMessageOk] = useState(false);
  const [bonusAd, setBonusAd] = useState(false);
  const playParticles = useParticles();
  const restoreOffered = wallet.dailyBonusAvailable && wallet.restorableStreakDays > 0;

  async function handleClaim() {
    setBusy(true);
    setBonusAd(false);
    setMessage(null);
    setMessageOk(false);
    try {
      const res = await claimDailyBonus();
      if (res.restoreOffered) {
        // Серия прервалась — бонус ещё не начислен, показываем выбор «восстановить / начать заново».
        invalidateCache('wallet');
        onChanged();
        return;
      }
      if (res.success) {
        let msg = `+${res.totalExc} EXC\nСерия: ${res.streakDays} дн.`;
        if (res.milestoneText) msg = `${res.milestoneText}\n${msg}`;
        setMessage(msg);
        setMessageOk(true);
        setBonusAd(true);
        playParticles?.('streakBonus', 3000);
        onChanged();
      } else {
        setMessage(res.message);
        onChanged();
      }
    } catch (e) {
      setMessage(errorText(e, BONUS_NO_ANSWER));
    } finally {
      setBusy(false);
    }
  }

  // Восстановление прерванной серии за Stars (как «streak:restore» в боте): после оплаты сервер
  // сам восстанавливает серию и начисляет бонус за сегодня (successful_payment), мы лишь ждём
  // и подтягиваем свежий кошелёк.
  async function handleRestoreStreak() {
    setBusy(true);
    setBonusAd(false);
    setMessage(null);
    setMessageOk(false);
    try {
      const invoice = await getStarsInvoiceLink('STREAK_RESTORE');
      if (!invoice.success) {
        setMessage(invoice.message);
        invalidateCache('wallet');
        onChanged();
        return;
      }
      const status = await openStarsInvoice(invoice.url);
      if (status === 'failed') {
        setMessage('Платёж не прошёл. Попробуйте ещё раз.');
        return;
      }
      if (status !== 'paid') return;
      // Сервер восстановил серию, когда сегодняшний бонус уже начислен
      const fresh = await waitForWallet(f => !f.dailyBonusAvailable);
      if (fresh) {
        setMessage(`Серия восстановлена!\nСерия: ${fresh.streakDays} дн.`);
        setMessageOk(true);
        playParticles?.('streakBonus', 3000);
      } else {
        setMessage('Оплата прошла. Серия восстановится чуть позже, обнови баланс.');
      }
      onChanged();
    } catch (e) {
      setMessage(payErrorText(e));
    } finally {
      setBusy(false);
    }
  }

  // Восстановление серии за просмотр рекламы (бесплатно для небольших потерь, раз в 14 дней): AdsGram подтверждает просмотр постбеком
  // на сервер, мини-апп после показа несколько раз спрашивает «право получено?» и забирает восстановление.
  const showRestoreAd = useAdsgram({
    blockIds: [import.meta.env.VITE_ADSGRAM_BLOCK_ID],
    onReward: async () => {
      for (let attempt = 0; attempt < 8; attempt++) {
        await new Promise(r => setTimeout(r, 1500));
        try {
          const res = await restoreStreakByAd();
          if (res.success) {
            setMessage(`Серия восстановлена!\nСерия: ${res.streakDays} дн. · +${res.totalExc} EXC`);
            setMessageOk(true);
            playParticles?.('streakBonus', 3000);
            onChanged();
            setBusy(false);
            return;
          }
        } catch {
          // повторим на следующем круге
        }
      }
      setMessage('Проверяем просмотр. Обновите через минуту.');
      onChanged();
      setBusy(false);
    },
    onError: () => {
      setMessage('Реклама не загрузилась. Попробуйте позже.');
      setBusy(false);
    },
  });

  async function handleRestoreByAd() {
    setBusy(true);
    setBonusAd(false);
    setMessage(null);
    setMessageOk(false);
    try {
      await requestAdWatch('ADSGRAM', 'STREAK');
      showRestoreAd();
    } catch {
      setMessage('Восстановить рекламой сейчас нельзя.');
      setBusy(false);
    }
  }

  async function handleResetStreak() {
    setBusy(true);
    setBonusAd(false);
    setMessage(null);
    setMessageOk(false);
    try {
      const res = await claimDailyBonus(true);
      if (res.success) {
        let msg = `+${res.totalExc} EXC\nСерия: ${res.streakDays} дн.`;
        if (res.milestoneText) msg = `${res.milestoneText}\n${msg}`;
        setMessage(msg);
        setMessageOk(true);
        setBonusAd(true);
        playParticles?.('streakBonus', 3000);
      } else {
        setMessage(res.message);
      }
      onChanged();
    } catch (e) {
      setMessage(errorText(e, BONUS_NO_ANSWER));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="wl-fold-body">
      <div className="wl-muted" style={{ marginBottom: 10 }}>
        {restoreOffered
          ? `Серия ${wallet.restorableStreakDays} дн. прервалась`
          : wallet.dailyBonusAvailable
            ? `Серия ${wallet.streakDays} дн. · +${wallet.nextDailyBonusExc} EXC`
            : `Получено · завтра +${wallet.nextDailyBonusExc} EXC`}
      </div>
      {wallet.dailyBonusAvailable && !restoreOffered && (
        <button type="button" className="wl-btn" disabled={busy} onClick={handleClaim}>{busy ? 'Секунду...' : `Забрать +${wallet.nextDailyBonusExc} EXC`}</button>
      )}
      {!wallet.dailyBonusAvailable && !message && (
        <div className="wl-muted">Серия {wallet.streakDays} дн. Заходи завтра, чтобы не прервать её.</div>
      )}
      {restoreOffered && (
        <>
          <button type="button" className="wl-btn wl-btn-gold" disabled={busy} onClick={handleRestoreStreak}>
            {busy ? 'Секунду...' : `Восстановить за ${wallet.streakRestorePriceStars} ⭐`}
          </button>
          {wallet.streakAdRestoreAvailable && (
            <button type="button" className="wl-btn wl-btn-ghost" disabled={busy} onClick={handleRestoreByAd}>▶️ Бесплатно за рекламу</button>
          )}
          <button type="button" className="wl-btn wl-btn-ghost" disabled={busy} onClick={handleResetStreak}>Начать заново</button>
        </>
      )}
      {message && (
        <div className={messageOk ? 'reward-pop wl-msg' : 'quest-message wl-msg'}>{messageOk && '🎉 '}{message}</div>
      )}
      {bonusAd && <RewardAdButton placement="daily" onRewarded={onChanged} />}
    </div>
  );
}

function ChestPanel({ wallet, onChanged }) {
  const [chestBusy, setChestBusy] = useState(false);
  const [chestMessage, setChestMessage] = useState(null);
  const [chestMessageOk, setChestMessageOk] = useState(false);
  const [rerollBusy, setRerollBusy] = useState(false);
  const [rerollMessage, setRerollMessage] = useState(null);
  const [rerollMessageOk, setRerollMessageOk] = useState(false);
  const [showChestPrizes, setShowChestPrizes] = useState(false);
  const [chestRerollPrice, setChestRerollPrice] = useState(CHEST_REROLL_STARS_PRICE);
  const playParticles = useParticles();

  // Реальная цена - из каталога STARS_ITEMS на бэкенде; CHEST_REROLL_STARS_PRICE - только запасной вариант
  useEffect(() => {
    getStarsPrices().then(p => { if (p.CHEST_REROLL) setChestRerollPrice(p.CHEST_REROLL); }).catch(() => {});
  }, []);

  async function handleOpenChest() {
    setChestBusy(true);
    setChestMessage(null);
    setChestMessageOk(false);
    try {
      const res = await openChest();
      if (res.success) {
        let msg = res.prizeLabel;
        if (res.exc > 0) msg += `\n+${res.exc} EXC`;
        if (res.tickets > 0) msg += `\n+${res.tickets} 🎟️`;
        setChestMessage(msg);
        setChestMessageOk(true);
        playParticles?.('streakBonus', 3000);
        onChanged();
      } else {
        setChestMessage(res.message);
        onChanged();
      }
    } catch (e) {
      setChestMessage(errorText(e, CHEST_NO_ANSWER));
    } finally {
      setChestBusy(false);
    }
  }

  async function handleBuyReroll() {
    setRerollBusy(true);
    setRerollMessage(null);
    setRerollMessageOk(false);
    try {
      // Баланс до оплаты берём свежий: с сохранённым в приз попали бы чужие начисления
      invalidateCache('wallet');
      const before = await getWallet().catch(() => wallet);
      const invoice = await getStarsInvoiceLink('CHEST_REROLL');
      if (!invoice.success) {
        setRerollMessage(invoice.message);
        return;
      }
      const status = await openStarsInvoice(invoice.url);
      if (status === 'failed') {
        setRerollMessage('Платёж не прошёл. Попробуйте ещё раз.');
        return;
      }
      if (status !== 'paid') return;
      // Приз начисляется на сервере асинхронно (successful_payment от Telegram): ждём изменения баланса или билетов
      const fresh = await waitForWallet(f => f.coins > before.coins || f.tickets > before.tickets);
      if (fresh) {
        let msg = '✅ Сундук открыт!';
        const dCoins = fresh.coins - before.coins;
        const dTickets = fresh.tickets - before.tickets;
        if (dCoins > 0) msg += `\n+${dCoins} EXC`;
        if (dTickets > 0) msg += `\n+${dTickets} 🎟️`;
        setRerollMessage(msg);
        setRerollMessageOk(true);
        playParticles?.('streakBonus', 3000);
      } else {
        setRerollMessage('Оплата прошла. Приз начислится чуть позже, обнови баланс.');
      }
      onChanged();
    } catch (e) {
      setRerollMessage(payErrorText(e));
    } finally {
      setRerollBusy(false);
    }
  }

  return (
    <div className="wl-fold-body">
      <div className="wl-muted" style={{ marginBottom: 10 }}>
        {wallet.chestAvailable ? (wallet.egcPass ? 'Бесплатно по EGC Pass' : 'Бесплатно раз в сутки') : 'Открыт. Новый — завтра.'}
      </div>
      {wallet.chestAvailable && (
        <button type="button" className="wl-btn" disabled={chestBusy} onClick={handleOpenChest}>{chestBusy ? 'Открываем...' : 'Открыть сундук'}</button>
      )}
      {chestMessage && (
        <div className={chestMessageOk ? 'reward-pop wl-msg' : 'quest-message wl-msg'}>{chestMessageOk && '🎉 '}{chestMessage}</div>
      )}
      {chestMessageOk && <RewardAdButton placement="chest" onRewarded={onChanged} />}
      <div className="wl-row wl-split">
        <button type="button" className="wl-link" onClick={() => setShowChestPrizes(true)}>Все призы ›</button>
        <button type="button" className="wl-sm wl-sm-ghost" disabled={rerollBusy} onClick={handleBuyReroll}>
          {rerollBusy ? 'Секунду...' : `${wallet.egcPass ? 'Ещё сундук' : 'Улучшенный'} · ${chestRerollPrice} ⭐`}
        </button>
      </div>
      {rerollMessage && (
        <div className={rerollMessageOk ? 'reward-pop wl-msg' : 'quest-message wl-msg'}>{rerollMessageOk && '🎉 '}{rerollMessage}</div>
      )}
      {showChestPrizes && <ChestPrizesModal price={chestRerollPrice} onClose={() => setShowChestPrizes(false)} />}
    </div>
  );
}

/** Окно ежедневного бонуса или сундука дня (kind = 'bonus' | 'chest'): сам грузит кошелёк и обновляет его после действий. */
export default function DayRewardSheet({ kind, onClose, onChanged }) {
  const [wallet, setWallet] = useState(null);
  const [failed, setFailed] = useState(false);
  useTelegramBack(true, onClose);

  function reload() {
    invalidateCache('wallet');
    return getWallet().then(w => { setWallet(w); setFailed(false); }).catch(() => setFailed(true));
  }
  useEffect(() => { getWallet().then(setWallet).catch(() => setFailed(true)); }, []);

  function changed() {
    reload().finally(() => onChanged?.());
  }

  const title = kind === 'chest'
    ? (wallet?.egcPass ? '🎁 Улучшенный сундук дня' : '🎁 Сундук дня')
    : '🎁 Ежедневный бонус';

  return createPortal(
    <div className="sheet-overlay" onClick={onClose}>
      <div className="sheet" role="dialog" aria-label={title} onClick={e => e.stopPropagation()}>
        <div className="sheet-title">{title}</div>
        {!wallet && !failed && <div className="wl-muted">Загрузка...</div>}
        {failed && !wallet && <div className="wl-muted">Не удалось загрузить. Попробуй ещё раз.</div>}
        {wallet && (kind === 'chest'
          ? <ChestPanel wallet={wallet} onChanged={changed} />
          : <DailyBonusPanel wallet={wallet} onChanged={changed} />)}
        <button type="button" className="wl-btn wl-btn-ghost" style={{ marginTop: 10 }} onClick={onClose}>Закрыть</button>
      </div>
    </div>,
    document.body,
  );
}
