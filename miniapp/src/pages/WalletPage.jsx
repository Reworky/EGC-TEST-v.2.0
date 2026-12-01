import { rub, rubToUnits } from '../utils/rub';
import { useEffect, useRef, useState } from 'react';
import { useSearchParams, useNavigate } from 'react-router-dom';
import { getWallet, claimDailyBonus, openChest, getTonQuote, withdrawRub, withdrawTon, getWithdrawals, cancelReward, confirmPhone, invalidateCache, getStarsInvoiceLink, getStarsPrices, requestAdWatch, restoreStreakByAd } from '../api/client';
import { openStarsInvoice } from '../utils/stars';
import chestRegularImg from '../assets/chests/regular.webp';
import chestPremiumImg from '../assets/chests/premium.webp';
import { RANKS_DATA, getLevelFromXp } from '../data/ranks';
import BackButton from '../components/BackButton';
import BorderBeamCard from '../components/BorderBeamCard';
import ShimmerButton from '../components/ShimmerButton';
import AnimatedNumber from '../components/AnimatedNumber';
import AdRewardCard from '../components/AdRewardCard';
import { useAdsgram } from '../hooks/useAdsgram';
import AdBanner from '../components/AdBanner';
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

function BalanceView({ wallet, onChanged, onRefresh, highlightChest, onSponsorWithdraw }) {
  const navigate = useNavigate();
  const [busy, setBusy] = useState(false);
  const [refreshing, setRefreshing] = useState(false);
  const [refreshFailed, setRefreshFailed] = useState(false);
  const [message, setMessage] = useState(null);
  const [messageOk, setMessageOk] = useState(false);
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
  const playParticles = useParticles();

  // Переход из бота по ссылке "Сундук дня" (?section=chest) — скроллим к карточке и подсвечиваем
  // её, вместо того чтобы открывать сундук прямо в чате бота (запрошено 2026-09-15).
  useEffect(() => {
    if (!highlightChest || !chestRef.current) return;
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
    setMessage(null);
    setMessageOk(false);
    try {
      const res = await claimDailyBonus(true);
      if (res.success) {
        let msg = `+${res.totalExc} EXC\nСерия: ${res.streakDays} дн.`;
        if (res.milestoneText) msg = `${res.milestoneText}\n${msg}`;
        setMessage(msg);
        setMessageOk(true);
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

  return (
    <>
      <BorderBeamCard style={{ margin: '12px 16px', textAlign: 'center' }}>
        <button
          type="button"
          className={`w-refresh-btn${refreshing ? ' spinning' : ''}`}
          onClick={handleRefresh}
          disabled={refreshing}
          aria-label="Обновить баланс"
          title="Обновить баланс"
        >
          <i className="ti ti-refresh" />
        </button>
        <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.5)', marginBottom: 4 }}>
          <i className="ti ti-wallet" /> Твой баланс
        </div>
        <div style={{ fontSize: 30, fontWeight: 600, color: '#F5A623' }}>
          <i className="ti ti-coin" style={{ marginRight: 4 }} />
          <AnimatedNumber value={wallet.coins} flashColor="#F5A623" /> EXC
        </div>
        <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.4)', marginTop: 4 }}>
          Ваш курс: {wallet.withdrawalRatioPercent ?? wallet.healthRatioPercent}% → ≈ {+(wallet.coins * (wallet.withdrawalRatioPercent ?? wallet.healthRatioPercent) / 100 / 100).toFixed(1)} ₽
        </div>
        {wallet.partnerCompare && wallet.withdrawalRatioPercent != null && wallet.withdrawalRatioPercent < 100 && (
          <div style={{ fontSize: 13, color: '#c4b5fd', marginTop: 6 }}>
            🤝 Партнёр: 100%{wallet.coins * (100 - wallet.withdrawalRatioPercent) / 100 / 100 >= 1 ? ` → ≈ ${Math.round(wallet.coins / 100).toLocaleString('ru-RU')} ₽` : ''}
          </div>
        )}
        {(wallet.withdrawalQuestsLeft > 0 || wallet.withdrawalDaysLeft > 0) && (
          <div style={{ fontSize: 12, color: '#c4b5fd', marginTop: 10 }}>
            {wallet.withdrawalQuestsLeft > 0
              ? `🔓 До вывода: квесты ${3 - wallet.withdrawalQuestsLeft}/3${wallet.withdrawalDaysLeft > 0 ? ` · ещё ${withdrawalWaitText(wallet)}` : ''}`
              : `🔓 Вывод откроется сам через ${withdrawalWaitText(wallet)}`}
          </div>
        )}
        {wallet.withdrawalCodesNeed > 0 && wallet.withdrawalCodesHave < wallet.withdrawalCodesNeed && (
          <div style={{ fontSize: 12, color: '#c4b5fd', marginTop: 10 }}>
            🔑 Для вывода нужны коды дня: {wallet.withdrawalCodesHave} из {wallet.withdrawalCodesNeed}
          </div>
        )}
        {wallet.coins < 5000 && (
          <div style={{ marginTop: 10 }}>
            <div style={{ fontSize: 12, color: '#c4b5fd', marginBottom: 4 }}>
              🎯 До первого вывода осталось {(5000 - wallet.coins).toLocaleString('ru-RU')} EXC (минимум 5 000)
            </div>
            <div style={{ height: 5, borderRadius: 3, background: 'rgba(255,255,255,0.1)', overflow: 'hidden' }}>
              <div style={{ width: Math.max(2, Math.round(wallet.coins * 100 / 5000)) + '%', height: '100%', background: 'linear-gradient(90deg,#7c3aed,#a855f7)' }} />
            </div>
          </div>
        )}
        {refreshFailed && (
          <div style={{ fontSize: 12, color: '#f87171', marginTop: 6 }}>Не удалось обновить. Попробуйте ещё раз.</div>
        )}
      </BorderBeamCard>

      {sponsorUiOn(wallet) && (
        <div style={{ margin: '0 16px 12px', padding: '14px 16px', borderRadius: 16, textAlign: 'center',
          background: 'rgba(124,58,237,0.12)', border: '1px solid rgba(168,85,247,0.45)' }}>
          <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.55)', marginBottom: 4 }}>💰 Рубли</div>
          <div style={{ fontSize: 26, fontWeight: 600, color: '#c4b5fd' }}>
            {rub(wallet.sponsorCoins)}
          </div>
          <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.5)', marginTop: 4 }}>
            Вывод 1 к 1, без лимита
          </div>
          {wallet.sponsorPendingExcash > 0 && (
            <div style={{ fontSize: 12, color: '#c4b5fd', marginTop: 4 }}>
              ⏳ Ждёт подтверждения банка: +{rub(wallet.sponsorPendingExcash)}
            </div>
          )}
          {wallet.sponsorCoins > 0
            ? <button className="quest-btn" style={{ marginTop: 10 }} onClick={onSponsorWithdraw}>💰 Вывести рубли</button>
            : <button className="quest-btn" style={{ marginTop: 10 }} onClick={() => navigate('/quests?section=sponsored')}>🎯 Спонсорские квесты</button>}
        </div>
      )}

      <DailyTasksCard
        refreshKey={`${wallet.coins}-${wallet.dailyBonusAvailable}-${wallet.chestAvailable}`}
        onClaimed={onChanged}
      />

      <div className="w-stats-grid">
        <div className="w-stat-card">
          <div className="w-stat-accent" style={{ background: 'linear-gradient(90deg,#6366f1,#818cf8)' }} />
          <div className="w-stat-label">Бонус к EXC</div>
          <div className="w-stat-val" style={{ color: '#818cf8' }}>+{wallet.excBonusPercent}%</div>
          <svg className="w-stat-illus" width="48" height="44" viewBox="0 0 48 44" fill="none">
            <circle cx="24" cy="22" r="14" fill="#6366f1" opacity=".18"/>
            <path d="M24 10l3.5 7 7.5 1-5.5 5.5 1.3 7.5L24 27.5l-6.8 3.5 1.3-7.5L13 18l7.5-1z" fill="#818cf8" opacity=".7"/>
          </svg>
        </div>
        <div className="w-stat-card">
          <div className="w-stat-accent" style={{ background: 'linear-gradient(90deg,#f59e0b,#fbbf24)' }} />
          <div className="w-stat-label">Билеты сезона</div>
          <div className="w-stat-val" style={{ color: '#fbbf24' }}>{wallet.tickets}</div>
          <svg className="w-stat-illus" width="48" height="44" viewBox="0 0 48 44" fill="none">
            <rect x="8" y="14" width="32" height="18" rx="5" fill="#92400e" opacity=".4"/>
            <rect x="12" y="18" width="24" height="10" rx="3" fill="#fbbf24" opacity=".5"/>
            <circle cx="12" cy="22" r="3" fill="#f59e0b" opacity=".8"/>
            <circle cx="36" cy="22" r="3" fill="#f59e0b" opacity=".8"/>
          </svg>
        </div>
        <div className="w-stat-card">
          <div className="w-stat-accent" style={{ background: 'linear-gradient(90deg,#8b5cf6,#a78bfa)' }} />
          <div className="w-stat-label">Общий XP</div>
          <div className="w-stat-val" style={{ color: '#a78bfa' }}><AnimatedNumber value={wallet.xp} flashColor="#a78bfa" /></div>
          <svg className="w-stat-illus" width="48" height="44" viewBox="0 0 48 44" fill="none">
            <circle cx="24" cy="24" r="13" fill="#6d28d9" opacity=".2"/>
            <path d="M16 30l5-8 4 5 3-5 4 8" stroke="#a78bfa" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" fill="none"/>
          </svg>
        </div>
        <div className="w-stat-card">
          <div className="w-stat-accent" style={{ background: 'linear-gradient(90deg,#10b981,#34d399)' }} />
          <div className="w-stat-label">XP за неделю</div>
          <div className="w-stat-val" style={{ color: '#34d399' }}>{wallet.weeklyXp.toLocaleString()}</div>
          <svg className="w-stat-illus" width="48" height="44" viewBox="0 0 48 44" fill="none">
            <rect x="10" y="28" width="6" height="8" rx="2" fill="#34d399" opacity=".5"/>
            <rect x="20" y="20" width="6" height="16" rx="2" fill="#34d399" opacity=".6"/>
            <rect x="30" y="14" width="6" height="22" rx="2" fill="#34d399" opacity=".8"/>
          </svg>
        </div>
      </div>

      <div className="ref-progress-card">
        <div className="ref-progress-label">📊 Состояние фонда клуба: {wallet.healthRatioPercent}%</div>
        <div className="ref-progress-label">
          💸 Лимит вывода: {wallet.remainingWithdrawalLimit.toLocaleString()} / {wallet.monthlyWithdrawalLimit.toLocaleString()} EXC в этом месяце
        </div>
        <div className="ref-progress-label" style={{ color: 'rgba(167,139,250,0.85)', cursor: 'pointer' }} onClick={() => setShowRanks(true)}>
          📊 Лимиты по всем рангам →
        </div>
      </div>

      <PayoutFeedCard />

      <div className="ref-link-card">
        <div className="ref-link-label">Ежедневный бонус</div>
        {wallet.dailyBonusAvailable && wallet.restorableStreakDays > 0 ? (
          <>
            <p className="shop-desc">
              <i className="ti ti-heart-broken"></i> Серия {wallet.restorableStreakDays} дн. прервалась. Восстановить или начать заново?
            </p>
            <ShimmerButton disabled={busy} onClick={handleRestoreStreak}>
              {busy ? 'Секунду...' : <><i className="ti ti-sparkles" style={{ marginRight: 6 }} /> Восстановить за {wallet.streakRestorePriceStars} ⭐</>}
            </ShimmerButton>
            {wallet.streakAdRestoreAvailable && (
              <button className="quest-btn quest-btn-secondary" style={{ marginTop: 8 }} disabled={busy} onClick={handleRestoreByAd}>
                <i className="ti ti-player-play" style={{ marginRight: 6 }} /> Бесплатно за рекламу
              </button>
            )}
            <button className="quest-btn quest-btn-secondary" style={{ marginTop: 8 }} disabled={busy} onClick={handleResetStreak}>
              Начать заново
            </button>
          </>
        ) : wallet.dailyBonusAvailable ? (
          <>
            <p className="shop-desc"><i className="ti ti-flame"></i> Серия: {wallet.streakDays} дн. · Бонус сегодня: +{wallet.nextDailyBonusExc} EXC</p>
            <ShimmerButton disabled={busy} onClick={handleClaim}>
              {busy ? 'Секунду...' : <><i className="ti ti-gift" style={{ marginRight: 6 }} /> Забрать бонус</>}
            </ShimmerButton>
          </>
        ) : (
          <p className="shop-desc"><i className="ti ti-circle-check"></i> Получено. Серия: {wallet.streakDays} дн. Завтра +{wallet.nextDailyBonusExc} EXC.</p>
        )}
        {message && (
          <div className={messageOk ? 'reward-pop' : 'quest-message'}>
            {messageOk && '🎉 '}{message}
          </div>
        )}
      </div>

      <div
        ref={chestRef}
        className={`ref-link-card${chestPulse ? ' chest-pulse' : ''}`}
        style={{ marginTop: 12 }}
      >
        <div style={{ display: 'flex', alignItems: 'center', gap: 14 }}>
          <img src={wallet.egcPass ? chestPremiumImg : chestRegularImg} alt="" style={{ width: 72, height: 72, objectFit: 'contain', flexShrink: 0, opacity: wallet.chestAvailable ? 1 : 0.4, transition: 'opacity 0.2s' }} />
          <div style={{ flex: 1, minWidth: 0 }}>
            <div className="ref-link-label">{wallet.egcPass ? '⭐ Улучшенный сундук дня' : 'Сундук дня'}</div>
            {wallet.chestAvailable ? (
              <p className="shop-desc"><i className="ti ti-sparkles"></i> {wallet.egcPass
                ? 'Бесплатно по EGC Pass, призы щедрее.'
                : 'Раз в сутки: EXC, билет или джекпот.'}</p>
            ) : (
              <p className="shop-desc"><i className="ti ti-circle-check"></i> Открыт. Новый — завтра.</p>
            )}
          </div>
        </div>
        {wallet.chestAvailable && (
          <ShimmerButton disabled={chestBusy} onClick={handleOpenChest} style={{ marginTop: 10 }}>
            {chestBusy ? 'Открываем...' : <><i className="ti ti-gift" style={{ marginRight: 6 }} /> Открыть сундук</>}
          </ShimmerButton>
        )}
        {chestMessage && (
          <div className={chestMessageOk ? 'reward-pop' : 'quest-message'} style={{ marginTop: 10 }}>
            {chestMessageOk && '🎉 '}{chestMessage}
          </div>
        )}

        <div style={{ display: 'flex', alignItems: 'center', gap: 14, marginTop: 16, paddingTop: 14, borderTop: '1px solid rgba(255,255,255,0.08)' }}>
          <img src={chestPremiumImg} alt="" style={{ width: 72, height: 72, objectFit: 'contain', flexShrink: 0 }} />
          <div style={{ flex: 1, minWidth: 0 }}>
            <div className="ref-link-label">{wallet.egcPass ? 'Ещё один улучшенный сундук' : 'Улучшенный сундук'}</div>
            <p className="shop-desc"><i className="ti ti-sparkles"></i> {wallet.egcPass
              ? 'За Stars, без лимита.'
              : 'Призы щедрее. За Stars, без лимита.'}</p>
          </div>
        </div>
        <ShimmerButton disabled={rerollBusy} onClick={handleBuyReroll} style={{ marginTop: 10 }}>
          {rerollBusy ? 'Секунду...' : <><i className="ti ti-sparkles" style={{ marginRight: 6 }} /> Купить — {chestRerollPrice} ⭐</>}
        </ShimmerButton>
        {rerollMessage && (
          <div className={rerollMessageOk ? 'reward-pop' : 'quest-message'} style={{ marginTop: 10 }}>
            {rerollMessageOk && '🎉 '}{rerollMessage}
          </div>
        )}
        <p className="ref-progress-label" style={{ color: 'rgba(167,139,250,0.85)', cursor: 'pointer', marginTop: 8 }} onClick={() => setShowChestPrizes(true)}>
          📋 Все призы →
        </p>
      </div>

      <div className="category-section" style={{ marginTop: 12 }}>
        <div className="ref-link-label" style={{ marginBottom: 10 }}>🎬 Забери халявные EXC</div>
        <AdRewardCard placement="wallet" onRewarded={onChanged} />
        <div style={{ marginTop: 12 }}>
          <AdBanner
            img="https://aflink.ru/b/vzfiwgube7e999950e9542f9f2178b/"
            link="https://dhwnh.com/g/vzfiwgube7e999950e9542f9f2178b/?i=4&erid=2bL9aMPo2e49hMef4piV5ABPED"
            alt="Puzzle Movies"
            erid="2bL9aMPo2e49hMef4piV5ABPED"
          />
        </div>
      </div>

      {showRanks && <RanksModal currentXp={wallet.xp} onClose={() => setShowRanks(false)} />}
      {showChestPrizes && <ChestPrizesModal price={chestRerollPrice} onClose={() => setShowChestPrizes(false)} />}
    </>
  );
}

// Поле суммы -> единицы сервера (0 - введено не число): рубли принимаем с запятой или точкой, EXC только целые
function parseAmount(value, sponsor) {
  if (sponsor) return rubToUnits(value);
  const digits = String(value).replace(/\s/g, '');
  return /^\d+$/.test(digits) ? Number(digits) : 0;
}

function WithdrawRubForm({ wallet, onDone, sponsor }) {
  const [amount, setAmount] = useState('');
  const [requisites, setRequisites] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const sending = useRef(false);

  async function handleSubmit() {
    const amt = parseAmount(amount, sponsor);
    if (!amt) {
      setMessage('Введите сумму числом.');
      return;
    }
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setMessage(null);
    try {
      const res = await withdrawRub(amt, requisites, !!sponsor);
      if (res.success) {
        setAmount('');
        setRequisites('');
        onDone(res.message);
      } else {
        setMessage(res.message);
      }
    } catch (e) {
      setMessage(errorText(e, WITHDRAW_NO_ANSWER));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  return (
    <div className="ref-link-card">
      <div className="ref-link-label">Вывод в рублях (СБП, любой банк)</div>
      {sponsor ? (
        <p className="shop-desc">💰 Минимум 50 ₽, без лимита. Доступно: {rub(wallet.sponsorCoins)}.</p>
      ) : <p className="shop-desc">Минимум 5 000 EXC. Курс: 1 000 EXC = {+(10 * (wallet.withdrawalRatioPercent ?? wallet.healthRatioPercent) / 100).toFixed(1)} ₽ ({wallet.withdrawalRatioPercent != null ? `курс ${wallet.withdrawalRatioPercent}%` : `фонд ${wallet.healthRatioPercent}%`}). Доступно: {wallet.remainingWithdrawalLimit.toLocaleString()} EXC. {wallet.partnerCompare && wallet.withdrawalRatioPercent != null && wallet.withdrawalRatioPercent < 100 ? `Партнёр: 1 000 EXC = 10 ₽ (курс 100%).` : ''}</p>}
      <input type="text" inputMode={sponsor ? 'decimal' : 'numeric'} className="quest-text-input" placeholder={sponsor ? 'Сколько рублей вывести' : 'Сумма в EXC'} value={amount} onChange={e => setAmount(e.target.value)} style={{ marginTop: 16 }} />
      <input type="text" className="quest-text-input" placeholder="Банк и номер телефона (СБП, любой банк)" value={requisites} onChange={e => setRequisites(e.target.value)} style={{ marginTop: 8 }} />
      <button className="quest-btn" disabled={busy} onClick={handleSubmit} style={{ marginTop: 16 }}>{busy ? 'Секунду...' : 'Отправить заявку'}</button>
      {message && <div className="quest-message">{message}</div>}
    </div>
  );
}

function WithdrawTonForm({ wallet, onDone, sponsor }) {
  const [amount, setAmount] = useState('');
  const [wallet_, setWallet] = useState('');
  const [quote, setQuote] = useState(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const sending = useRef(false);

  useEffect(() => {
    const amt = parseAmount(amount, sponsor);
    if (amt < 1) {
      setQuote(null);
      return;
    }
    // alive: ответ на прежнюю сумму не должен заменить расчёт для новой
    let alive = true;
    const timer = setTimeout(() => {
      getTonQuote(amt, !!sponsor).then(q => { if (alive) setQuote(q); }).catch(() => { if (alive) setQuote(null); });
    }, 400);
    return () => { alive = false; clearTimeout(timer); };
  }, [amount, sponsor]);

  async function handleSubmit() {
    const amt = parseAmount(amount, sponsor);
    if (!amt) {
      setMessage('Введите сумму числом.');
      return;
    }
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setMessage(null);
    try {
      const res = await withdrawTon(amt, wallet_, !!sponsor);
      if (res.success) {
        setAmount('');
        setWallet('');
        setQuote(null);
        onDone(res.message);
      } else {
        setMessage(res.message);
      }
    } catch (e) {
      setMessage(errorText(e, WITHDRAW_NO_ANSWER));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  return (
    <div className="ref-link-card">
      <div className="ref-link-label">Вывод в GRAM (TON)</div>
      <p className="shop-desc">{sponsor
        ? `💰 Минимум 50 ₽, без лимита. Доступно: ${rub(wallet.sponsorCoins)}.`
        : `Минимум 5 000 EXC. Доступно: ${wallet.remainingWithdrawalLimit.toLocaleString()} EXC.`}</p>
      <input type="text" inputMode={sponsor ? 'decimal' : 'numeric'} className="quest-text-input" placeholder={sponsor ? 'Сколько рублей вывести' : 'Сумма в EXC'} value={amount} onChange={e => setAmount(e.target.value)} />
      {quote && (
        <div className="shop-status" style={{ marginTop: 6 }}>
          ≈ {quote.rubles.toLocaleString()} ₽ → ≈ {quote.tonAmount} GRAM
          {quote.usingFallback ? ' (курс приблизительный)' : ` (курс 1 GRAM ≈ ${quote.tonRate} ₽)`}
        </div>
      )}
      <input type="text" className="quest-text-input" placeholder="Адрес TON-кошелька (UQ... / EQ...)" value={wallet_} onChange={e => setWallet(e.target.value)} style={{ marginTop: 8 }} />
      <a className="quest-btn quest-btn-secondary" style={{ display: 'block', textAlign: 'center', textDecoration: 'none', marginTop: 8 }}
         href="https://t.me/wallet/start?startapp=ref-3-PaQlujnvUGU" target="_blank" rel="noreferrer">
        💎 Открыть Telegram Wallet
      </a>
      <button className="quest-btn" disabled={busy} onClick={handleSubmit} style={{ marginTop: 16 }}>{busy ? 'Секунду...' : 'Отправить заявку'}</button>
      {message && <div className="quest-message">{message}</div>}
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

  if (!phoneConfirmed) {
    return <PhoneGate again={wallet.phoneReconfirm} onConfirmed={() => { setPhoneConfirmed(true); onChanged(); }} />;
  }

  return (
    <>
      {done && (
        <div ref={doneRef} className="reward-pop" role="status" style={{ margin: '10px 16px 0' }}>✅ {done}</div>
      )}
      {wallet.sponsoredPrizeRub > 0 && (
        <div style={{ padding: '10px 16px 0' }}>
          <div style={{ fontSize: 13, color: 'rgba(255,255,255,0.7)', marginBottom: 8 }}>
            💎 Получи до <b>{wallet.sponsoredPrizeRub.toLocaleString('ru-RU')} ₽</b> за спонсорские квесты, включая скины CS2.
          </div>
          <button className="quest-btn" onClick={() => navigate('/quests?section=sponsored')}>
            💎 Получить до {wallet.sponsoredPrizeRub.toLocaleString('ru-RU')} ₽
          </button>
        </div>
      )}
      {uiOn && (
        <div className="view-toggle" style={{ padding: '10px 16px 0' }}>
          <button className={`view-tab ${source === 'game' ? 'active' : ''}`} onClick={() => { setSource('game'); setDone(null); }}>🪙 EXC</button>
          <button className={`view-tab ${source === 'sponsor' ? 'active' : ''}`} onClick={() => { setSource('sponsor'); setDone(null); }}>💰 Рубли</button>
        </div>
      )}
      {sponsorEmpty && !done && (
        <div style={{ margin: '12px 16px', padding: '14px 16px', borderRadius: 16, textAlign: 'center',
          background: 'rgba(124,58,237,0.12)', border: '1px solid rgba(168,85,247,0.45)' }}>
          <div style={{ fontSize: 14, marginBottom: 6 }}>💰 На балансе пока 0 ₽</div>
          <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.6)', marginBottom: 10 }}>
            Даётся за спонсорские квесты. Вывод 100%, без лимитов.
          </div>
          <button className="quest-btn" onClick={() => navigate('/quests?section=sponsored')}>🎯 Спонсорские квесты</button>
        </div>
      )}
      {!sponsorEmpty && (<>
      <div className="view-toggle" style={{ padding: '10px 16px 12px' }}>
        <button className={`view-tab ${method === 'rub' ? 'active' : ''}`} onClick={() => setMethod('rub')}>💸 Рубли</button>
        <button className={`view-tab ${method === 'ton' ? 'active' : ''}`} onClick={() => setMethod('ton')}>💎 GRAM (TON)</button>
      </div>
      {method === 'rub' && <WithdrawRubForm wallet={wallet} onDone={handleDone} sponsor={sponsor} />}
      {method === 'ton' && <WithdrawTonForm wallet={wallet} onDone={handleDone} sponsor={sponsor} />}
      </>)}
      <PayoutFeedCard />
    </>
  );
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
        <div key={r.id} className="shop-card">
          <div className="shop-top">
            <div className="shop-title">{r.fromSponsor ? '💎 ' : ''}В-{r.displayId} · {r.method}</div>
            <div className="shop-price">{r.fromSponsor ? rub(r.amountExc) : `${r.amountExc.toLocaleString()} EXC`}</div>
          </div>
          <div className="shop-meta">
            <span>{STATUS_LABELS[r.status] || r.status}</span>
            <span className="shop-date">{r.createdAt}</span>
          </div>
          {r.status === 'REJECTED' && r.adminComment && (
            <div className="quest-mod-comment"><p>{r.adminComment}</p></div>
          )}
          {r.status === 'PENDING' && (
            <button className="quest-btn quest-btn-secondary" disabled={busyId === r.id} onClick={() => handleCancel(r.id)}>
              {busyId === r.id ? 'Секунду...' : 'Отменить заявку'}
            </button>
          )}
          {cancelError?.id === r.id && <div className="quest-message">{cancelError.text}</div>}
        </div>
      ))}
    </div>
  );
}

// На телефоне держим только то, что нужно для первой карточки баланса: ни рублей, ни телефона, ни доступности действий
const SAVED_WALLET_FIELDS = ['coins', 'healthRatioPercent', 'withdrawalRatioPercent'];
const rememberWallet = w => save('walletView', Object.fromEntries(SAVED_WALLET_FIELDS.map(f => [f, w[f]])));

/** Пока нет свежего ответа: прошлый баланс без кнопок и заготовки вместо остального. */
function WalletPlaceholder({ saved, failed }) {
  const ratio = saved?.withdrawalRatioPercent ?? saved?.healthRatioPercent;
  return (
    <>
      {saved?.coins != null && (
        <BorderBeamCard style={{ margin: '12px 16px', textAlign: 'center' }}>
          <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.5)', marginBottom: 4 }}>
            <i className="ti ti-wallet" /> Твой баланс{failed ? ' (сохранённый)' : ' · обновляем…'}
          </div>
          <div style={{ fontSize: 30, fontWeight: 600, color: '#F5A623' }}>
            <i className="ti ti-coin" style={{ marginRight: 4 }} />{saved.coins.toLocaleString('ru-RU')} EXC
          </div>
          {ratio != null && (
            <div style={{ fontSize: 12, color: 'rgba(255,255,255,0.4)', marginTop: 4 }}>
              Ваш курс: {ratio}% → ≈ {+(saved.coins * ratio / 100 / 100).toFixed(1)} ₽
            </div>
          )}
        </BorderBeamCard>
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
        <button className={`view-tab ${view === 'withdraw' ? 'active' : ''}`} onClick={() => switchTab('withdraw')}>Вывод</button>
        <button className={`view-tab ${view === 'mine' ? 'active' : ''}`} onClick={() => switchTab('mine')}>Мои заявки</button>
      </div>

      {error && view !== 'mine' && (
        <LoadFailed text={wallet ? 'Не удалось обновить баланс.' : 'Не удалось загрузить кошелёк.'} onRetry={reload} />
      )}
      {view !== 'mine' && wallet === null && <WalletPlaceholder saved={saved} failed={!!error} />}
      {view === 'balance' && wallet && <BalanceView wallet={wallet} onChanged={reload} onRefresh={refresh} highlightChest={highlightChest} onSponsorWithdraw={() => { setSponsorFirst(true); switchTab('withdraw'); }} />}
      {view === 'withdraw' && wallet && <WithdrawView wallet={wallet} onChanged={reload} initialSponsor={sponsorFirst} />}
      {view === 'mine' && <MyWithdrawalsView onWalletChanged={reload} />}
    </div>
  );
}
