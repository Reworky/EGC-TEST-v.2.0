import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { getProfile, getWallet, getAvatarUrl, equipFrame, getStarsPrices, getShopClosed, shopClosedInitial, invalidateCache } from '../api/client';
import { RANKS_DATA } from '../data/ranks';
import AnimatedNumber from '../components/AnimatedNumber';
import { RANK_STYLES, DEFAULT_RANK, FRAME_IMAGES, FRAME_SIZES } from '../data/playerLook';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import DailyTasksCard from '../components/DailyTasksCard';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { rub } from '../utils/rub';
import { createPortal } from 'react-dom';
import './ReferralsPage.css';
import './WalletPage.css';
import { useSaved } from '../hooks/useSaved';
import { useFarmMode } from '../hooks/useFarmMode';
import './ShopPage.css';
import './ProfilePage.css';

const TIER_THRESHOLDS = [0, 1000, 5000, 15000, 35000, 75000, 150000, 300000];

// В память телефона пишем только то, что видно на экране профиля (без Telegram ID, телефона и остального из кошелька)
const SAVED_PROFILE_FIELDS = ['nickname', 'level', 'levelName', 'xp', 'coins', 'completedQuests', 'streakDays',
  'monthlyWithdrawalLimit', 'remainingWithdrawalLimit', 'hasEgcPass', 'egcPassActiveUntil', 'egcPassBoostUsedThisMonth',
  'egcPassBoostMonthlyCap', 'onboardingQuestsLeft', 'ownedFrames', 'avatarFrameImage', 'avatarFrameColor', 'profileTitle',
  'friendBadgeName', 'isCouncilMember', 'hasAvatar', 'country', 'platformsCsv'];
const pick = (source, fields) => Object.fromEntries(fields.map(f => [f, source[f]]));

// 404 отличаем от сбоя: «не зарегистрирован» показываем только при нём
let profileMissing = false;
const loadProfileView = () => getProfile()
  .then(p => { profileMissing = false; return pick(p, SAVED_PROFILE_FIELDS); })
  .catch(e => { profileMissing = e?.response?.status === 404; throw e; });
// Рубли на телефон не сохраняем: держим только в памяти и показываем после свежего ответа
let lastRubles = null;
const loadProfileWallet = () => getWallet().then(w => {
  lastRubles = { units: w.sponsorCoins || 0, show: !!(w.sponsorBalanceEnabled || w.sponsorCoins > 0) };
  return pick(w, ['coins', 'monthlyWithdrawalLimit', 'remainingWithdrawalLimit', 'cardLock']);
});

// Минимальный вывод в «копейках EXC»: 5 000 = 50 ₽, как в кошельке
const MIN_WITHDRAWAL_UNITS = 5000;

// Аватар держим в памяти, пока открыт мини-апп: при возвращении в профиль он виден сразу и обновляется в фоне
let lastAvatarUrl = null;

function pluralQuests(n) {
  if (n % 100 >= 11 && n % 100 <= 14) return 'квестов';
  switch (n % 10) {
    case 1: return 'квест';
    case 2: case 3: case 4: return 'квеста';
    default: return 'квестов';
  }
}

// ── Ранг и опыт: нажатие открывает все ранги ─────────────────
function RankBar({ xp, level, levelName, color, icon, onClick }) {
  const tierStart = TIER_THRESHOLDS[level - 1] ?? 0;
  const next = TIER_THRESHOLDS[level];
  const nextRank = RANKS_DATA.find(r => r.number === level + 1);
  const isMax = next === undefined;
  const pct = isMax ? 100 : Math.min(100, ((xp - tierStart) / (next - tierStart)) * 100);

  const [width, setWidth] = useState(0);
  useEffect(() => {
    const t = setTimeout(() => setWidth(pct), 60);
    return () => clearTimeout(t);
  }, [pct]);

  return (
    <button type="button" className="p3-rank" onClick={onClick}>
      <span className="p3-rank-top">
        <span className="p3-rank-name" style={{ color }}>{icon} Ур. {level} · {levelName}</span>
        <span className="p3-rank-more">Ранги ›</span>
      </span>
      <span className="p3-track"><span style={{ width: `${width}%`, background: color }} /></span>
      <span className="p3-rank-sub">
        {isMax || !nextRank ? `Максимальный ранг · ${xp.toLocaleString('ru-RU')} XP` : `Ещё ${(next - xp).toLocaleString('ru-RU')} XP до ранга «${nextRank.name}»`}
      </span>
    </button>
  );
}

// ── Рамки: окно по нажатию на аватар ─────────────────────────
function FramesSheet({ onClose, children }) {
  useTelegramBack(true, onClose);
  return createPortal(
    <div className="sheet-overlay" onClick={onClose}>
      <div className="sheet" onClick={e => e.stopPropagation()}>
        {children}
        <button type="button" className="sheet-close" onClick={onClose}>Закрыть</button>
      </div>
    </div>,
    document.body,
  );
}

function RanksModal({ currentLevel, onClose }) {
  // Блокируем скролл фоновой страницы, пока открыта модалка — иначе на iOS
  // WebView скролл списка внутри модалки конкурирует со скроллом страницы
  // под ней и ощущается как дёрганый/неровный.
  useTelegramBack(true, onClose);
  useEffect(() => {
    const prevOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
    return () => { document.body.style.overflow = prevOverflow; };
  }, []);

  return (
    <div className="ranks-modal-overlay" onClick={onClose}>
      <div className="ranks-modal" onClick={e => e.stopPropagation()}>
        <div className="ranks-modal-title">Все ранги</div>
        <div className="ranks-modal-list">
          {RANKS_DATA.map(r => {
            const style = RANK_STYLES[r.name] || DEFAULT_RANK;
            const isCurrent = r.number === currentLevel;
            return (
              <div
                key={r.number}
                className={`ranks-modal-row${isCurrent ? ' current' : ''}`}
                style={isCurrent ? { borderColor: `${style.primary}55`, background: `${style.primary}12` } : undefined}
              >
                <div className="ranks-modal-row-head">
                  <span>{style.icon}</span>
                  <span className="ranks-modal-row-name" style={{ color: isCurrent ? style.primary : 'rgba(255,255,255,0.9)' }}>
                    {r.number}. {r.name}
                  </span>
                  {isCurrent && <span className="ranks-modal-row-tag" style={{ color: style.primary, borderColor: `${style.primary}55` }}>сейчас</span>}
                </div>
                <div className="ranks-modal-row-meta">
                  от {r.minXp.toLocaleString('ru-RU')} XP · +{r.bonus}% к наградам · лимит {r.limit.toLocaleString('ru-RU')} EXC/мес
                </div>
              </div>
            );
          })}
        </div>
        <div className="ranks-modal-note">Лимит растёт с опытом и не сбрасывается.</div>
        <button className="ranks-modal-close" onClick={onClose}>Понятно</button>
      </div>
    </div>
  );
}

const FRAME_LABELS = { fire: '🔥 Огонь', ice: '❄️ Лёд', purple: '💜 Фиолет', gold: '👑 Золото', egc: '👑 EGC' };
const FRAME_COLORS = { fire: '#ef4444', ice: '#38bdf8', purple: '#a855f7', gold: '#fbbf24', egc: '#7C3AED' };

function FrameCollection({ ownedFrames, activeFrame, onEquip, locked }) {
  const [busy, setBusy] = useState(null);
  const [failed, setFailed] = useState(false);

  async function handleEquip(key) {
    if (key === activeFrame || busy || locked) return;
    setBusy(key);
    setFailed(false);
    try { await onEquip(key); } catch { setFailed(true); } finally { setBusy(null); }
  }

  return (
    <div style={{ margin: '0 0 8px', background: 'rgba(255,255,255,0.03)', border: '1px solid rgba(255,255,255,0.07)', borderRadius: 16, padding: '14px 16px' }}>
      <div style={{ fontSize: 12, fontWeight: 600, color: 'rgba(255,255,255,0.4)', letterSpacing: '0.08em', textTransform: 'uppercase', marginBottom: 12 }}>
        Коллекция рамок
      </div>
      <div style={{ display: 'flex', gap: 10, flexWrap: 'wrap' }}>
        {ownedFrames.map(key => {
          const img = FRAME_IMAGES[key];
          const color = FRAME_COLORS[key] || '#7C3AED';
          const isActive = key === activeFrame;
          const isLoading = busy === key;
          return (
            <button
              key={key}
              onClick={() => handleEquip(key)}
              disabled={isActive || !!busy || locked}
              style={{
                position: 'relative', width: 64, height: 64, borderRadius: 12, border: `2px solid ${isActive ? color : 'rgba(255,255,255,0.1)'}`,
                background: isActive ? `${color}18` : 'rgba(255,255,255,0.04)',
                display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center',
                gap: 2, cursor: isActive ? 'default' : 'pointer', transition: 'all 0.18s',
                boxShadow: isActive ? `0 0 12px ${color}44` : 'none', padding: 0, outline: 'none',
              }}
            >
              {img
                ? <img src={img} alt={key} style={{ width: 44, height: 44, objectFit: 'contain', opacity: isLoading ? 0.4 : 1 }} />
                : <div style={{ width: 36, height: 36, borderRadius: '50%', border: `3px solid ${color}`, opacity: isLoading ? 0.4 : 1 }} />
              }
              {isActive && (
                <div style={{ position: 'absolute', bottom: 3, fontSize: 9, fontWeight: 700, color, letterSpacing: '0.04em' }}>
                  ✓
                </div>
              )}
              {isLoading && (
                <div style={{ position: 'absolute', inset: 0, display: 'flex', alignItems: 'center', justifyContent: 'center', borderRadius: 10 }}>
                  <div style={{ width: 16, height: 16, border: `2px solid ${color}`, borderTopColor: 'transparent', borderRadius: '50%', animation: 'spin 0.7s linear infinite' }} />
                </div>
              )}
            </button>
          );
        })}
      </div>
      {failed && <div className="quest-message" style={{ marginTop: 8 }}>Не получилось надеть рамку. Попробуйте ещё раз.</div>}
      {ownedFrames.length > 0 && (
        <div style={{ marginTop: 8, fontSize: 11, color: 'rgba(255,255,255,0.25)' }}>
          Нажми на рамку чтобы надеть — бесплатно
        </div>
      )}
    </div>
  );
}

export default function ProfilePage() {
  const farmMode = useFarmMode();
  const profileState = useSaved('profileView', loadProfileView);
  const walletState = useSaved('profileWallet', loadProfileWallet);
  // рамка, надетая в этой открытой странице: сервер уже подтвердил, даже если обновить профиль не вышло
  const [equippedFrame, setEquippedFrame] = useState(null);
  const [avatarUrl, setAvatarUrl] = useState(lastAvatarUrl);
  const navigate = useNavigate();
  const [showRanks, setShowRanks] = useState(false);
  const [showFrames, setShowFrames] = useState(false);
  const [passPrice, setPassPrice] = useState(null);
  const [shopClosed, setShopClosed] = useState(shopClosedInitial);   // схема «фарм + карта»: Pass и магазин закрыты

  useEffect(() => {
    getStarsPrices().then(p => { if (p?.EGC_PASS) setPassPrice(p.EGC_PASS); }).catch(() => {});
    getShopClosed().then(setShopClosed).catch(() => {});
  }, []);

  const profile = profileState.data && (equippedFrame ? { ...profileState.data, avatarFrameImage: equippedFrame } : profileState.data);
  const reloadAll = () => { profileState.reload(); walletState.reload(); };

  useEffect(() => {
    if (!profileState.fresh || !profileState.data) return undefined;
    if (!profileState.data.hasAvatar) { lastAvatarUrl = null; setAvatarUrl(null); return undefined; }
    let cancelled = false;
    getAvatarUrl()
      .then(url => {
        if (cancelled) { URL.revokeObjectURL(url); return; }
        if (lastAvatarUrl) URL.revokeObjectURL(lastAvatarUrl);
        lastAvatarUrl = url;
        setAvatarUrl(url);
      })
      .catch(() => {});
    return () => { cancelled = true; };
  }, [profileState.fresh, profileState.data?.hasAvatar]);

  if (profileState.failed && profileMissing) return <div className="page-center error-msg">Профиль не найден. Зарегистрируйтесь через бота.</div>;
  if (!profile) {
    return (
      <div style={{ padding: 16 }}>
        {profileState.failed ? <LoadFailed text="Не удалось загрузить профиль." onRetry={reloadAll} /> : <Skeleton tiles />}
      </div>
    );
  }

  // сохранённый кошелёк не должен перебивать свежий профиль (например, если кошелёк не обновился)
  const wallet = walletState.fresh || !profileState.fresh ? walletState.data : null;

  const rank = RANK_STYLES[profile.levelName] || DEFAULT_RANK;
  const frameImage = FRAME_IMAGES[profile.avatarFrameImage];
  const frameSize = FRAME_SIZES[profile.avatarFrameImage] || 128;
  const hasFrames = profile.ownedFrames?.length > 0;
  const rubles = walletState.fresh && lastRubles?.show ? lastRubles : null;
  // пока кошелёк грузится, место под рубли держим, чтобы карточка EXC не прыгала по ширине
  const rublesLoading = !walletState.fresh && !walletState.failed;
  const ringColor = profile.avatarFrameColor || rank.primary;

  const coins = wallet?.coins ?? profile.coins ?? 0;
  const remaining = wallet?.remainingWithdrawalLimit ?? profile.remainingWithdrawalLimit ?? 0;
  const monthly = wallet?.monthlyWithdrawalLimit ?? profile.monthlyWithdrawalLimit ?? 0;
  const withdrawPct = monthly > 0 ? Math.min(100, (remaining / monthly) * 100) : 0;


  return (
    <div className="p-page p3">
      {profileState.failed && (
        <div style={{ padding: '10px 16px 0' }}><LoadFailed text="Не удалось обновить профиль." onRetry={reloadAll} /></div>
      )}

      {/* ── Шапка: аватар, ник, значки, ранг ── */}
      <div className="p3-hero">
        <button type="button" className={`p3-avatar-wrap ${frameImage ? '' : 'p3-no-frame'}`} disabled={!hasFrames} onClick={() => setShowFrames(true)} aria-label="Рамки аватара">
          <div className="p-avatar p3-avatar" style={{ borderColor: frameImage ? 'transparent' : ringColor, color: ringColor, background: avatarUrl ? 'transparent' : `${ringColor}22` }}>
            {avatarUrl
              ? <img src={avatarUrl} alt="" style={{ width: '100%', height: '100%', borderRadius: '50%', objectFit: 'cover' }} />
              : (profile.nickname?.[0]?.toUpperCase() || '?')}
          </div>
          {frameImage && <img className="p3-frame" src={frameImage} alt="" style={{ width: frameSize }} />}
          {hasFrames && <span className="p3-avatar-edit">🖼️</span>}
        </button>
        <div className="p3-name">
          {profile.nickname}
          {profile.isCouncilMember && <i className="ti ti-crown" style={{ color: '#FFD700', fontSize: 15, marginLeft: 5 }} />}
        </div>
        {(profile.profileTitle || profile.friendBadgeName) && (
          <div className="p3-badges">
            {profile.profileTitle && <span className="p3-badge">{profile.profileTitle}</span>}
            {profile.friendBadgeName && <span className="p3-badge">{profile.friendBadgeName}</span>}
          </div>
        )}
        <RankBar xp={profile.xp} level={profile.level} levelName={profile.levelName} color={rank.primary} icon={rank.icon} onClick={() => setShowRanks(true)} />
      </div>
      {showRanks && <RanksModal currentLevel={profile.level} onClose={() => setShowRanks(false)} />}

      {/* ── Баланс: два отдельных кошелька (07.12.2026), у каждого своя кнопка; лимит - только про EXC ── */}
      <div className={`p3-pockets${rubles || rublesLoading ? '' : ' p3-pockets-one'}`}>
        <div className="p3-pocket p3-pocket-exc">
          <div className="p3-pocket-top"><span className="p3-coin">E</span>За игры</div>
          <div className={`p3-sum${coins >= 1000000 ? ' p3-sum-long' : ''}`}><AnimatedNumber value={coins} flashColor="#F5A623" /><small>EXC</small></div>
          <button type="button" className="p3-btn p3-btn-gold" onClick={() => navigate('/wallet?section=withdraw')}>{wallet?.cardLock ? 'Обменять' : 'Вывести'}</button>
        </div>
        {(rubles || rublesLoading) && (
          <div className="p3-pocket p3-pocket-rub">
            <div className="p3-pocket-top"><span className="p3-coin p3-coin-rub">₽</span>Рубли</div>
            <div className="p3-sum">{rubles ? rub(rubles.units) : '…'}</div>
            {rubles && rubles.units < MIN_WITHDRAWAL_UNITS
              ? <button type="button" className="p3-btn p3-btn-vio" onClick={() => navigate('/quests?section=sponsored')}>Заработать</button>
              : <button type="button" className="p3-btn p3-btn-vio" disabled={!rubles} onClick={() => navigate('/wallet?section=withdraw&source=rub')}>Вывести</button>}
          </div>
        )}
      </div>
      {!wallet?.cardLock && <div className="p3-limit">
        <span>{monthly > 0 ? `Лимит вывода EXC: ${remaining.toLocaleString('ru-RU')} из ${monthly.toLocaleString('ru-RU')}` : `Лимит вывода EXC: ${remaining.toLocaleString('ru-RU')}`}</span>
        <span className="p3-track"><span style={{ width: `${withdrawPct}%`, background: '#22c55e' }} /></span>
      </div>}

      {/* ── Квесты и серия ── */}
      <div className="p3-stats">
        <button type="button" className="p3-stat" onClick={() => navigate('/quests?view=mine')}>
          <span className="p3-stat-icon">🎯</span>
          <span><b><AnimatedNumber value={profile.completedQuests} /></b>квестов выполнено</span>
          <i className="ti ti-chevron-right" />
        </button>
        <div className="p3-stat">
          <span className="p3-stat-icon">🔥</span>
          <span><b>{profile.streakDays}</b>дней подряд</span>
        </div>
      </div>

      {!farmMode && profile.onboardingQuestsLeft > 0 && (
        <div className="p3-note">Кулдауны короче ещё {profile.onboardingQuestsLeft} {pluralQuests(profile.onboardingQuestsLeft)}</div>
      )}

      <div className="p3-tasks">
        <DailyTasksCard
          refreshKey={`${coins}-${profile.completedQuests}`}
          onClaimed={() => { invalidateCache('wallet', 'profile'); reloadAll(); }}
        />
      </div>

      {/* ── Разделы кнопками; EGC Pass - только здесь ── */}
      <div className="p3-menu">
        {!shopClosed && <button type="button" className="p3-link p3-link-pass" onClick={() => navigate('/egcpass')}>
          <b>{profile.hasEgcPass ? `EGC Pass активен до ${profile.egcPassActiveUntil}` : `EGC Pass${passPrice ? ` · ${passPrice} ⭐` : ''}`}</b>
          <small>
            {profile.hasEgcPass
              ? `Бонус +10% в этом месяце: ${(profile.egcPassBoostUsedThisMonth ?? 0).toLocaleString('ru-RU')} / ${(profile.egcPassBoostMonthlyCap ?? 0).toLocaleString('ru-RU')} EXC`
              : 'Бонусы к EXC, XP и выводу'}
          </small>
        </button>}
        {[['/referrals', 'Рефералы'], ['/squads', 'Отряды'], ['/top', 'Рейтинг'], ['/support', 'Поддержка']].map(([path, label]) => (
          <button key={path} type="button" className="p3-link" onClick={() => navigate(path)}><b>{label}</b></button>
        ))}
      </div>

      {(profile.country || profile.platformsCsv) && (
        <div className="p3-extra">
          {[profile.country && `🌍 ${profile.country}`, profile.platformsCsv && `🎮 ${profile.platformsCsv}`].filter(Boolean).join('  ·  ')}
        </div>
      )}

      {showFrames && (
        <FramesSheet onClose={() => setShowFrames(false)}>
          <FrameCollection
            ownedFrames={profile.ownedFrames}
            activeFrame={profile.avatarFrameImage}
            locked={!profileState.fresh}
            onEquip={async (key) => {
              const res = await equipFrame(key);
              if (res?.success === false) throw new Error(res.message);
              invalidateCache('profile');
              // рамка уже надета: показываем новую, даже если обновить профиль не получится
              setEquippedFrame(key);
              profileState.reload();
            }}
          />
        </FramesSheet>
      )}
    </div>
  );
}
