import { lazy, Suspense, useEffect, useState } from 'react';
import { BrowserRouter, Routes, Route, Navigate, useLocation } from 'react-router-dom';
import { authMiniApp, getProfile, getQuestBoost, getWallet, getGames, getShopItems, shopClosedInitial, getMyQuests, getSponsoredOverview, getSponsoredQuests, invalidateCache, tokenUsable, getShopClosed } from './api/client';
import { save } from './utils/savedData';
import InterstitialAd from './components/InterstitialAd';
import { useTelegram } from './hooks/useTelegram';
import BottomNav from './components/BottomNav';
import EventBanner from './components/EventBanner';
import UpdatesPopup from './components/UpdatesPopup';
import Skeleton from './components/Skeleton';
import RegistrationRequiredScreen from './components/RegistrationRequiredScreen';
import { LottieProvider } from './components/LottieContext';
import { ParticlesProvider } from './components/ParticlesContext';
import './App.css';

// Загрузчики разделов: после запуска все они подгружаются в фоне, поэтому переход между разделами не ждёт сети
const loadProfile     = () => import('./pages/ProfilePage');
const loadQuests      = () => import('./pages/QuestsPage');
const loadShop        = () => import('./pages/ShopPage');
const loadLeaderboard = () => import('./pages/LeaderboardPage');
const loadReferrals   = () => import('./pages/ReferralsPage');
const loadWallet      = () => import('./pages/WalletPage');
const loadPolls       = () => import('./pages/PollsPage');
const loadSupport     = () => import('./pages/SupportPage');
const loadEgcPass     = () => import('./pages/EgcPassPage');
const loadSquads      = () => import('./pages/SquadsPage');
const loadWheel       = () => import('./pages/WheelPage');

const ProfilePage    = lazy(loadProfile);
const QuestsPage     = lazy(loadQuests);
const ShopPage       = lazy(loadShop);
const LeaderboardPage= lazy(loadLeaderboard);
const ReferralsPage  = lazy(loadReferrals);
const WalletPage     = lazy(loadWallet);
const PollsPage      = lazy(loadPolls);
const SupportPage    = lazy(loadSupport);
const EgcPassPage = lazy(loadEgcPass);
const SquadsPage     = lazy(loadSquads);
const WheelPage      = lazy(loadWheel);

// Сначала главные вкладки нижнего меню, потом остальное; по одному, чтобы не мешать первому экрану
const PRELOAD_ORDER = [loadQuests, loadProfile, loadShop, loadWheel, loadLeaderboard, loadWallet, loadSquads, loadReferrals, loadEgcPass, loadSupport, loadPolls];
function preloadPages() {
  const idle = window.requestIdleCallback || (cb => setTimeout(cb, 400));
  let i = 0;
  const next = () => {
    if (i >= PRELOAD_ORDER.length) return;
    PRELOAD_ORDER[i++]().catch(() => {}).finally(() => idle(next));
  };
  idle(next);
}

// Данные главных разделов подтягиваем в фоне после запуска и кладём в сохранённые копии: первое открытие раздела не ждёт сети.
// Имена те же, что у useSaved в разделах; в паузах между запросами, чтобы не мешать первому экрану.
const WARM = [
  ['wallet', getWallet],
  ['shopItems', getShopItems],
  ['questGames', getGames],
  ['sponsorOverview', getSponsoredOverview],
  ['questsSponsored', getSponsoredQuests],
  ['myQuests', getMyQuests],
];
function warmData() {
  const idle = window.requestIdleCallback || (cb => setTimeout(cb, 600));
  let i = 0;
  const next = () => {
    if (i >= WARM.length) return;
    const [name, load] = WARM[i++];
    load().then(data => save(name, data)).catch(() => {}).finally(() => idle(next, { timeout: 3000 }));
  };
  setTimeout(() => idle(next, { timeout: 3000 }), 1200);
}

/** Пока раздел догружается (редко, после предзагрузки): те же заготовки, что и внутри разделов, без пустого экрана и скачка. */
function PageFallback() {
  return <div className="page-fallback"><Skeleton /></div>;
}

/** Каждый переход между разделами - мягкое появление, без рывка. */
function AnimatedRoutes({ children }) {
  const { pathname } = useLocation();
  return <div key={pathname} className="page-enter">{children}</div>;
}

/** Показывается вместо ошибки, когда страница открыта вне Telegram (initData отсутствует) —
 * например, при проверке ссылки рекламной сетью или прямом переходе по Web App URL в браузере.
 * Раньше здесь был текст-предупреждение без содержимого — внешние краулеры (AdsGram) считали
 * такую страницу нерабочей. Эта версия отдаёт валидный контент + кнопку открытия в Telegram. */
function OpenInTelegramScreen() {
  return (
    <div className="page-center" style={{ flexDirection: 'column', gap: 16, padding: '0 32px', textAlign: 'center' }}>
      <div style={{ fontSize: 52 }}>🎮</div>
      <div style={{ fontSize: 18, fontWeight: 600, color: 'var(--tg-theme-text-color, #e2e8f0)' }}>EGC Mini App</div>
      <div style={{ fontSize: 14, color: 'rgba(255,255,255,0.45)', lineHeight: 1.5 }}>
        Квесты и призы — в Telegram.
      </div>
      <a
        href="https://t.me/invitetogamebot/app"
        style={{
          marginTop: 8, padding: '10px 24px', borderRadius: 10,
          background: 'rgba(124,58,237,0.15)', border: '1px solid rgba(124,58,237,0.35)',
          color: '#a78bfa', fontSize: 14, textDecoration: 'none'
        }}
      >
        Открыть в Telegram
      </a>
    </div>
  );
}

/** React Router не сбрасывает скролл окна при переходе между страницами (SPA — тот же document,
 *  не полная перезагрузка) — без этого компонента новая страница открывалась с той же прокруткой,
 *  что была на предыдущей (например, Кошелёк открывался "с середины", если до этого проскроллили
 *  вниз на Профиле). Сброс к чест-карточке в WalletPage (?section=chest) выполняется отдельным
 *  эффектом ПОСЛЕ этого и всё равно срабатывает корректно. */
function ScrollToTop() {
  const { pathname } = useLocation();
  useEffect(() => { window.scrollTo(0, 0); }, [pathname]);
  return null;
}

// Рубильник (20.12.2026, владелец): true - мини-апп отключён для всех, остаётся бот. Вернуть - false и push.
const MINIAPP_OFF = true;

function MiniAppOffScreen() {
  return (
    <div className="page-center" style={{ flexDirection: 'column', gap: 12, padding: '0 32px', textAlign: 'center' }}>
      <div style={{ fontSize: 18, fontWeight: 500, color: 'var(--tg-theme-text-color, #e2e8f0)' }}>Мини-апп временно отключён</div>
      <div style={{ fontSize: 14, color: 'rgba(255,255,255,0.55)', lineHeight: 1.5 }}>
        Всё работает в боте: квесты, кошелёк и вывод.
      </div>
    </div>
  );
}

function MaintenanceScreen({ onRetry }) {
  return (
    <div className="page-center" style={{ flexDirection: 'column', gap: 16, padding: '0 32px', textAlign: 'center' }}>
      <div style={{ fontSize: 52 }}>🛠</div>
      <div style={{ fontSize: 18, fontWeight: 500, color: 'var(--tg-theme-text-color, #e2e8f0)' }}>Технические работы</div>
      <div style={{ fontSize: 14, color: 'rgba(255,255,255,0.45)', lineHeight: 1.5 }}>
        Вернёмся через 2–3 минуты.
      </div>
      <button
        onClick={onRetry}
        style={{
          marginTop: 8, padding: '10px 24px', borderRadius: 10,
          background: 'rgba(124,58,237,0.15)', border: '1px solid rgba(124,58,237,0.35)',
          color: '#a78bfa', fontSize: 14, cursor: 'pointer'
        }}
      >
        Попробовать снова
      </button>
    </div>
  );
}

export default function App() {
  const { initData } = useTelegram();
  const [ready, setReady] = useState(false);
  const [shopClosed, setShopClosed] = useState(shopClosedInitial);
  useEffect(() => { if (ready) getShopClosed().then(setShopClosed).catch(() => {}); }, [ready]);
  const [error, setError] = useState(null);
  const [offline, setOffline] = useState(false);
  const [noContext, setNoContext] = useState(false);
  // true = профиль отвечает 404 (игрок не ввёл никнейм в боте) - вместо страниц показываем экран регистрации
  const [needsRegistration, setNeedsRegistration] = useState(false);

  const doAuth = (data) => {
    authMiniApp(data)
      .then(() => { setOffline(false); setReady(true); })
      .catch((e) => {
        if (!e?.response || e.response.data?.maintenance) {
          setOffline(true);
        } else {
          localStorage.removeItem('egc_token');
          setError(`Ошибка авторизации: ${e?.response?.status || e?.message || 'нет ответа'}. Откройте приложение заново.`);
        }
      });
  };

  useEffect(() => {
    if (!initData) {
      if (localStorage.getItem('egc_token')) {
        setReady(true);
      } else {
        setNoContext(true);
      }
      return;
    }
    // Вход ещё действует - показываем экран сразу, а новый вход идёт параллельно (раньше все ждали ответ сервера на вход)
    if (tokenUsable()) setReady(true);
    doAuth(initData);
  }, [initData]);

  // Проверка регистрации: getProfile кэшируется на минуту (тот же запрос делают страницы), лишней нагрузки нет.
  // Гейт включаем только на 404 - сетевые и прочие ошибки страницы обработают сами.
  async function checkRegistration(force = false) {
    if (force) invalidateCache('profile');
    try {
      await getProfile();
      setNeedsRegistration(false);
      return true;
    } catch (e) {
      if (e?.response?.status === 404) setNeedsRegistration(true);
      return false;
    }
  }

  useEffect(() => {
    if (ready) {
      preloadPages();
      warmData();
      getQuestBoost().catch(() => {});   // буст выходных запрашиваем заранее: к открытию «Квестов» ответ уже в памяти
    }
  }, [ready]);

  useEffect(() => {
    if (ready) checkRegistration();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [ready]);

  useEffect(() => {
    const handler = () => setOffline(true);
    window.addEventListener('egc:offline', handler);
    return () => window.removeEventListener('egc:offline', handler);
  }, []);

  if (MINIAPP_OFF) return <MiniAppOffScreen />;

  if (noContext) {
    return <OpenInTelegramScreen />;
  }

  if (offline) {
    return <MaintenanceScreen onRetry={() => { setOffline(false); if (initData) doAuth(initData); }} />;
  }

  if (error) {
    return (
      <div className="page-center error-msg">
        <div style={{ fontSize: 48 }}>⚠️</div>
        <div>{error}</div>
      </div>
    );
  }

  if (!ready) return <div className="page-center">Загрузка...</div>;

  if (needsRegistration) {
    return <RegistrationRequiredScreen onRecheck={() => checkRegistration(true)} />;
  }

  return (
    <BrowserRouter>
      <ScrollToTop />
      <InterstitialAd />
      {/* «Что нового»: показывается только при UPDATES_ENABLED = true в data/updates.js, один раз на обновление */}
      <UpdatesPopup />
      <LottieProvider>
      <ParticlesProvider>
      <div className="app">
        <EventBanner />
        <Suspense fallback={<PageFallback />}>
        <AnimatedRoutes>
        <Routes>
          <Route path="/" element={<Navigate to="/quests" replace />} />
          <Route path="/profile" element={<ProfilePage />} />
          <Route path="/quests" element={<QuestsPage />} />
          <Route path="/shop" element={shopClosed ? <Navigate to="/quests" replace /> : <ShopPage />} />
          <Route path="/top" element={<LeaderboardPage />} />
          <Route path="/referrals" element={<ReferralsPage />} />
          <Route path="/wallet" element={<WalletPage />} />
          <Route path="/polls" element={<PollsPage />} />
          <Route path="/support" element={<SupportPage />} />
          <Route path="/egcpass" element={shopClosed ? <Navigate to="/quests" replace /> : <EgcPassPage />} />
          <Route path="/battlepass" element={<Navigate to="/egcpass" replace />} />
          <Route path="/squads" element={<SquadsPage />} />
          <Route path="/wheel" element={<WheelPage />} />
        </Routes>
        </AnimatedRoutes>
        </Suspense>
        <BottomNav />
      </div>
      </ParticlesProvider>
      </LottieProvider>
    </BrowserRouter>
  );
}
