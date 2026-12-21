import { rub, rubToUnits } from '../utils/rub';
import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { useSearchParams, useNavigate } from 'react-router-dom';
import PhoneGate from '../components/PhoneGate';
import CodeDayInfo from '../components/CodeDayInfo';
import { getWallet, getTonQuote, withdrawRub, withdrawTon, convertExc, setAge, getWithdrawals, cancelReward, invalidateCache } from '../api/client';
import { RANKS_DATA, getLevelFromXp } from '../data/ranks';
import AnimatedNumber from '../components/AnimatedNumber';
import AdRewardCard from '../components/AdRewardCard';
import PayoutFeedCard from '../components/PayoutFeedCard';
import DailyTasksCard from '../components/DailyTasksCard';
import { errorText } from '../utils/errorText';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import { peekSaved, save } from '../utils/savedData';
import './QuestsPage.css';
import './ShopPage.css';
import './ReferralsPage.css';
import './WalletPage.css';

const MIN_WITHDRAWAL = 5000;
const MIN_CONVERT = 1000;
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

const WITHDRAW_NO_ANSWER = 'Не получили ответ. Прежде чем повторять, проверь «Мои заявки».';

function BalanceView({ wallet, onChanged, onRefresh, onWithdraw, withdrawSlot }) {
  const [refreshing, setRefreshing] = useState(false);
  const [refreshFailed, setRefreshFailed] = useState(false);
  const [showRanks, setShowRanks] = useState(false);
  const [convertOpen, setConvertOpen] = useState(false);
  const [convertDone, setConvertDone] = useState(null);
  // Реклама свёрнута (03.12.2026): открывается нажатием на строку. Бонус и сундук дня теперь в «Заданиях дня» (12.12.2026)
  const [open, setOpen] = useState({});
  const toggle = key => setOpen(o => ({ ...o, [key]: !o[key] }));
  const navigate = useNavigate();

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

  const ratio = wallet.withdrawalRatioPercent ?? wallet.healthRatioPercent;
  const showRubles = sponsorUiOn(wallet);
  // Карточка рублей видна, когда есть рубли или ожидаемое начисление (03.12.2026, «Два кошелька»)
  // rubSoon есть только у нового сервера: «Скоро придёт» по постбекам партнёров; со старым ботом карточка остаётся прежней
  const rubSoon = Array.isArray(wallet.rubSoon) ? wallet.rubSoon : null;
  const rubSoonSum = rubSoon ? rubSoon.reduce((sum, r) => sum + r.units, 0) : 0;
  const rublesCard = showRubles && (wallet.cardLock || wallet.sponsorCoins > 0
    || (rubSoon ? rubSoonSum > 0 || wallet.rubEarnedTotal > 0 : wallet.sponsorPendingExcash > 0));
  const limitPct = wallet.monthlyWithdrawalLimit > 0 ? Math.min(100, Math.round(wallet.remainingWithdrawalLimit * 100 / wallet.monthlyWithdrawalLimit)) : 0;
  // Схема «фарм + карта» (20.12.2026): курс постоянный, без рангов, лимитов и партнёрского сравнения; вывод открывает карта банка
  const farm = !!wallet.cardLock;

  return (
    <>
      {convertDone && (
        <div className="wl-card fw-done" role="status" onClick={() => setConvertDone(null)}>
          <b>✅ {convertDone}</b>
        </div>
      )}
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
        </div>
        {(() => {
          const showPartner = !farm && wallet.partnerCompare && wallet.withdrawalRatioPercent != null && wallet.withdrawalRatioPercent < 100
            && wallet.coins * (100 - wallet.withdrawalRatioPercent) / 100 / 100 >= 1;
          return (
            <div className={`wl-compare${showPartner ? '' : ' single'}`}>
              <div>
                <span>В рублях</span>
                <b>≈ {estimateRub(wallet.coins, ratio)} ₽</b>
              </div>
              {showPartner && (
                <div className="wl-compare-partner">
                  <span>Партнёр · 100%</span>
                  <b>≈ {Math.round(wallet.coins / 100).toLocaleString('ru-RU')} ₽</b>
                </div>
              )}
            </div>
          );
        })()}
        {wallet.excConvert && wallet.partnerGateClosed && (
          <div className="wl-vio">
            🔒 Обмен откроется после квестов от партнёров: выполнено {wallet.partnerQuestsDone} из {wallet.partnerQuestsRequired}.
            <br />Их можно взять в «Спонсорских квестах» и «Игровых партнёрах», накопленные EXC остаются у тебя.
            <br /><button type="button" className="wl-link" onClick={() => navigate('/quests?section=sponsored')}>Спонсорские квесты ›</button>
          </div>
        )}
        {!farm && !(wallet.excConvert && wallet.partnerGateClosed) && (wallet.withdrawalQuestsLeft > 0 || wallet.withdrawalDaysLeft > 0) && (
          <div className="wl-vio">
            {wallet.withdrawalQuestsLeft > 0
              ? `🔓 До вывода: квесты ${3 - wallet.withdrawalQuestsLeft}/3${wallet.withdrawalDaysLeft > 0 ? ` · ещё ${withdrawalWaitText(wallet)}` : ''}`
              : `🔓 Вывод откроется сам через ${withdrawalWaitText(wallet)}`}
          </div>
        )}
        {farm ? (
          <>
            <div className="wl-pocket-row"><span>Курс</span><span>1 000 EXC = 10 ₽</span></div>
            {wallet.coins < MIN_CONVERT && (
              <>
                <div className="wl-pocket-row"><span>До обмена</span><span>ещё {(MIN_CONVERT - wallet.coins).toLocaleString('ru-RU')} EXC</span></div>
                <div className="wl-bar wl-bar-gold"><i style={{ width: `${Math.max(2, Math.round(wallet.coins * 100 / MIN_CONVERT))}%` }} /></div>
              </>
            )}
          </>
        ) : wallet.coins < MIN_WITHDRAWAL ? (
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
          <button type="button" className="wl-btn wl-btn-gold" onClick={() => (wallet.excConvert ? setConvertOpen(true) : onWithdraw(false))}>{wallet.excConvert ? 'Обменять' : 'Вывести'}</button>
          <button type="button" className="wl-btn wl-btn-ghost" onClick={() => navigate('/quests')}>Заработать</button>
        </div>
      </div>

      {/* ── Рубли ── */}
      {rublesCard && (
        <div className="wl-pocket wl-pocket-rub">
          <div className="wl-pocket-top">
            <span className="wl-coin wl-coin-rub">₽</span>
            <div className="wl-grow">
              <div className="wl-pocket-label">{rubSoon ? 'Рубли · доступно' : 'Рубли'}</div>
              <div className="wl-pocket-sum">{rub(wallet.sponsorCoins)}</div>
            </div>
          </div>
          {wallet.cardLock ? (
            <>
              <div className="wl-pocket-row"><span>Лимит вывода</span><span>{(wallet.withdrawBudgetRub || 0).toLocaleString('ru-RU')} ₽</span></div>
              <div className="wl-pocket-row"><span>Можно вывести сейчас</span><span className="fw-ok">{Math.min(Math.floor((wallet.sponsorCoins || 0) / 100), wallet.withdrawBudgetRub || 0).toLocaleString('ru-RU')} ₽</span></div>
            </>
          ) : (
            <>
              <div className="wl-pocket-row"><span>Лимит месяца</span><span>без лимита</span></div>
              <div className="wl-bar"><i style={{ width: '100%' }} /></div>
            </>
          )}
          {rubSoon ? (
            <>
              <div className="wl-pocket-row"><span>Ожидает подтверждения</span><span>{rub(rubSoonSum)}</span></div>
              {rubSoon.slice(0, 10).map((r, i) => (
                <div key={i} className="wl-vio">⏳ {r.title}: {rub(r.units)}</div>
              ))}
              {rubSoon.length > 10 && <div className="wl-vio">и ещё {rubSoon.length - 10}</div>}
              <div className="wl-pocket-row"><span>Заработано за всё время</span><span>{rub(wallet.rubEarnedTotal)}</span></div>
            </>
          ) : wallet.sponsorPendingExcash > 0 && (
            <div className="wl-vio">⏳ Ждёт подтверждения партнёра: +{rub(wallet.sponsorPendingExcash)}</div>
          )}
          {!wallet.cardLock && <div className="wl-pocket-btns">
            <button type="button" className="wl-btn wl-btn-vio" disabled={!wallet.cardLock && wallet.sponsorCoins < MIN_WITHDRAWAL} onClick={() => onWithdraw(true)}>
              {!wallet.cardLock && wallet.sponsorCoins < MIN_WITHDRAWAL ? `От ${rub(MIN_WITHDRAWAL)}` : 'Вывести'}
            </button>
            <button type="button" className="wl-btn wl-btn-ghost" onClick={() => navigate('/quests?section=sponsored')}>Заработать</button>
          </div>}
        </div>
      )}
      {wallet.cardLock && withdrawSlot}

      <DailyTasksCard
        refreshKey={`${wallet.coins}-${wallet.dailyBonusAvailable}-${wallet.chestAvailable}`}
        onClaimed={onChanged}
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
      {convertOpen && <ConvertSheet wallet={wallet} onClose={() => setConvertOpen(false)}
        onDone={text => { setConvertOpen(false); setConvertDone(text); onChanged(); }} />}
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

/** Быстрый ввод возраста прямо в окне, когда вывод/обмен остановил пустой возраст в профиле (без перехода в бота). */
function AgeFix({ onSaved }) {
  const [value, setValue] = useState('');
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState(null);
  async function save() {
    const n = parseInt(value, 10);
    if (!n || n < 10 || n > 99) { setErr('Возраст: число от 10 до 99.'); return; }
    setBusy(true);
    setErr(null);
    try {
      const res = await setAge(n);
      if (res.success) onSaved(); else setErr(res.message);
    } catch (e) {
      setErr(errorText(e, 'Не сохранилось, попробуй ещё раз.'));
    } finally {
      setBusy(false);
    }
  }
  return (
    <div className="age-fix">
      <div className="wl-input">
        <input type="text" inputMode="numeric" maxLength={2} value={value} aria-label="Возраст" placeholder="Твой возраст"
          onChange={e => { setValue(e.target.value.replace(/\D/g, '')); setErr(null); }} />
        <button type="button" className="wl-all" disabled={busy || !value} onClick={save}>{busy ? '...' : 'Сохранить'}</button>
      </div>
      {err && <div className="age-fix-err">{err}</div>}
    </div>
  );
}

const needsAge = text => !!text && /указать возраст/.test(text);

/** Обмен EXC на рубли (13.12.2026): вместо вывода EXC. Курс и месячный лимит ранга те же, что были у вывода. */
// «Мои карты» (20.12.2026, владелец): заявки на карты банков в разделе «Вывод», подтверждённые первыми.
const CARD_STATUS = {
  PAID: { icon: '✅', text: 'Подтверждена' },
  ORDERED: { icon: '⏳', text: 'Банк проверяет заявку' },
  DRAFT: { icon: '📝', text: 'Осталось оформить карту' },
  DECLINED: { icon: '🚫', text: 'Банк не одобрил, выбери другую карту' },
};
function MyCards({ cards, onMore }) {
  if (!cards || cards.length === 0) return null;
  return (
    <div className="wl-hero">
      <div className="wl-lock-title">💳 Мои карты</div>
      {cards.map(c => {
        const st = CARD_STATUS[c.status] || CARD_STATUS.DECLINED;
        return (
          <div key={c.key} style={{ margin: '10px 0' }}>
            <b>{st.icon} {c.label}</b>
            <p className="sheet-hint" style={{ margin: '2px 0 0' }}>
              {st.text}{c.status !== 'DECLINED' ? ` · +${c.rub.toLocaleString('ru-RU')} ₽` : ''}
              {c.since && c.status !== 'DECLINED' ? ` · ${c.status === 'PAID' ? 'подтверждена' : 'заявка от'} ${c.since}` : ''}
            </p>
          </div>
        );
      })}
      <button type="button" className="wl-btn wl-btn-gold" onClick={onMore}>Увеличить лимит</button>
    </div>
  );
}

function ConvertSheet({ wallet, onClose, onDone, initial = '' }) {
  const [amount, setAmount] = useState(initial);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [done, setDone] = useState(null);
  const sending = useRef(false);
  const farm = !!wallet.cardLock;
  const ratio = farm ? 100 : (wallet.withdrawalRatioPercent ?? wallet.healthRatioPercent);
  const max = Math.max(0, farm ? wallet.coins : Math.min(wallet.coins, wallet.remainingWithdrawalLimit));
  const amt = parseAmount(amount, false);
  const rubles = Math.floor(amt * ratio / 100 / 100);
  function problem() {
    if (!amt) return 'Введите сумму числом.';
    if (amt < MIN_CONVERT) return 'Минимум для обмена: 1 000 EXC.';
    if (amt > wallet.coins) return `Недостаточно EXC. Баланс: ${wallet.coins.toLocaleString('ru-RU')} EXC.`;
    if (!farm && amt > wallet.remainingWithdrawalLimit) return `Превышен месячный лимит. Доступно: ${wallet.remainingWithdrawalLimit.toLocaleString('ru-RU')} EXC.`;
    return null;
  }

  async function submit() {
    if (sending.current) return;
    const text = problem();
    if (text) { setError(text); return; }
    sending.current = true;
    setBusy(true);
    setError(null);
    try {
      const res = await convertExc(amt);
      if (res.success) onDone(res.message); else setError(res.message);
    } catch (e) {
      setError(errorText(e, 'Не получили ответ. Проверь баланс, прежде чем повторять.'));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  const partnerRub = Math.floor(amt / 100);
  const showPartner = !farm && ratio < 100 && wallet.partnerCompare !== false;
  const chips = [1000, 5000, 10000].filter(v => v <= max);
  const limitPct = wallet.monthlyWithdrawalLimit > 0 ? Math.min(100, Math.round(wallet.remainingWithdrawalLimit * 100 / wallet.monthlyWithdrawalLimit)) : 0;

  return (
    <WalletSheet title="Обмен EXC на рубли" busy={busy} onClose={onClose}>
      <div className="cv-flow">
        <div className="cv-side cv-from">
          <span className="wl-coin">E</span>
          <small>Отдаёшь</small>
          <b>{amt > 0 ? amt.toLocaleString('ru-RU') : '0'}</b>
          <em>EXC</em>
        </div>
        <i className="ti ti-arrow-right cv-arrow" />
        <div className="cv-side cv-to">
          <span className="wl-coin wl-coin-rub">₽</span>
          <small>Получаешь</small>
          <b>{amt > 0 ? `≈ ${rubles.toLocaleString('ru-RU')}` : '0'}</b>
          <em>рублей</em>
        </div>
      </div>
      <div className="wl-input">
        <input type="text" inputMode="numeric" value={amount} aria-label="Сумма" placeholder="Сколько EXC обменять"
          onChange={e => { setAmount(e.target.value); setError(null); }} />
        <button type="button" className="wl-all" disabled={!max} onClick={() => { setAmount(String(max)); setError(null); }}>Всё</button>
      </div>
      {chips.length > 0 && (
        <div className="cv-chips">
          {chips.map(v => (
            <button key={v} type="button" className="cv-chip" onClick={() => { setAmount(String(v)); setError(null); }}>{v.toLocaleString('ru-RU')}</button>
          ))}
        </div>
      )}
      <div className="cv-info">
        <div className="cv-row"><span>Баланс</span><b>{wallet.coins.toLocaleString('ru-RU')} EXC</b></div>
        <div className="cv-row"><span>Курс</span><b>{farm ? '1 000 EXC = 10 ₽' : `${ratio}%`}</b></div>
        {!farm && <div className="cv-row"><span>Доступно по рангу</span><b>{wallet.remainingWithdrawalLimit.toLocaleString('ru-RU')} из {wallet.monthlyWithdrawalLimit.toLocaleString('ru-RU')}</b></div>}
        {!farm && <div className="wl-bar wl-bar-gold"><i style={{ width: `${Math.max(2, limitPct)}%` }} /></div>}
      </div>
      {farm && amt >= MIN_CONVERT && (
        <div className="cv-partner">
          {(wallet.withdrawBudgetRub || 0) <= 0
            ? 'Чтобы вывести рубли, нужна карта банка.'
            : rubles + Math.floor((wallet.sponsorCoins || 0) / 100) > wallet.withdrawBudgetRub
              ? `Вывести сразу можно до ${wallet.withdrawBudgetRub.toLocaleString('ru-RU')} ₽, остальное после новой карты.`
              : 'Эти рубли можно будет сразу вывести.'}
        </div>
      )}
      {showPartner && (
        <div className="cv-partner">🤝 С картой банка-партнёра курс 100%{amt > 0 ? ` → ≈ ${partnerRub.toLocaleString('ru-RU')} ₽` : ''}</div>
      )}
      {error && <div className="quest-message sheet-error">{error.replace(/открыть вывод/, 'открыть обмен')}</div>}
      {needsAge(error) && <AgeFix onSaved={() => { setError(null); setDone('Возраст сохранён. Теперь можно обменять.'); }} />}
      {done && !error && <div className="quest-message">✅ {done}</div>}
      <button type="button" className="wl-btn wl-btn-gold" disabled={busy} onClick={submit}>{busy ? 'Секунду...' : 'Обменять'}</button>
      <button type="button" className="wl-btn wl-btn-ghost" disabled={busy} onClick={onClose}>Отмена</button>
    </WalletSheet>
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
  const [ageSaved, setAgeSaved] = useState(false);
  // Ответа не было: заявка могла создаться, повторную отправку из этого окна не даём
  const [unknown, setUnknown] = useState(false);
  const sending = useRef(false);

  const amt = parseAmount(amount, sponsor);
  // Рубли выводят только целыми: «Всё» оставляет копейки на балансе
  const budgetUnits = wallet.cardLock ? Math.max(0, (wallet.withdrawBudgetRub || 0) * 100) : null;
  const wholeRub = wallet.sponsorCoins - wallet.sponsorCoins % 100;
  const max = Math.max(0, sponsor ? (budgetUnits != null ? Math.min(wholeRub, budgetUnits) : wholeRub) : Math.min(wallet.coins, wallet.remainingWithdrawalLimit));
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
    if (sponsor && budgetUnits != null && amt > budgetUnits) return `Сейчас можно вывести до ${rub(budgetUnits)}. Больше откроет карта ещё одного банка.`;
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
        {sponsor ? (wallet.cardLock ? 'целые рубли · мин. 50 ₽' : 'целые рубли · мин. 50 ₽, без лимита') : `курс ${ratio}% · мин. 5 000 EXC`}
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
          {needsAge(sheetError) && <AgeFix onSaved={() => { setSheetError(null); setAgeSaved(true); }} />}
          {ageSaved && !sheetError && <div className="quest-message">✅ Возраст сохранён. Отправь заявку ещё раз.</div>}
          {!unknown && (
            <button type="button" className="wl-btn wl-btn-gold" disabled={busy} onClick={handleSubmit}>{busy ? 'Секунду...' : 'Отправить заявку'}</button>
          )}
          <button type="button" className="wl-btn wl-btn-ghost" disabled={busy} onClick={() => setConfirm(false)}>{unknown ? 'Закрыть' : 'Изменить'}</button>
        </WalletSheet>
      )}
    </div>
  );
}

// Вывод при схеме «карта = лимит»: форма открыта всегда, отказ объясняет причину и ведёт, куда нажать
const DEST_KEY = 'egc_wd_dest';
function FarmWithdrawView({ wallet, onChanged, onMine, embedded = false }) {
  const navigate = useNavigate();
  const [amount, setAmount] = useState('');
  const [dest, setDest] = useState(() => { try { return localStorage.getItem(DEST_KEY) || ''; } catch { return ''; } });
  const [refusal, setRefusal] = useState(null);
  const [confirm, setConfirm] = useState(false);
  const [convertOpen, setConvertOpen] = useState(false);
  const [convertInitial, setConvertInitial] = useState('');
  const [exchanged, setExchanged] = useState(null);
  const [busy, setBusy] = useState(false);
  const [sheetError, setSheetError] = useState(null);
  const [unknown, setUnknown] = useState(false);
  const [done, setDone] = useState(null);
  const sending = useRef(false);

  const budget = Math.max(0, wallet.withdrawBudgetRub || 0);
  const balance = Math.floor((wallet.sponsorCoins || 0) / 100);
  const canNow = Math.min(balance, budget);
  const amt = parseInt(String(amount).replace(/\s/g, ''), 10) || 0;
  const goBanks = () => navigate('/quests?section=sponsored&cat=banks&from=withdraw');
  const R = v => `${v.toLocaleString('ru-RU')} ₽`;

  function check() {
    if (!/^\d+$/.test(String(amount).trim()) || amt < 1) {
      return { title: 'Введи сумму', text: 'Напиши, сколько рублей вывести, целым числом.', actions: [] };
    }
    if (amt < 50) {
      return { title: 'Минимум 50 ₽', text: 'Выводим целые рубли от 50 ₽. Копейки остаются на балансе.', actions: [] };
    }
    if (budget <= 0) {
      return { title: 'Вывод пока недоступен', text: 'Лимит вывода открывает карта банка. Оформи бесплатную карту, и после подтверждения банком лимит вырастет.',
        actions: [{ label: 'Выбрать банк', primary: true, run: goBanks }] };
    }
    if (amt > balance) {
      return { title: 'Не хватает рублей', text: `На рублёвом балансе ${R(balance)}, а нужно ${R(amt)}. Обменяй EXC на рубли: 1 000 EXC = 10 ₽.`,
        actions: [{ label: 'Обменять EXC', primary: true, run: () => {
          // сколько EXC не хватает, с округлением вверх до тысячи, но не больше баланса EXC
          const need = Math.ceil((amt - balance) * 100 / 1000) * 1000;
          setConvertInitial(String(Math.min(Math.max(need, MIN_CONVERT), wallet.coins || MIN_CONVERT)));
          setConvertOpen(true);
        } }] };
    }
    if (amt > budget) {
      return { title: 'Сумма больше лимита', text: `Сейчас можно вывести до ${R(budget)}. Ты просишь ${R(amt)}. Больше откроет карта ещё одного банка.`,
        actions: [
          ...(canNow >= 50 ? [{ label: `Вывести ${R(canNow)}`, primary: true, run: () => { setAmount(String(canNow)); setRefusal(null); } }] : []),
          { label: 'Оформить ещё карту', run: goBanks }] };
    }
    return null;
  }

  function handleContinue() {
    setDone(null);
    const r = check();
    setRefusal(r);
    if (r) return;
    if (dest.trim().length < 6) { setRefusal({ title: 'Укажи реквизиты', text: 'Напиши банк и номер телефона для СБП.', actions: [] }); return; }
    setSheetError(null); setUnknown(false); setConfirm(true);
  }

  async function handleSubmit() {
    if (sending.current) return;
    sending.current = true; setBusy(true); setSheetError(null);
    try {
      const res = await withdrawRub(amt * 100, dest.trim(), true);
      if (res.success) {
        try { localStorage.setItem(DEST_KEY, dest.trim()); } catch { /* без памяти реквизитов */ }
        setConfirm(false); setAmount(''); setDone({ amt, text: res.message }); onChanged();
      } else setSheetError(res.message);
    } catch (e) {
      setUnknown(true); setSheetError(errorText(e, WITHDRAW_NO_ANSWER));
    } finally { sending.current = false; setBusy(false); }
  }

  return (
    <div className={embedded ? 'wl-stack wl-stack-in' : 'wl-stack'} id="wl-withdraw">
      {!embedded && (
        <div className="wl-pocket wl-pocket-rub">
          <div className="wl-pocket-top">
            <span className="wl-coin wl-coin-rub">₽</span>
            <div className="wl-grow">
              <div className="wl-pocket-label">Рубли</div>
              <div className="wl-pocket-sum">{rub(wallet.sponsorCoins)}</div>
            </div>
          </div>
          <div className="wl-pocket-row"><span>Лимит вывода</span><span>{R(budget)}</span></div>
          <div className="wl-pocket-row"><span>Можно вывести сейчас</span><span className="fw-ok">{R(canNow)}</span></div>
          <button type="button" className="wl-btn wl-btn-ghost" onClick={() => { setConvertInitial(''); setConvertOpen(true); }}>Обменять EXC на рубли</button>
        </div>
      )}
      {exchanged && <div className="wl-card fw-done" role="status" onClick={() => setExchanged(null)}><b>✅ {exchanged}</b></div>}

      {done && (
        <div className="wl-card fw-done" role="status">
          <b>✅ Заявка создана · {R(done.amt)}</b>
          <div className="wl-muted">Статус смотри в «Мои заявки». Отменить можно, пока она «Ожидает».</div>
          <button type="button" className="wl-btn wl-btn-ghost" onClick={onMine}>Мои заявки</button>
        </div>
      )}

      <div className="wl-form fw-form">
        <div className="wl-label">Вывести рубли</div>
        <div className="wl-input">
          <input type="text" inputMode="numeric" aria-label="Сумма" placeholder="Сколько рублей вывести" value={amount}
            onChange={e => { setAmount(e.target.value); setRefusal(null); }} />
          <button type="button" className="wl-all" onClick={() => { setAmount(String(canNow)); setRefusal(null); }}>Всё</button>
        </div>
        <div className="fw-chips">
          {[100, 200, 500].map(v => (
            <button key={v} type="button" onClick={() => { setAmount(String(v)); setRefusal(null); }}>{v} ₽</button>
          ))}
        </div>
        <div className="wl-hint">минимум 50 ₽, только целые рубли</div>
        <div className="wl-input">
          <input type="text" autoCapitalize="none" autoCorrect="off" aria-label="Реквизиты" placeholder="Банк и номер телефона (СБП)" value={dest}
            onChange={e => { setDest(e.target.value); setRefusal(null); }} />
        </div>
        {amt >= 50 && <div className="wl-get"><span>Получишь</span><b>{R(amt)}</b></div>}
        <button type="button" className="wl-btn wl-btn-gold" onClick={handleContinue}>Вывести</button>
      </div>

      {refusal && (
        <div className="fw-refuse" role="alert">
          <b>{refusal.title}</b>
          <p>{refusal.text}</p>
          {refusal.actions.map(a => (
            <button key={a.label} type="button" className={`wl-btn ${a.primary ? 'wl-btn-gold' : 'wl-btn-ghost'}`} onClick={a.run}>{a.label}</button>
          ))}
        </div>
      )}

      <MyCards cards={wallet.cards} onMore={goBanks} />

      {confirm && (
        <WalletSheet title="Проверь заявку" busy={busy} onClose={() => setConfirm(false)}>
          <div className="wl-kv"><span>Спишется</span><span>{R(amt)}</span></div>
          <div className="wl-kv"><span>Получишь</span><span className="wl-green">{R(amt)}</span></div>
          <div className="wl-kv"><span>Куда</span><span>{dest.trim()}</span></div>
          <p className="sheet-hint">1 заявка в сутки. Отменить можно, пока она в статусе «Ожидает».</p>
          {sheetError && <div className="quest-message sheet-error">{sheetError}</div>}
          {!unknown && <button type="button" className="wl-btn wl-btn-gold" disabled={busy} onClick={handleSubmit}>{busy ? 'Секунду...' : 'Отправить заявку'}</button>}
          <button type="button" className="wl-btn wl-btn-ghost" disabled={busy} onClick={() => setConfirm(false)}>{unknown ? 'Закрыть' : 'Изменить'}</button>
        </WalletSheet>
      )}
      {convertOpen && <ConvertSheet wallet={wallet} initial={convertInitial} onClose={() => setConvertOpen(false)}
        onDone={text => { setConvertOpen(false); setRefusal(null); setExchanged(text); onChanged(); }} />}
    </div>
  );
}

function WithdrawView({ wallet, onChanged, initialSponsor }) {
  const [codeInfo, setCodeInfo] = useState(false);
  const navigate = useNavigate();
  const [method, setMethod] = useState('rub');
  const uiOn = sponsorUiOn(wallet);
  const canSponsor = uiOn && wallet.sponsorCoins > 0;
  const convertMode = !!wallet.excConvert; // вывод EXC заменён обменом: здесь только рубли
  const [source, setSource] = useState((initialSponsor || convertMode) && canSponsor ? 'sponsor' : 'game');
  // В режиме обмена вывод EXC закрыт совсем: источник всегда рубли
  const sponsor = canSponsor && (convertMode || source === 'sponsor');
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
  const sourcePicker = uiOn && canSponsor && !convertMode && (
    <div className="wl-form">
      <div className="wl-label">Откуда</div>
      <div className="wl-pick">
        <SourceOption kind="exc" active={source === 'game'} title="EXC" amount={wallet.coins.toLocaleString('ru-RU')} onClick={() => { setSource('game'); setDone(null); }} />
        <SourceOption kind="rub" active={source === 'sponsor'} title="Рубли" amount={rub(wallet.sponsorCoins)} onClick={() => { setSource('sponsor'); setDone(null); }} />
      </div>
    </div>
  );

  if (convertMode && !canSponsor) {
    return (
      <div className="wl-card">
        <div className="wl-label">Вывод рублей</div>
        <p className="sheet-hint">Рублей на балансе пока нет. Обменяй EXC на рубли на вкладке «Баланс» или выполни спонсорский квест.</p>
      </div>
    );
  }

  if (!phoneConfirmed && !sponsor) {
    return (
      <>
        {sourcePicker}
        <PhoneGate again={wallet.phoneReconfirm} onConfirmed={() => { setPhoneConfirmed(true); onChanged(); }} />
      </>
    );
  }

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
          {codesMissing(wallet) && (
            <button type="button" className="wl-link wl-codeinfo-ask" onClick={() => setCodeInfo(true)}>Что такое код дня?</button>
          )}
          <button type="button" className="wl-btn wl-btn-gold" onClick={() => navigate('/quests')}>К квестам</button>
        </div>
        {codeInfo && (
          <WalletSheet title="🔑 Что такое код дня" onClose={() => setCodeInfo(false)}>
            <CodeDayInfo need={wallet.withdrawalCodesNeed} />
            <button type="button" className="wl-btn wl-btn-ghost" onClick={() => setCodeInfo(false)}>Закрыть</button>
          </WalletSheet>
        )}
        <PayoutFeedCard />
      </>
    );
  }

  return (
    <>
      {done && (
        <div ref={doneRef} className="reward-pop" role="status" style={{ margin: '10px 16px' }}>✅ {done}</div>
      )}
      {sponsor && wallet.cardLock && <MyCards cards={wallet.cards} onMore={() => navigate('/quests?section=sponsored&cat=banks&from=withdraw')} />}
      {sponsor && wallet.cardLock && (wallet.withdrawBudgetRub || 0) <= 0 && (
        <div className="wl-hero">
          <div className="wl-lock-title">💳 Лимит вывода даёт карта банка</div>
          <p className="sheet-hint">Оформи бесплатную карту любого банка из списка. Когда банк подтвердит её, лимит вывода увеличится на указанную сумму.</p>
          <button type="button" className="wl-btn wl-btn-gold" onClick={() => navigate('/quests?section=sponsored&cat=banks&from=withdraw')}>Выбрать банк</button>
        </div>
      )}
      {sponsor && (() => {
        const whole0 = wallet.sponsorCoins - wallet.sponsorCoins % 100;
        const whole = wallet.cardLock ? Math.min(whole0, Math.max(0, (wallet.withdrawBudgetRub || 0) * 100)) : whole0;
        const cents = wallet.sponsorCoins % 100;
        return (
          <div className="wl-avail">
            <span className="wl-coin wl-coin-rub">₽</span>
            <div><small>Доступно для вывода</small><b>{rub(whole)}</b></div>
            <em>{whole < 5000 ? 'минимум 50 ₽' : cents > 0 ? `${cents} коп. останутся на балансе` : ''}</em>
          </div>
        );
      })()}
      <div className="wl-form">
        {uiOn && !convertMode && (
          <>
            <div className="wl-label">Откуда</div>
            <div className="wl-pick">
              <SourceOption kind="exc" active={source === 'game'} title="EXC" amount={wallet.coins.toLocaleString('ru-RU')} onClick={() => { setSource('game'); setDone(null); }} />
              <SourceOption kind="rub" active={source === 'sponsor'} title="Рубли" amount={rub(wallet.sponsorCoins)} onClick={() => { setSource('sponsor'); setDone(null); }} />
            </div>
          </>
        )}
        {!sponsorEmpty && !wallet.cardLock && (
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
          <div className="wl-muted">{wallet.cardLock ? 'Рубли появляются после обмена EXC.' : 'Даётся за спонсорские квесты. Вывод 100%, без лимитов.'}</div>
          <button type="button" className="wl-btn" onClick={() => navigate('/quests?section=sponsored')}>🎯 Спонсорские квесты</button>
        </div>
      ) : (sponsor && wallet.cardLock && (wallet.withdrawBudgetRub || 0) <= 0) ? null : (
        <WithdrawForm key={`${source}-${method}`} wallet={wallet} onDone={handleDone} sponsor={sponsor} method={method} />
      )}
      <PayoutFeedCard />
    </>
  );
}

// «Откуда»: монета кошелька, подпись и сумма крупно (EXC - золото, рубли - фиолет)
function SourceOption({ kind, active, title, amount, onClick }) {
  return (
    <button type="button" className={`wl-opt wl-opt-src wl-opt-${kind}${active ? ' active' : ''}`} aria-pressed={active} onClick={onClick}>
      <span className={`wl-coin${kind === 'rub' ? ' wl-coin-rub' : ''}`}>{kind === 'rub' ? '₽' : 'E'}</span>
      <span className="wl-opt-txt"><span className="wl-opt-label">{title}</span><b>{amount}</b></span>
    </button>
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
            </div>
            {ratio != null && (
              <div className="wl-compare single"><div><span>В рублях</span><b>≈ {estimateRub(saved.coins, ratio)} ₽</b></div></div>
            )}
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
  // &source=rub - из профиля нажали «Вывести» у рублей
  const [sponsorFirst, setSponsorFirst] = useState(() => new URLSearchParams(window.location.search).get('source') === 'rub');
  const [wallet, setWallet] = useState(null);
  const [error, setError] = useState(null);
  // Баланс с прошлого раза (кошелька или профиля) показываем сразу, пока идёт запрос
  const [saved] = useState(() => peekSaved('walletView') || peekSaved('profileView'));
  const [searchParams] = useSearchParams();
  // Сундук дня теперь в «Заданиях дня» на профиле: старые ссылки (?section=chest) ведут туда
  const goChest = searchParams.get('section') === 'chest';
  const navigateTo = useNavigate();
  useEffect(() => { if (goChest) navigateTo('/profile?section=chest', { replace: true }); }, [goChest]);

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
  // Системная «Назад» из «Вывода» и «Моих заявок» ведёт на «Баланс»
  // При замке вывода «Баланс» и «Вывод» - один экран «Кошелёк»: форма вывода идёт под рублями
  const merged = !!wallet?.cardLock;
  const shown = merged && view === 'withdraw' ? 'balance' : view;
  useTelegramBack(shown !== 'balance', () => switchTab('balance'));
  useEffect(() => {
    if (merged && new URLSearchParams(window.location.search).get('section') === 'withdraw') {
      setTimeout(() => document.getElementById('wl-withdraw')?.scrollIntoView({ behavior: 'smooth', block: 'start' }), 300);
    }
  }, [merged]);

  return (
    <div className="quests-page shop-page">
      <div className="view-toggle">
        <button className={`view-tab ${shown === 'balance' ? 'active' : ''}`} onClick={() => switchTab('balance')}>{merged ? 'Кошелёк' : 'Баланс'}</button>
        {!merged && <button className={`view-tab ${view === 'withdraw' ? 'active' : ''}`} onClick={() => { setSponsorFirst(false); switchTab('withdraw'); }}>Вывод</button>}
        <button className={`view-tab ${view === 'mine' ? 'active' : ''}`} onClick={() => switchTab('mine')}>Мои заявки</button>
      </div>

      {error && view !== 'mine' && (
        <LoadFailed text={wallet ? 'Не удалось обновить баланс.' : 'Не удалось загрузить кошелёк.'} onRetry={reload} />
      )}
      {view !== 'mine' && wallet === null && <WalletPlaceholder saved={saved} failed={!!error} />}
      {shown === 'balance' && wallet && <BalanceView wallet={wallet} onChanged={reload} onRefresh={refresh} onWithdraw={preferRubles => { setSponsorFirst(preferRubles); switchTab('withdraw'); }}
        withdrawSlot={merged ? <FarmWithdrawView embedded wallet={wallet} onChanged={reload} onMine={() => switchTab('mine')} /> : null} />}
      {shown === 'withdraw' && wallet && <WithdrawView wallet={wallet} onChanged={reload} initialSponsor={sponsorFirst} />}
      {view === 'mine' && <MyWithdrawalsView onWalletChanged={reload} />}
    </div>
  );
}
