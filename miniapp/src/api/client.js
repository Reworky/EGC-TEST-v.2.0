import axios from 'axios';
import { save } from '../utils/savedData';

const BASE_URL = import.meta.env.VITE_API_URL || 'http://localhost:8090';

const api = axios.create({ baseURL: BASE_URL });

api.interceptors.request.use(cfg => {
  const token = localStorage.getItem('egc_token');
  if (token) cfg.headers.Authorization = `Bearer ${token}`;
  return cfg;
});

api.interceptors.response.use(
  res => res,
  err => {
    if (!err.response && !err.config?.skipOfflineDetection) {
      window.dispatchEvent(new CustomEvent('egc:offline'));
    }
    // Экран открылся по сохранённому входу, а сервер его не принял (ключ сменился): ждём новый вход и повторяем запрос один раз
    const st = err.response?.status;
    if ((st === 401 || st === 403) && authInflight && err.config && !err.config._retried && !String(err.config.url).includes('/api/auth/')) {
      err.config._retried = true;
      return authInflight.then(() => {
        err.config.headers.Authorization = `Bearer ${localStorage.getItem('egc_token')}`;
        return api.request(err.config);
      }, () => Promise.reject(err));
    }
    return Promise.reject(err);
  }
);

const cache = new Map();
const TTL = 60_000;

function cached(key, fn) {
  const hit = cache.get(key);
  if (hit && Date.now() - hit.ts < TTL) return Promise.resolve(hit.data);
  return fn().then(data => { cache.set(key, { data, ts: Date.now() }); return data; });
}

export function invalidateCache(...keys) {
  if (keys.length === 0) cache.clear();
  else keys.forEach(k => cache.delete(k));
}

/** Сохранённый вход ещё действует (срок из самого токена, с запасом в 2 минуты): тогда экран можно показывать, не дожидаясь нового входа. */
export function tokenUsable() {
  try {
    const t = localStorage.getItem('egc_token');
    if (!t) return false;
    const payload = JSON.parse(atob(t.split('.')[1].replace(/-/g, '+').replace(/_/g, '/')));
    return typeof payload.exp === 'number' && payload.exp * 1000 > Date.now() + 120_000;
  } catch { return false; }
}

let authInflight = null;

export async function authMiniApp(initData) {
  const run = api.post('/api/auth/miniapp', { initData }).then(({ data }) => {
    localStorage.setItem('egc_token', data.token);
    return data;
  });
  authInflight = run.catch(() => {});
  return run;
}

export async function getProfile() {
  return cached('profile', async () => { const { data } = await api.get('/api/profile'); return data; });
}

export async function getAvatarUrl() {
  // Параметр t только чтобы обойти браузерный HTTP-кэш (сервер отдаёт max-age=1ч на статичный
  // URL) — после смены аватара в боте мини-апп иначе до часа показывал бы старую картинку.
  const { data } = await api.get('/api/profile/avatar', { params: { t: Date.now() }, responseType: 'blob' });
  return URL.createObjectURL(data);
}

// Разделы спонсорских квестов: число квестов и сумма «до N ₽» персонально (как в боте).
export async function getSponsoredOverview() {
  const { data } = await api.get('/api/quests/sponsored/overview');
  return data;
}

export async function getSponsoredQuests() {
  const { data } = await api.get('/api/quests/sponsored');
  return data;
}

// «Задания партнёров» (Flyer): статус и ссылка, отметка «открыл», проверка наград. units - единицы рублёвого баланса (100 = 1 ₽).
export async function getFlyerStatus() {
  const { data } = await api.get('/api/flyer');
  return data;
}

export async function flyerOpened() {
  await api.post('/api/flyer/open');
}

export async function flyerCheck() {
  const { data } = await api.post('/api/flyer/check');
  invalidateCache('profile');
  return data;
}

// «🎯 Твой квест сейчас» — тот же подбор, что и кнопка в боте (QuestService.recommendQuest).
// Бэкенд отдаёт 204, если подобрать нечего (всё взято или на кулдауне) — тогда null.
export async function getRecommendedQuest() {
  const res = await api.get('/api/quests/recommended');
  return res.status === 204 ? null : res.data;
}

// Раздел UGC на технических работах (12.12.2026); старый сервер без эндпоинта - считаем открытым
export async function getUgcStatus() {
  try {
    const { data } = await api.get('/api/quests/ugc-status');
    return { closed: data?.closed === true };
  } catch {
    return { closed: false };
  }
}

export async function getQuests(game, category) {
  const params = {};
  if (game) params.game = game;
  if (category) params.category = category;
  const { data } = await api.get('/api/quests', { params });
  return data;
}

export async function getGames() {
  return cached('games', async () => { const { data } = await api.get('/api/quests/games'); return data; });
}

// Прямой URL картинки (не blob) — эндпоинт публичный (/api/quests/** = permitAll), токен не нужен.
export function getGamePhotoUrl(gameName) {
  return `${BASE_URL}/api/quests/games/${encodeURIComponent(gameName)}/photo`;
}

export async function getQuestBoost() {
  return cached('questBoost', async () => { const { data } = await api.get('/api/quests/boost'); return data; });
}

export async function getQuestDetail(id) {
  const { data } = await api.get(`/api/quests/${id}`);
  return data;
}

/** Привязка игрового аккаунта в мини-аппе: поиск игрока и подтверждение «это я». game: brawl|coc|cr|dota|cs2|pubg */
// Подписка на канал клуба внутри мини-аппа: куда вести и «Я подписался».
export async function getChannelPrompt() {
  const { data } = await api.get('/api/activation');
  return data;
}

export async function checkChannelSubscription() {
  const { data } = await api.post('/api/activation/check', {}, { skipOfflineDetection: true });
  if (data.success) invalidateCache('profile', 'wallet');
  return data;
}

export async function saveSteamLogin(value) {
  const { data } = await api.post('/api/game-link/steam-login', { game: 'steam', value }, { skipOfflineDetection: true });
  return data;
}

export async function createPassGift(nickname) {
  const { data } = await api.post('/api/stars/pass-gift', { nickname }, { skipOfflineDetection: true });
  return data;
}

export async function getStarsWithdrawInfo() {
  const { data } = await api.get('/api/shop/withdraw/stars/info');
  return data;
}

export async function lookupGameAccount(game, value) {
  const { data } = await api.post('/api/game-link/lookup', { game, value }, { skipOfflineDetection: true });
  return data;
}

export async function confirmGameAccount(game, value) {
  const { data } = await api.post('/api/game-link/confirm', { game, value }, { skipOfflineDetection: true });
  return data;
}

export async function takeQuest(id) {
  const { data } = await api.post(`/api/quests/${id}/take`, null, { skipOfflineDetection: true });
  return data;
}

/** «✅ Я подписался» для спонсорской подписки на канал: проверка идёт на сервере (тот же порядок, что в боте). */
export async function channelCheckQuest(id) {
  const { data } = await api.post(`/api/quests/${id}/channel-check`, null, { skipOfflineDetection: true });
  return data;
}

/** Задания дня (бонус, квест, сундук дня) и «Сундук заданий» — тот же сервис, что в боте. */
export async function getDailyTasks() {
  const { data } = await api.get('/api/daily-tasks');
  return data;
}

export async function claimDailyTasks() {
  const { data } = await api.post('/api/daily-tasks/claim', null, { skipOfflineDetection: true });
  invalidateCache('wallet', 'profile');
  return data;
}

/** Лента выплат: последние выплаты (ники замаскированы сервером) и итоги за 24 ч и 7 дней. */
export async function getPayoutFeed() {
  return cached('payoutFeed', async () => { const { data } = await api.get('/api/payouts/feed'); return data; });
}

export async function submitQuestReport(id, { photo, externalLink, comment }) {
  const form = new FormData();
  if (photo) form.append('photo', photo);
  if (externalLink) form.append('externalLink', externalLink);
  if (comment) form.append('comment', comment);
  const { data } = await api.post(`/api/quests/${id}/report`, form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    skipOfflineDetection: true,
  });
  return data;
}

export async function getQuestSlots() {
  const { data } = await api.get('/api/quests/slots');
  return data;
}

export async function getMyQuests() {
  const { data } = await api.get('/api/quests/mine');
  return data;
}

export async function cancelMyQuest(submissionId) {
  const { data } = await api.post(`/api/quests/mine/${submissionId}/cancel`, null, { skipOfflineDetection: true });
  return data;
}

// Ссылка на магазин сайта со входом (17.12.2026): магазин в мини-аппе скрыт
export async function getSiteShopLink(to) {
  const { data } = await api.get('/api/shop/site-link', { params: to ? { to } : undefined });
  return data;
}

export async function getShopItems() {
  return cached('shopItems', async () => { const { data } = await api.get('/api/shop/items'); return save('shopItems', data); });
}

// Каталог кейсов CS2 (виден всем; itemId = null, пока обмен выключен)
// Без кэша: в ответе цена игрока, доступность и его прошлая ссылка обмена
export async function getCs2Skins() {
  const { data } = await api.get('/api/shop/cs2-skins', { skipOfflineDetection: true });
  return save('cs2Skins', data);
}

export async function getCs2Cases() {
  return cached('cs2Cases', async () => { const { data } = await api.get('/api/shop/cs2-cases'); return save('cs2Cases', data); });
}

export async function getStarsWithdrawItems() {
  return cached('starsWithdrawItems', async () => { const { data } = await api.get('/api/shop/withdraw/stars'); return data; });
}

export async function getShopStats() {
  return cached('shopStats', async () => { const { data } = await api.get('/api/shop/stats'); return save('shopStats', data); });
}

export async function purchaseItem(id, userData, sponsor = false) {
  const { data } = await api.post(`/api/shop/items/${id}/purchase`, { userData, sponsor }, { skipOfflineDetection: true });
  invalidateCache('shopItems', 'shopStats', 'profile', 'wallet', 'starsWithdrawItems');
  return data;
}

export async function equipFrame(frameImage) {
  const { data } = await api.post(`/api/profile/frame/${frameImage}`, null, { skipOfflineDetection: true });
  invalidateCache('profile');
  return data;
}

export async function getMyRewards() {
  const { data } = await api.get('/api/profile/rewards');
  return data;
}

/** Профиль другого игрока (без денег и привязок): из «Топа» и состава отряда. */
export async function getPlayer(id) {
  const { data } = await api.get(`/api/players/${id}`);
  return data;
}

export async function getPlayerAvatarUrl(id) {
  const { data } = await api.get(`/api/players/${id}/avatar`, { responseType: 'blob' });
  return URL.createObjectURL(data);
}

export async function getLeaderboard(type) {
  return cached(`leaderboard_${type}`, async () => { const { data } = await api.get('/api/leaderboard', { params: { type } }); return data; });
}

export async function getPerksState() {
  const { data } = await api.get('/api/perks');
  return data;
}

export async function purchasePerk(key) {
  const { data } = await api.post('/api/perks/purchase', { key }, { skipOfflineDetection: true });
  invalidateCache('profile', 'wallet', 'shopItems');
  return data;
}

export async function sendGiftBoost(nickname) {
  const { data } = await api.post('/api/perks/gift', { nickname }, { skipOfflineDetection: true });
  return data;
}

export async function sendExcTransfer(nickname, amount) {
  const { data } = await api.post('/api/perks/transfer', { nickname, amount });
  invalidateCache('profile', 'wallet');
  return data;
}

export async function getReferrals() {
  const { data } = await api.get('/api/profile/referrals');
  return data;
}

export async function getReferralRanking() {
  const { data } = await api.get('/api/profile/referrals/ranking');
  return data;
}

export async function getTournament() {
  const { data } = await api.get('/api/tournament');
  return data;
}

// Прямой URL картинки (не blob) — эндпоинт публичный (permitAll в SecurityConfig), токен не нужен.
export function getTournamentPhotoUrl(tournamentId) {
  return `${BASE_URL}/api/tournament/${tournamentId}/photo`;
}

export async function joinTournament(id) {
  const { data } = await api.post(`/api/tournament/${id}/join`, null, { skipOfflineDetection: true });
  return data;
}

export async function getTournamentLeaderboard(id) {
  const { data } = await api.get(`/api/tournament/${id}/leaderboard`);
  return data;
}

export async function getPolls() {
  const { data } = await api.get('/api/polls');
  return data;
}

export async function votePoll(id, optionIndex) {
  const { data } = await api.post(`/api/polls/${id}/vote`, { optionIndex });
  return data;
}

// Первое обращение в поддержку: needed=true — сначала предложить FAQ
export async function getSupportFaqGate() {
  const { data } = await api.get('/api/support/faq-gate');
  return data;
}

export async function markSupportFaqSeen() {
  await api.post('/api/support/faq-gate/seen');
}

// График поддержки: open - сейчас рабочее время, text - когда отвечаем, notice - текст для нерабочего времени
export async function getSupportHours() {
  const { data } = await api.get('/api/support/hours');
  return data;
}

export async function getSupportManagerLink() {
  const { data } = await api.get('/api/support/manager-link');
  return data;
}

export async function getSupportTickets() {
  const { data } = await api.get('/api/support/tickets');
  return data;
}

export async function createSupportTicket({ text, photo }) {
  const form = new FormData();
  if (text) form.append('text', text);
  if (photo) form.append('photo', photo);
  const { data } = await api.post('/api/support/tickets', form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    skipOfflineDetection: true,
  });
  return data;
}

// Состояние фонда клуба (проценты): нужно только для приблизительного пересчёта EXC в звёзды на экране.
export async function getFundRatioPercent() {
  return cached('fundRatio', async () => { const { data } = await api.get('/api/stats'); return data.healthRatioPercent; });
}

// Магазин закрыт (вкладка «Магазин» и страница EGC Pass скрыты).
export async function getShopClosed() {
  return cached('shopClosed', async () => {
    const { data } = await api.get('/api/stats');
    try { localStorage.setItem('egc_shop_closed', data.shopClosed ? '1' : '0'); } catch { /* без хранилища - не страшно */ }
    return !!data.shopClosed;
  });
}

// Последнее известное значение, чтобы магазин не мелькал на старте, пока ответ не пришёл; без данных считаем закрытым.
export function shopClosedInitial() {
  try { return localStorage.getItem('egc_shop_closed') !== '0'; } catch { return true; }
}

export async function getWallet() {
  return cached('wallet', async () => { const { data } = await api.get('/api/wallet'); return data; });
}

// reset=true — «Начать заново» после предложения восстановить прерванную серию (как streak:reset в боте).
export async function claimDailyBonus(reset = false) {
  const { data } = await api.post('/api/wallet/daily-bonus', null, { params: reset ? { reset: true } : undefined, skipOfflineDetection: true });
  invalidateCache('wallet');
  return data;
}

export async function openChest() {
  const { data } = await api.post('/api/wallet/chest', null, { skipOfflineDetection: true });
  invalidateCache('wallet');
  return data;
}

export async function getTonQuote(amount, sponsor = false) {
  const { data } = await api.get('/api/wallet/ton-quote', { params: { amount, sponsor } });
  return data;
}

export async function withdrawRub(amount, requisites, sponsor = false) {
  const { data } = await api.post('/api/wallet/withdraw/rub', { amount, requisites, sponsor }, { skipOfflineDetection: true });
  invalidateCache('wallet', 'profile');
  return data;
}

export async function setAge(age) {
  const { data } = await api.post('/api/profile/age', { age }, { skipOfflineDetection: true });
  invalidateCache('wallet', 'profile');
  return data;
}

export async function convertExc(amount) {
  const { data } = await api.post('/api/wallet/convert', { amount }, { skipOfflineDetection: true });
  invalidateCache('wallet', 'profile');
  return data;
}

export async function withdrawTon(amount, walletAddress, sponsor = false) {
  const { data } = await api.post('/api/wallet/withdraw/ton', { amount, walletAddress, sponsor }, { skipOfflineDetection: true });
  invalidateCache('wallet', 'profile');
  return data;
}

// Номер вручную не отправляем (08.11.2026): сервер только проверяет, дошёл ли контакт до бота из Telegram (requestContact).
export async function confirmPhone() {
  const { data } = await api.post('/api/wallet/phone', {}, { skipOfflineDetection: true });
  invalidateCache('wallet');
  return data;
}

export async function getWithdrawals() {
  const { data } = await api.get('/api/wallet/withdrawals');
  return data;
}

export async function cancelReward(id) {
  const { data } = await api.post(`/api/profile/rewards/${id}/cancel`, null, { skipOfflineDetection: true });
  invalidateCache('wallet', 'profile');
  return data;
}

export async function getAdStatus(source) {
  const { data } = await api.get('/api/ads/status', { params: { source } });
  return data;
}

// purpose='WHEEL' — награда за показ станет спином рекламного колеса (вместо 30 EXC); purpose='STREAK' — право восстановить
// прерванную серию; placement ('quests' | 'wallet') — место показа для статистики
export async function requestAdWatch(source, purpose, placement) {
  const { data } = await api.post('/api/ads/watch', null, { params: { source, ...(purpose ? { purpose } : {}), ...(placement ? { placement } : {}) }, skipOfflineDetection: true });
  return data;
}

// Забрать восстановление серии после просмотра рекламы: пока AdsGram не подтвердил просмотр, success=false (повторить через пару секунд)
export async function restoreStreakByAd() {
  const { data } = await api.post('/api/wallet/streak/restore-ad', null, { skipOfflineDetection: true });
  invalidateCache('wallet');
  return data;
}

export async function getBattlePass() {
  const { data } = await api.get('/api/battlepass');
  return data;
}


export async function getMySquad() {
  const { data } = await api.get('/api/squads/me');
  return data;
}

export async function createSquad(name) {
  const { data } = await api.post('/api/squads/create', { name }, { skipOfflineDetection: true });
  return data;
}

export async function joinSquad(code) {
  const { data } = await api.post('/api/squads/join', { code }, { skipOfflineDetection: true });
  return data;
}

export async function getSquadCatalog(q) {
  const { data } = await api.get('/api/squads/catalog', { params: q ? { q } : {} });
  return data;
}

// Флаг отряда: эндпоинт требует авторизации, поэтому картинка тянется как blob (а не прямым <img src>).
export async function getSquadFlagUrl(squadId) {
  const { data } = await api.get(`/api/squads/flag/${squadId}`, { responseType: 'blob' });
  return URL.createObjectURL(data);
}

export async function getSquadView(squadId) {
  const { data } = await api.get(`/api/squads/view/${squadId}`);
  return data;
}

export async function requestJoinSquad(squadId) {
  const { data } = await api.post('/api/squads/request', { squadId }, { skipOfflineDetection: true });
  return data;
}

export async function getSquadRequests() {
  const { data } = await api.get('/api/squads/requests');
  return data;
}

export async function decideSquadRequest(requestId, accept) {
  const { data } = await api.post(`/api/squads/requests/${requestId}/${accept ? 'accept' : 'decline'}`, null, { skipOfflineDetection: true });
  return data;
}

export async function joinOpenSquad(squadId) {
  const { data } = await api.post('/api/squads/join-open', { squadId }, { skipOfflineDetection: true });
  return data;
}

export async function setSquadRecruitment(open) {
  const { data } = await api.post('/api/squads/recruitment', { open }, { skipOfflineDetection: true });
  return data;
}

export async function leaveSquad() {
  await api.post('/api/squads/leave', null, { skipOfflineDetection: true });
}

export async function disbandSquad() {
  await api.post('/api/squads/disband', null, { skipOfflineDetection: true });
}

export async function kickSquadMember(memberTelegramId) {
  await api.post(`/api/squads/kick/${memberTelegramId}`, null, { skipOfflineDetection: true });
}

export async function getSquadLeaderboard() {
  const { data } = await api.get('/api/squads/leaderboard');
  return data;
}

export async function getSquadOverallLeaderboard() {
  const { data } = await api.get('/api/squads/leaderboard/overall');
  return data;
}

export async function getWheelStatus() {
  const { data } = await api.get('/api/wheel');
  return data;
}

export async function spinWheel() {
  const { data } = await api.post('/api/wheel/spin');
  return data;
}

export async function getAdWheelStatus() {
  const { data } = await api.get('/api/wheel/ad');
  return data;
}

export async function spinAdWheel() {
  const { data } = await api.post('/api/wheel/ad/spin');
  return data;
}

export async function getStarsInvoiceLink(itemType) {
  const { data } = await api.post(`/api/stars/invoice/${itemType}`, null, { skipOfflineDetection: true });
  return data;
}

// Единый источник правды по ценам Stars-товаров (каталог STARS_ITEMS в GamePlatformBot) — раньше
// ShopPage/WalletPage хранили те же цены отдельными захардкоженными константами, ничего не держало
// их в синхроне с реальной ценой инвойса (найдено при аудите Stars-покупок, 2026-09-19).
export async function getStarsPrices() {
  return cached('starsPrices', async () => { const { data } = await api.get('/api/stars/prices'); return data; });
}

// Донат по играм (Купикод) — каталог с ценами игрока (у EGC Pass — закупочные) и оформление заказа:
// method 'STARS' -> invoiceUrl для openStarsInvoice, 'TON' -> заявка + ссылка на менеджера.
export async function getDonateCatalog() {
  const { data } = await api.get('/api/donate/catalog');
  return save('donateCatalog', data);
}

export async function donatePurchase({ gameKey, packageKey, method }) {
  const { data } = await api.post('/api/donate/purchase', { gameKey, packageKey, method }, { skipOfflineDetection: true });
  return data;
}

/** Текущее сезонное событие (Хэллоуин и т.п.) для баннера: {active:false} или {active:true, title, themeKey, endsAt}. Без данных игрока, кэш 60 с. */
export const getCurrentEvent = () => cached('event-current', () => api.get('/api/events/current').then(r => r.data));
