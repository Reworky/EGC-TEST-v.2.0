import { rub, rubToUnits } from '../utils/rub';
import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { useSearchParams, useNavigate } from 'react-router-dom';
import { getWallet, claimDailyBonus, openChest, getTonQuote, withdrawRub, withdrawTon, getWithdrawals, cancelReward, confirmPhone, invalidateCache, getStarsInvoiceLink, getStarsPrices, requestAdWatch, restoreStreakByAd } from '../api/client';
import { openStarsInvoice } from '../utils/stars';
import chestRegularImg from '../assets/chests/regular.webp';
import chestPremiumImg from '../assets/chests/premium.webp';
import { RANKS_DATA, getLevelFromXp } from '../data/ranks';
import BackButton from '../components/BackButton';
import AnimatedNumber from '../components/AnimatedNumber';
import AdRewardCard from '../components/AdRewardCard';
import RewardAdButton from '../components/RewardAdButton';
import { useAdsgram } from '../hooks/useAdsgram';
import PayoutFeedCard from '../components/PayoutFeedCard';
import DailyTasksCard from '../components/DailyTasksCard';
import { useParticles } from '../components/ParticlesContext';
import { errorText } from '../utils/errorText';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import { peekSaved, save } from '../utils/savedData';
import './QuestsPage.css';
import './ShopPage.css';
import './ReferralsPage.css';
import './WalletPage.css';

const MIN_WITHDRAWAL = 5000;
const estimateRub = (coins, ratio) => (+(coins * ratio / 100 / 100).toFixed(1)).toLocaleString('ru-RU');
const codesMissing = w => w.withdrawalCodesNeed > 0 && w.withdrawalCodesHave < w.withdrawalCodesNeed;

// Сколько ждать до вывода: меньше суток - точно в часах, иначе в днях (бэкенд отдаёт и то и другое).
function withdrawalWaitText(w) {
  if (w.withdrawalHoursLeft > 0 && w.withdrawalHoursLeft < 24) return `${w.withdrawalHoursLeft} ч.`;
  return `${w.withdrawalDaysLeft} ${ruPlural(w.withdrawalDaysLeft, 'день', 'дня', 'дней')}`;
}

function ruPlural(n, one, few, many) {
  const m100 = n % 100, m10 = n % 10;
  if (m100 >= 11 && m100 <= 14) return many;
  if (m10 === 1) return one;
  if (m10 >= 2 && m10 <= 4) return few;
  return many;
}

const STATUS_LABELS = {
  PENDING: <><i className="ti ti-clock"></i> Ожидает</>,
  IN_PROGRESS: <><i className="ti ti-clock"></i> В обработке</>,
  APPROVED: <><i className="ti ti-circle-check"></i> Выплачено</>,
  REJECTED: <><i className="ti ti-circle-x"></i> Отклонено</>,
  CANCELLED: <><i className="ti ti-circle-x"></i> Отменено</>,
};

// Запасной вариант на случай недоступности /api/stars/prices — реальная цена подтягивается через
// getStarsPrices() в BalanceView (см. chestRerollPrice), не отсюда.
const CHEST_REROLL_STARS_PRICE = 15;

const CHEST_PRIZES = [
  { label: '🎉 500 EXC (джекпот)', chance: '2%' },
  { label: '🎟️ Билет колеса фортуны', chance: '8%' },
  { label: '✨ 150-250 EXC', chance: '25%' },
  { label: '🪙 75-125 EXC', chance: '65%' },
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

function RanksModal({ currentXp, onClose }) {
  const currentLevel = getLevelFromXp(currentXp);

  // Блокируем скролл фоновой страницы, пока открыта модалка, и убираем
  // backdrop-filter (см. тот же фикс в ProfilePage.jsx/RanksModal) — на iOS
  // WebView блюр поверх фикс-оверлея дёргает скролл списка внутри.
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
        <div className="fund-modal-title">📊 Все ранги</div>
        {RANKS_DATA.map(r => (
          <p key={r.number} className="fund-modal-text" style={r.number === currentLevel ? { color: '#a78bfa', fontWeight: 600 } : undefined}>
            {r.number === currentLevel ? '▶️ ' : ''}{r.number}. {r.name} — от {r.minXp.toLocaleString('ru-RU')} XP,
            +{r.bonus}% к наградам, лимит {r.limit.toLocaleString('ru-RU')} EXC/мес
          </p>
        ))}
        <p className="fund-modal-text" style={{ opacity: 0.6 }}>Лимит растёт с опытом и не сбрасывается.</p>
        <button className="fund-modal-close" onClick={onClose}>Понятно</button>
      </div>
    </div>
  );
}

// Спонсорский баланс показываем только когда он включён и сервер новой версии (sponsorApi): иначе старый бот проигнорировал бы флаг sponsor и вывел с игрового баланса
function sponsorUiOn(wallet) {
  return !!wallet && wallet.sponsorBalanceEnabled === true && (wallet.sponsorApi || 0) >= 1;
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
const WITHDRAW_NO_ANSWER = 'Не получили ответ. Прежде чем повторять, проверь «Мои заявки».';

function BalanceView({ wallet, onChanged, onRefresh, highlightChest, onWithdraw }) {
  const [busy, setBusy] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [refreshFailed, setRefreshFailed] = useState(false);
  const [message, setMessage] = useState(null);
  const [messageOk, setMessageOk] = useState(false);
  const [bonusAd, setBonusAd] = useState(false);
  const [chestBusy, setChestBusy] = useState(false);
  const [chestMessage, setChestMessage] = useState(null);
  const [chestMessageOk, setChestMessageOk] = useState(false);
  const [rerollBusy, setRerollBusy] = useState(false);
  const [rerollMessage, setRerollMessage] = useState(null);
  const [rerollMessageOk, setRerollMessageOk] = useState(false);
  const [showRanks, setShowRanks] = useState(false);
  const [showChestPrizes, setShowChestPrizes] = useState(false);
  const [chestPulse, setChestPulse] = useState(false);
  const [chestRerollPrice, setChestRerollPrice] = useState(CHEST_REROLL_STARS_PRICE);
  const chestRef = useRef(null);
  const bonusRef = useRef(null);
  // Бонус, сундук и реклама свёрнуты (03.12.2026): открываются нажатием на строку
  const [open, setOpen] = useState(() => (highlightChest ? { chest: true } : {}));
  const toggle = key => setOpen(o => ({ ...o, [key]: !o[key] }));
  const scrollTo = (ref, key) => {
    if (key) setOpen(o => ({ ...o, [key]: true }));
    setTimeout(() => ref.current?.scrollIntoView({ behavior: 'smooth', block: 'center' }), 50);
  };
  const playParticles = useParticles();
  const navigate = useNavigate();

  // Переход из бота по ссылке "Сундук дня" (?section=chest) — скроллим к карточке и подсвечиваем
  // её, вместо того чтобы открывать сундук прямо в чате бота (запрошено 2026-09-15).
  useEffect(() => {
    if (!highlightChest || !chestRef.current) return;
    setOpen(o => ({ ...o, chest: true }));
    chestRef.current.scrollIntoView({ behavior: 'smooth', block: 'center' });
    setChestPulse(true);
    const t = setTimeout(() => setChestPulse(false), 2200);
    return () => clearTimeout(t);
  }, [highlightChest]);

  // Реальная цена — из каталога STARS_ITEMS на бэкенде (см. StarsController "/api/stars/prices"),
  // CHEST_REROLL_STARS_PRICE ниже — только запасной вариант на случай недоступности запроса, чтобы
  // цена в мини-аппе не могла молча разъехаться с тем, что реально спишет инвойс (найдено при аудите
  // Stars-покупок, 2026-09-19).
  useEffect(() => {
    getStarsPrices().then(p => { if (p.CHEST_REROLL) setChestRerollPrice(p.CHEST_REROLL); }).catch(() => {});
  }, []);

  // Ручное обновление баланса: сбрасываем кэш кошелька (TTL 60 с) и перезапрашиваем, чтобы увидеть
  // начисления, пришедшие вне мини-аппа (одобренный квест, бонус из бота), не выходя из раздела.
  async function handleRefresh() {
    if (refreshing) return;
    setRefreshing(true);
    setRefreshFailed(false);
    try {
      await onRefresh();
    } catch {
      setRefreshFailed(true);
    } finally {
      setRefreshing(false);
    }
  }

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

  const ratio = wallet.withdrawalRatioPercent ?? wallet.healthRatioPercent;
  const showRubles = sponsorUiOn(wallet);
  // Карточка рублей видна, когда есть рубли или ожидаемое начисление (03.12.2026, «Два кошелька»)
  const rublesCard = showRubles && (wallet.sponsorCoins > 0 || wallet.sponsorPendingExcash > 0);
  const restoreOffered = wallet.dailyBonusAvailable && wallet.restorableStreakDays > 0;
  const limitPct = wallet.monthlyWithdrawalLimit > 0 ? Math.min(100, Math.round(wallet.remainingWithdrawalLimit * 100 / wallet.monthlyWithdrawalLimit)) : 0;

  return (
    <>
      <div className="wl-pockets-head">
        <span>Твой баланс</span>
        <button type="button" className={`w-refresh-btn wl-refresh${refreshing ? ' spinning' : ''}`}
          onClick={handleRefresh} disabled={refreshing} aria-label="Обновить баланс" title="Обновить баланс">
          <i className="ti ti-refresh" />
        </button>
      </div>
      {refreshFailed && <div className="wl-error wl-pockets-error">Не удалось обновить. Попробуйте ещё раз.</div>}

      {/* ── EXC ── */}
      <div className="wl-pocket wl-pocket-exc">
        <div className="wl-pocket-top">
          <span className="wl-coin">E</span>
          <div className="wl-grow">
            <div className="wl-pocket-label">EXC</div>
            <div className="wl-pocket-sum"><AnimatedNumber value={wallet.coins} flashColor="#F5A623" /><small>EXC</small></div>
          </div>
          <div className="wl-pocket-side">
            <span>при выводе</span>
            <b>≈ {estimateRub(wallet.coins, ratio)} ₽</b>
          </div>
        </div>
        {wallet.partnerCompare && wallet.withdrawalRatioPercent != null && wallet.withdrawalRatioPercent < 100 && (
          <div className="wl-vio">🤝 Партнёр: 100%{wallet.coins * (100 - wallet.withdrawalRatioPercent) / 100 / 100 >= 1 ? ` → ≈ ${Math.round(wallet.coins / 100).toLocaleString('ru-RU')} ₽` : ''}</div>
        )}
        {(wallet.withdrawalQuestsLeft > 0 || wallet.withdrawalDaysLeft > 0) && (
          <div className="wl-vio">
            {wallet.withdrawalQuestsLeft > 0
              ? `🔓 До вывода: квесты ${3 - wallet.withdrawalQuestsLeft}/3${wallet.withdrawalDaysLeft > 0 ? ` · ещё ${withdrawalWaitText(wallet)}` : ''}`
              : `🔓 Вывод откроется сам через ${withdrawalWaitText(wallet)}`}
          </div>
        )}
        {codesMissing(wallet) && (
          <div className="wl-vio">🔑 Для вывода нужны коды дня: {wallet.withdrawalCodesHave} из {wallet.withdrawalCodesNeed}</div>
        )}
        {wallet.coins < MIN_WITHDRAWAL ? (
          <>
            <div className="wl-pocket-row"><span>До вывода</span><span>ещё {(MIN_WITHDRAWAL - wallet.coins).toLocaleString('ru-RU')} EXC</span></div>
            <div className="wl-bar wl-bar-gold"><i style={{ width: `${Math.max(2, Math.round(wallet.coins * 100 / MIN_WITHDRAWAL))}%` }} /></div>
          </>
        ) : (
          <>
            <div className="wl-pocket-row">
              <span>Лимит месяца · <button type="button" className="wl-link" onClick={() => setShowRanks(true)}>Ранги ›</button></span>
              <span>{wallet.remainingWithdrawalLimit.toLocaleString('ru-RU')} из {wallet.monthlyWithdrawalLimit.toLocaleString('ru-RU')}</span>
            </div>
            <div className="wl-bar wl-bar-gold"><i style={{ width: `${Math.max(2, limitPct)}%` }} /></div>
          </>
        )}
        <div className="wl-pocket-btns">
          <button type="button" className="wl-btn wl-btn-gold" onClick={() => onWithdraw(false)}>Вывести</button>
          <button type="button" className="wl-btn wl-btn-ghost" onClick={() => navigate('/quests')}>Заработать</button>
        </div>
      </div>

      {/* ── Рубли ── */}
      {rublesCard && (
        <div className="wl-pocket wl-pocket-rub">
          <div className="wl-pocket-top">
            <span className="wl-coin wl-coin-rub">₽</span>
            <div className="wl-grow">
              <div className="wl-pocket-label">Рубли</div>
              <div className="wl-pocket-sum">{rub(wallet.sponsorCoins)}</div>
            </div>
          </div>
          {wallet.sponsorPendingExcash > 0 && (
            <div className="wl-vio">⏳ Ждёт подтверждения банка: +{rub(wallet.sponsorPendingExcash)}</div>
          )}
          <div className="wl-pocket-btns">
            <button type="button" className="wl-btn wl-btn-vio" disabled={wallet.sponsorCoins < MIN_WITHDRAWAL} onClick={() => onWithdraw(true)}>
              {wallet.sponsorCoins < MIN_WITHDRAWAL ? `От ${rub(MIN_WITHDRAWAL)}` : 'Вывести'}
            </button>
            <button type="button" className="wl-btn wl-btn-ghost" onClick={() => navigate('/quests?section=sponsored')}>Заработать</button>
          </div>
        </div>
      )}

      <div ref={bonusRef} className="wl-card wl-fold">
        <FoldHead icon="🎁" title="Ежедневный бонус" open={!!open.bonus} onClick={() => toggle('bonus')}
          badge={restoreOffered ? 'Серия прервалась' : wallet.dailyBonusAvailable ? 'Доступен' : null}
          sub={restoreOffered
            ? `Серия ${wallet.restorableStreakDays} дн. прервалась`
            : wallet.dailyBonusAvailable
              ? `Серия ${wallet.streakDays} дн. · +${wallet.nextDailyBonusExc} EXC`
              : `Получено · завтра +${wallet.nextDailyBonusExc} EXC`} />
        {open.bonus && (
        <div className="wl-fold-body">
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
        )}
      </div>

      <div ref={chestRef} className={`wl-card wl-fold${chestPulse ? ' chest-pulse' : ''}`}>
        <FoldHead img={wallet.egcPass ? chestPremiumImg : chestRegularImg} imgDim={!wallet.chestAvailable}
          title={wallet.egcPass ? 'Улучшенный сундук дня' : 'Сундук дня'} open={!!open.chest} onClick={() => toggle('chest')}
          badge={wallet.chestAvailable ? 'Доступен' : null}
          sub={wallet.chestAvailable ? (wallet.egcPass ? 'Бесплатно по EGC Pass' : 'Бесплатно раз в сутки') : 'Открыт. Новый — завтра.'} />
        {open.chest && (
        <div className="wl-fold-body">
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
        </div>
        )}
      </div>

      <DailyTasksCard
        refreshKey={`${wallet.coins}-${wallet.dailyBonusAvailable}-${wallet.chestAvailable}`}
        onClaimed={onChanged}
        onBonus={() => scrollTo(bonusRef, 'bonus')}
        onChest={() => scrollTo(chestRef, 'chest')}
      />

      <div className="wl-card wl-fold">
        <FoldHead icon="🎬" title="Халявные EXC" sub="Смотри рекламу и получай EXC" open={!!open.ads} onClick={() => toggle('ads')} />
        {open.ads && (
          <div className="wl-fold-body wl-fold-ads">
            <AdRewardCard placement="wallet" onRewarded={onChanged} />
          </div>
        )}
      </div>

      <PayoutFeedCard />

      {showRanks && <RanksModal currentXp={wallet.xp} onClose={() => setShowRanks(false)} />}
      {showChestPrizes && <ChestPrizesModal price={chestRerollPrice} onClose={() => setShowChestPrizes(false)} />}
    </>
  );
}

/** Заголовок свёрнутого раздела кошелька: нажатие раскрывает и сворачивает. badge - что-то ждёт игрока. */
function FoldHead({ icon, img, imgDim, title, sub, badge, open, onClick }) {
  return (
    <button type="button" className="wl-fold-head" aria-expanded={open} onClick={onClick}>
      {img ? <img className="wl-fold-img" src={img} alt="" style={{ opacity: imgDim ? 0.4 : 1 }} /> : <span className="wl-fold-icon">{icon}</span>}
      <span className="wl-grow">
        <b>{title}</b>
        <span className="wl-muted">{sub}</span>
      </span>
      {badge && <span className="wl-fold-badge">{badge}</span>}
      <i className={`wl-fold-chev${open ? ' open' : ''}`}>›</i>
    </button>
  );
}

// Поле суммы -> единицы сервера (0 - введено не число): рубли принимаем с запятой или точкой, EXC только целые
function parseAmount(value, sponsor) {
  if (sponsor) return rubToUnits(value);
  const digits = String(value).replace(/\s/g, '');
  return /^\d+$/.test(digits) ? Number(digits) : 0;
}

/** Нижнее окно подтверждения: те же стили, что у окна покупки в магазине. */
function WalletSheet({ title, busy = false, onClose, children }) {
  const close = () => { if (!busy) onClose(); };
  useTelegramBack(true, close);
  return createPortal(
    <div className="sheet-overlay" onClick={close}>
      <div className="sheet" role="dialog" aria-label={title} onClick={e => e.stopPropagation()}>
        <div className="sheet-title">{title}</div>
        {children}
      </div>
    </div>,
    document.body,
  );
}

function WithdrawForm({ wallet, onDone, sponsor, method }) {
  const ton = method === 'ton';
  const [amount, setAmount] = useState('');
  const [destination, setDestination] = useState('');
  const [quote, setQuote] = useState(null);
  const [message, setMessage] = useState(null);
  const [confirm, setConfirm] = useState(false);
  const [busy, setBusy] = useState(false);
  const [sheetError, setSheetError] = useState(null);
  // Ответа не было: заявка могла создаться, повторную отправку из этого окна не даём
  const [unknown, setUnknown] = useState(false);
  const sending = useRef(false);

  const amt = parseAmount(amount, sponsor);
  // Рубли выводят только целыми: «Всё» оставляет копейки на балансе
  const max = Math.max(0, sponsor ? wallet.sponsorCoins - wallet.sponsorCoins % 100 : Math.min(wallet.coins, wallet.remainingWithdrawalLimit));
  const ratio = wallet.withdrawalRatioPercent ?? wallet.healthRatioPercent;

  useEffect(() => {
    if (amt < 1) return undefined;
    // alive: ответ на прежнюю сумму не должен заменить расчёт для новой
    let alive = true;
    const timer = setTimeout(() => {
      getTonQuote(amt, !!sponsor).then(q => { if (alive) setQuote({ ...q, amt }); }).catch(() => {});
    }, 400);
    return () => { alive = false; clearTimeout(timer); };
  }, [amt, sponsor]);

  // Точную сумму в рублях считает сервер; пока ответа нет - та же формула на месте (рубли сервер округляет до целых)
  const exact = quote && quote.amt === amt && typeof quote.rubles === 'number' ? quote : null;
  const rubles = exact ? exact.rubles : sponsor ? Math.round(amt / 100) : Math.round(amt * ratio / 100 / 100);
  const gram = exact ? `≈ ${exact.tonAmount} GRAM${exact.usingFallback ? ' (курс приблизительный)' : ''}` : null;

  function problem() {
    if (!amt) return 'Введите сумму числом.';
    if (amt < MIN_WITHDRAWAL) return sponsor ? 'Минимум для вывода: 50 ₽.' : 'Минимальная сумма вывода — 5 000 EXC.';
    if (sponsor && amt % 100 !== 0) return 'Выводим только целые рубли. Копейки останутся на балансе.';
    if (sponsor && amt > wallet.sponsorCoins) return `Недостаточно баланса. Доступно: ${rub(wallet.sponsorCoins)}.`;
    if (!sponsor && amt > wallet.coins) return `Недостаточно EXC. Баланс: ${wallet.coins.toLocaleString('ru-RU')} EXC.`;
    if (!sponsor && amt > wallet.remainingWithdrawalLimit) return `Превышен месячный лимит. Доступно: ${wallet.remainingWithdrawalLimit.toLocaleString('ru-RU')} EXC.`;
    const dest = destination.trim();
    if (ton && (dest.length < 20 || dest.includes(' '))) return 'Проверьте адрес TON-кошелька (UQ... или EQ...).';
    if (!ton && dest.length < 6) return 'Укажите банк и номер телефона.';
    return null;
  }

  function handleContinue() {
    const text = problem();
    setMessage(text);
    if (text) return;
    setSheetError(null);
    setUnknown(false);
    setConfirm(true);
  }

  async function handleSubmit() {
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setSheetError(null);
    try {
      const res = await (ton ? withdrawTon : withdrawRub)(amt, destination.trim(), !!sponsor);
      if (res.success) {
        setConfirm(false);
        setAmount('');
        setDestination('');
        onDone(res.message);
      } else {
        setSheetError(res.message);
      }
    } catch (e) {
      setUnknown(true);
      setSheetError(errorText(e, WITHDRAW_NO_ANSWER));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  const spent = sponsor ? rub(amt) : `${amt.toLocaleString('ru-RU')} EXC`;

  return (
    <div className="wl-form">
      <div className="wl-input">
        <input type="text" inputMode="numeric" value={amount} aria-label="Сумма"
          placeholder={sponsor ? 'Сколько рублей вывести' : 'Сумма в EXC'}
          onChange={e => { setAmount(e.target.value); setMessage(null); }} />
        <button type="button" className="wl-all" disabled={!max}
          onClick={() => { setAmount(String(sponsor ? max / 100 : max)); setMessage(null); }}>Всё</button>
      </div>
      {amt > 0 && (
        <div className="wl-get">
          <span>Получишь{ton && gram ? ` ${gram}` : ''}</span>
          <b>≈ {rubles.toLocaleString('ru-RU')} ₽</b>
        </div>
      )}
      <div className="wl-hint">
        {!sponsor && wallet.partnerCompare && wallet.withdrawalRatioPercent != null && wallet.withdrawalRatioPercent < 100 && (
          <>🤝 Партнёр: 100%{amt > 0 ? ` → ≈ ${Math.round(amt / 100).toLocaleString('ru-RU')} ₽` : ''} · </>
        )}
        {sponsor ? 'целые рубли · мин. 50 ₽, без лимита' : `курс ${ratio}% · мин. 5 000 EXC`}
      </div>
      <div className="wl-input">
        <input type="text" value={destination} autoCapitalize="none" autoCorrect="off" aria-label={ton ? 'Адрес кошелька' : 'Реквизиты'}
          placeholder={ton ? 'Адрес TON-кошелька (UQ... / EQ...)' : 'Банк и номер телефона'}
          onChange={e => { setDestination(e.target.value); setMessage(null); }} />
      </div>
      {ton && (
        <a className="wl-link wl-tonlink" href="https://t.me/wallet/start?startapp=ref-3-PaQlujnvUGU" target="_blank" rel="noreferrer">💎 Открыть Telegram Wallet ›</a>
      )}
      <button type="button" className="wl-btn" onClick={handleContinue}>Продолжить</button>
      {message && <div className="quest-message">{message}</div>}

      {confirm && (
        <WalletSheet title="Проверь заявку" busy={busy} onClose={() => setConfirm(false)}>
          <div className="wl-kv"><span>Спишется</span><span>{spent}</span></div>
          <div className="wl-kv"><span>Получишь</span><span className="wl-green">≈ {rubles.toLocaleString('ru-RU')} ₽{ton && gram ? ` (${gram})` : ''}</span></div>
          <div className="wl-kv"><span>Куда</span><span>{destination.trim()}</span></div>
          <p className="sheet-hint">1 заявка в сутки. Отменить можно, пока она в статусе «Ожидает».</p>
          {sheetError && <div className="quest-message sheet-error">{sheetError}</div>}
          {!unknown && (
            <button type="button" className="wl-btn wl-btn-gold" disabled={busy} onClick={handleSubmit}>{busy ? 'Секунду...' : 'Отправить заявку'}</button>
          )}
          <button type="button" className="wl-btn wl-btn-ghost" disabled={busy} onClick={() => setConfirm(false)}>{unknown ? 'Закрыть' : 'Изменить'}</button>
        </WalletSheet>
      )}
    </div>
  );
}

function PhoneGate({ onConfirmed, again }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);

  function handleRequest() {
    const tg = window.Telegram?.WebApp;
    if (!tg?.requestContact) {
      setError('Обновите Telegram до версии 6.9 или выше.');
      return;
    }
    setBusy(true);
    setError(null);
    try {
      tg.requestContact((ok, event) => {
        if (!ok) {
          setBusy(false);
          setError('Без номера вывод недоступен.');
          return;
        }
        // Номер приходит боту от самого Telegram; приложению его не передаём (сервер берёт только номер, сохранённый ботом).
        // Бот получает контакт не мгновенно, поэтому проверяем несколько раз.
        let tries = 0;
        const check = () => {
          tries += 1;
          confirmPhone()
            .then(res => {
              if (res.success) { setBusy(false); onConfirmed(); }
              else if (tries < 8) setTimeout(check, 1200);
              else { setBusy(false); setError(res.message); }
            })
            .catch(() => {
              if (tries < 8) setTimeout(check, 1200);
              else { setBusy(false); setError('Ошибка сети. Попробуйте ещё раз.'); }
            });
        };
        check();
      });
    } catch (e) {
      setBusy(false);
      setError('Не удалось запросить номер. Попробуйте ещё раз.');
    }
  }

  return (
    <div className="ref-link-card" style={{ margin: '16px', textAlign: 'center' }}>
      <div style={{ fontSize: 40, marginBottom: 12 }}>📱</div>
      <div className="ref-link-label">{again ? 'Подтверди номер ещё раз' : 'Подтверждение телефона'}</div>
      <p className="shop-desc">
        {again
          ? 'Мы усилили проверку страны. Это нужно сделать один раз.'
          : 'Нужно для вывода, один раз. По номеру определяется страна.'}
      </p>
      <button className="quest-btn" disabled={busy} onClick={handleRequest}>
        {busy ? 'Ожидание Telegram...' : '📲 Подтвердить номер'}
      </button>
      {error && <div className="quest-message" style={{ marginTop: 10 }}>{error}</div>}
    </div>
  );
}

function WithdrawView({ wallet, onChanged, initialSponsor }) {
  const navigate = useNavigate();
  const [method, setMethod] = useState('rub');
  const uiOn = sponsorUiOn(wallet);
  const canSponsor = uiOn && wallet.sponsorCoins > 0;
  const [source, setSource] = useState(initialSponsor && canSponsor ? 'sponsor' : 'game');
  const sponsor = canSponsor && source === 'sponsor';
  const sponsorEmpty = uiOn && !canSponsor && source === 'sponsor';
  const [phoneConfirmed, setPhoneConfirmed] = useState(wallet.phoneConfirmed);
  // Подтверждение заявки держим здесь: после вывода всех рублей форма исчезает вместе со своими сообщениями
  const [done, setDone] = useState(null);
  const doneRef = useRef(null);
  useEffect(() => { if (done) doneRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' }); }, [done]);
  function handleDone(text) {
    setDone(text);
    onChanged();
  }

  // 06.12.2026 (владелец): рубли выводятся без телефона, 3 дней, квестов и кодов дня (остаются минимум и подписка на канал) - закрыт только вывод EXC.
  // Если у игрока есть рубли, выбор «Откуда» показываем и на закрытом экране, чтобы можно было перейти к рублям.
  const sourcePicker = uiOn && canSponsor && (
    <div className="wl-form">
      <div className="wl-label">Откуда</div>
      <div className="wl-pick">
        <Option active={source === 'game'} title="EXC" sub={wallet.coins.toLocaleString('ru-RU')} onClick={() => { setSource('game'); setDone(null); }} />
        <Option active={source === 'sponsor'} title="Рубли" sub={rub(wallet.sponsorCoins)} onClick={() => { setSource('sponsor'); setDone(null); }} />
      </div>
    </div>
  );

  if (!phoneConfirmed && !sponsor) {
    return (
      <>
        {sourcePicker}
        <PhoneGate again={wallet.phoneReconfirm} onConfirmed={() => { setPhoneConfirmed(true); onChanged(); }} />
      </>
    );
  }

  const sponsorUpsell = wallet.sponsoredPrizeRub > 0 && (
    <button type="button" className="wl-card wl-upsell" onClick={() => navigate('/quests?section=sponsored')}>
      <span>💎 До <b>{wallet.sponsoredPrizeRub.toLocaleString('ru-RU')} ₽</b> за спонсорские квесты</span>
      <span className="wl-link">Открыть ›</span>
    </button>
  );

  // Пока вывод EXC закрыт, сервер не примет заявку в EXC: вместо формы показываем, что осталось (рубли это не касается)
  if (!sponsor && (wallet.withdrawalQuestsLeft > 0 || wallet.withdrawalDaysLeft > 0 || codesMissing(wallet))) {
    const hoursOnly = wallet.withdrawalHoursLeft > 0 && wallet.withdrawalHoursLeft < 24;
    return (
      <>
        {sourcePicker}
        <div className="wl-hero">
          <div className="wl-lock-title">🔒 Вывод пока закрыт</div>
          {wallet.withdrawalQuestsLeft > 0 && (
            <LockRow label="Квесты" value={`${3 - wallet.withdrawalQuestsLeft} из 3`} done={3 - wallet.withdrawalQuestsLeft} total={3} />
          )}
          {wallet.withdrawalDaysLeft > 0 && (
            hoursOnly
              ? <LockRow label="Дней после регистрации" value={`ещё ${wallet.withdrawalHoursLeft} ч.`} done={72 - wallet.withdrawalHoursLeft} total={72} />
              : <LockRow label="Дней после регистрации" value={`${Math.max(0, 3 - wallet.withdrawalDaysLeft)} из 3`} done={3 - wallet.withdrawalDaysLeft} total={3} />
          )}
          {codesMissing(wallet) && (
            <LockRow label="Коды дня" value={`${wallet.withdrawalCodesHave} из ${wallet.withdrawalCodesNeed}`} done={wallet.withdrawalCodesHave} total={wallet.withdrawalCodesNeed} />
          )}
          <button type="button" className="wl-btn wl-btn-gold" onClick={() => navigate('/quests')}>К квестам</button>
        </div>
        {sponsorUpsell}
        <PayoutFeedCard />
      </>
    );
  }

  return (
    <>
      {done && (
        <div ref={doneRef} className="reward-pop" role="status" style={{ margin: '10px 16px' }}>✅ {done}</div>
      )}
      <div className="wl-form">
        {uiOn && (
          <>
            <div className="wl-label">Откуда</div>
            <div className="wl-pick">
              <Option active={source === 'game'} title="EXC" sub={wallet.coins.toLocaleString('ru-RU')} onClick={() => { setSource('game'); setDone(null); }} />
              <Option active={source === 'sponsor'} title="Рубли" sub={rub(wallet.sponsorCoins)} onClick={() => { setSource('sponsor'); setDone(null); }} />
            </div>
          </>
        )}
        {!sponsorEmpty && (
          <>
            <div className="wl-label">Куда</div>
            <div className="wl-pick">
              <Option active={method === 'rub'} title="На карту" sub="СБП, любой банк" onClick={() => setMethod('rub')} />
              <Option active={method === 'ton'} title="GRAM" sub="кошелёк TON" onClick={() => setMethod('ton')} />
            </div>
          </>
        )}
      </div>
      {sponsorEmpty ? !done && (
        <div className="wl-card" style={{ textAlign: 'center' }}>
          <b>На балансе пока 0 ₽</b>
          <div className="wl-muted">Даётся за спонсорские квесты. Вывод 100%, без лимитов.</div>
          <button type="button" className="wl-btn" onClick={() => navigate('/quests?section=sponsored')}>🎯 Спонсорские квесты</button>
        </div>
      ) : (
        <WithdrawForm key={`${source}-${method}`} wallet={wallet} onDone={handleDone} sponsor={sponsor} method={method} />
      )}
      {sponsorUpsell}
      <PayoutFeedCard />
    </>
  );
}

function Option({ active, title, sub, onClick }) {
  return (
    <button type="button" className={`wl-opt${active ? ' active' : ''}`} aria-pressed={active} onClick={onClick}>
      <b>{title}</b><span>{sub}</span>
    </button>
  );
}

function LockRow({ label, value, done, total }) {
  return (
    <>
      <div className="wl-row wl-lock-row"><span className="wl-grow">{label}</span><b>{value}</b></div>
      <div className="wl-bar"><i style={{ width: `${Math.min(100, Math.max(2, Math.round(done * 100 / total)))}%` }} /></div>
    </>
  );
}

// Реквизиты в списке показываем сокращённо: номер телефона - последние 4 цифры, адрес кошелька - края
function maskDetails(method, details) {
  if (!details) return '';
  if (method === 'Telegram Stars') return details;
  if (method !== 'Рубли') return details.length > 12 ? `${details.slice(0, 4)}…${details.slice(-4)}` : details;
  return details.replace(/\+?\d[\d\s()-]{5,}\d/g, number => {
    const tail = number.replace(/\D/g, '').slice(-4);
    return `••• ${tail.slice(0, 2)}-${tail.slice(2)}`;
  });
}

// Список заявок с прошлого открытия вкладки: только в памяти, на телефон не пишем
let lastWithdrawals = null;

function MyWithdrawalsView({ onWalletChanged }) {
  const [items, setItems] = useState(lastWithdrawals);
  // Пока список не обновлён, об этом говорим: иначе после сбоя вывода игрок не увидит новую заявку и отправит повтор
  const [fresh, setFresh] = useState(false);
  const [error, setError] = useState(null);
  const [busyId, setBusyId] = useState(null);
  const [cancelError, setCancelError] = useState(null); // { id, text }
  const [asking, setAsking] = useState(null); // заявка, отмену которой подтверждаем

  function reload() {
    setError(null);
    setFresh(false);
    getWithdrawals()
      .then(list => { lastWithdrawals = list; setItems(list); setFresh(true); })
      .catch(() => setError(lastWithdrawals ? 'Список не обновился.' : 'Не удалось загрузить заявки.'));
  }

  useEffect(() => { reload(); }, []);

  async function handleCancel(id) {
    setBusyId(id);
    setCancelError(null);
    try {
      const res = await cancelReward(id);
      if (!res.success) setCancelError({ id, text: res.message });
      // Статус мог измениться и при отказе (заявку уже взяли в работу)
      reload();
      onWalletChanged?.();
    } catch (e) {
      setCancelError({ id, text: errorText(e, 'Не получили ответ. Обнови список, прежде чем повторять.') });
    } finally {
      setBusyId(null);
    }
  }

  const status = error
    ? <LoadFailed text={error} onRetry={reload} />
    : !fresh && items !== null && <div className="w-updating" role="status">Обновляем список…</div>;

  if (items === null) return error ? status : <div className="w-sk"><Skeleton count={3} /></div>;
  if (items.length === 0) return <>{status}<div className="page-center">📭 {fresh ? 'У вас ещё нет заявок на вывод EXC.' : 'Раньше заявок не было.'}</div></>;

  return (
    <div className="category-section" style={{ padding: '12px 16px', display: 'flex', flexDirection: 'column', gap: 12 }}>
      {status}
      {items.map(r => (
        <div key={r.id} className="wl-card wl-request">
          <div className="wl-row">
            <b className="wl-grow">{r.fromSponsor ? '💎 ' : ''}В-{r.displayId} · {r.method === 'Рубли' ? 'На карту' : r.method}</b>
            <b className="wl-amount">{withdrawalAmount(r)}</b>
          </div>
          <div className="wl-muted wl-details">
            {[r.rubles != null && `≈ ${r.rubles.toLocaleString('ru-RU')} ₽`, maskDetails(r.method, r.details)].filter(Boolean).join(' · ')}
          </div>
          <div className="wl-row wl-muted wl-state">
            <span className="wl-grow">{STATUS_LABELS[r.status] || r.status}</span>
            <span>{r.createdAt}</span>
          </div>
          {r.status === 'REJECTED' && r.adminComment && (
            <div className="quest-mod-comment"><p>{r.adminComment}</p></div>
          )}
          {r.status === 'PENDING' && (
            <button type="button" className="wl-btn wl-btn-ghost wl-btn-danger" disabled={busyId === r.id} onClick={() => setAsking(r)}>
              {busyId === r.id ? 'Секунду...' : 'Отменить заявку'}
            </button>
          )}
          {cancelError?.id === r.id && <div className="quest-message">{cancelError.text}</div>}
        </div>
      ))}
      {asking && (
        <WalletSheet title={`Отменить заявку В-${asking.displayId}?`} onClose={() => setAsking(null)}>
          <p className="sheet-hint">{withdrawalAmount(asking)} вернутся на баланс.</p>
          <button type="button" className="wl-btn wl-btn-red" onClick={() => { const id = asking.id; setAsking(null); handleCancel(id); }}>Отменить заявку</button>
          <button type="button" className="wl-btn wl-btn-ghost" onClick={() => setAsking(null)}>Оставить</button>
        </WalletSheet>
      )}
    </div>
  );
}

const withdrawalAmount = r => (r.fromSponsor ? rub(r.amountExc) : `${r.amountExc.toLocaleString('ru-RU')} EXC`);

// На телефоне держим только то, что нужно для первой карточки баланса: ни рублей, ни телефона, ни доступности действий
const SAVED_WALLET_FIELDS = ['coins', 'healthRatioPercent', 'withdrawalRatioPercent'];
const rememberWallet = w => save('walletView', Object.fromEntries(SAVED_WALLET_FIELDS.map(f => [f, w[f]])));

/** Пока нет свежего ответа: прошлый баланс без кнопок и заготовки вместо остального. */
function WalletPlaceholder({ saved, failed }) {
  const ratio = saved?.withdrawalRatioPercent ?? saved?.healthRatioPercent;
  return (
    <>
      {saved?.coins != null && (
        <>
          <div className="wl-pockets-head"><span>Твой баланс{failed ? ' (сохранённый)' : ' · обновляем…'}</span></div>
          <div className="wl-pocket wl-pocket-exc">
            <div className="wl-pocket-top">
              <span className="wl-coin">E</span>
              <div className="wl-grow">
                <div className="wl-pocket-label">EXC</div>
                <div className="wl-pocket-sum">{saved.coins.toLocaleString('ru-RU')}<small>EXC</small></div>
              </div>
              {ratio != null && (
                <div className="wl-pocket-side"><span>при выводе</span><b>≈ {estimateRub(saved.coins, ratio)} ₽</b></div>
              )}
            </div>
          </div>
        </>
      )}
      {!failed && <div className="w-sk"><Skeleton count={3} /></div>}
    </>
  );
}

export default function WalletPage() {
  // ?section=withdraw - переход сразу на вкладку вывода (кнопка «Вывести» в профиле)
  const [view, setView] = useState(() => new URLSearchParams(window.location.search).get('section') === 'withdraw' ? 'withdraw' : 'balance');
  const [sponsorFirst, setSponsorFirst] = useState(false);
  const [wallet, setWallet] = useState(null);
  const [error, setError] = useState(null);
  // Баланс с прошлого раза (кошелька или профиля) показываем сразу, пока идёт запрос
  const [saved] = useState(() => peekSaved('walletView') || peekSaved('profileView'));
  const [searchParams] = useSearchParams();
  const highlightChest = searchParams.get('section') === 'chest';

  function reload() {
    getWallet()
      .then(w => { setWallet(w); setError(null); rememberWallet(w); })
      .catch(() => setError(true));
  }

  // Ручное обновление: в отличие от reload() не прячет страницу при сбое, а отдаёт ошибку кнопке.
  async function refresh() {
    invalidateCache('wallet');
    const fresh = await getWallet();
    setWallet(fresh);
    rememberWallet(fresh);
    setError(null);
  }

  function switchTab(newView) {
    if (newView === 'withdraw' || newView === 'balance') {
      invalidateCache('wallet');
      reload();
    }
    setView(newView);
  }

  useEffect(() => { reload(); }, []);

  return (
    <div className="quests-page shop-page">
      <div style={{ padding: '16px 16px 16px' }}><BackButton to="/profile" label="Профиль" /></div>

      <div className="view-toggle">
        <button className={`view-tab ${view === 'balance' ? 'active' : ''}`} onClick={() => switchTab('balance')}>Баланс</button>
        <button className={`view-tab ${view === 'withdraw' ? 'active' : ''}`} onClick={() => { setSponsorFirst(false); switchTab('withdraw'); }}>Вывод</button>
        <button className={`view-tab ${view === 'mine' ? 'active' : ''}`} onClick={() => switchTab('mine')}>Мои заявки</button>
      </div>

      {error && view !== 'mine' && (
        <LoadFailed text={wallet ? 'Не удалось обновить баланс.' : 'Не удалось загрузить кошелёк.'} onRetry={reload} />
      )}
      {view !== 'mine' && wallet === null && <WalletPlaceholder saved={saved} failed={!!error} />}
      {view === 'balance' && wallet && <BalanceView wallet={wallet} onChanged={reload} onRefresh={refresh} highlightChest={highlightChest} onWithdraw={preferRubles => { setSponsorFirst(preferRubles); switchTab('withdraw'); }} />}
      {view === 'withdraw' && wallet && <WithdrawView wallet={wallet} onChanged={reload} initialSponsor={sponsorFirst} />}
      {view === 'mine' && <MyWithdrawalsView onWalletChanged={reload} />}
    </div>
  );
}
