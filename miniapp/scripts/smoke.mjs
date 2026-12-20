// Дымовая проверка экранов мини-аппа перед пушем: `npm run smoke`.
// Собирает мини-апп с подменным API, открывает экраны в настоящем Chrome и ловит падения
// (необъявленные переменные, чтение полей у undefined, пустой экран), которые `vite build` не видит.
// Нужен Chrome: путь по умолчанию macOS, иначе CHROME_PATH=/путь/к/chrome.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import { execSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import puppeteer from 'puppeteer-core';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const DIST = path.join(ROOT, 'node_modules', '.smoke-dist');
const API_PORT = 8791;
const WEB_PORT = 8792;
const CHROME = process.env.CHROME_PATH || '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';

// ───────── подменный API ─────────
const quest = (id, game, title, cat) => ({
  id, title, description: 'Описание квеста', gameName: game, sponsored: true, externalAutoApprove: true,
  sponsorCategory: cat, rewardCoins: 5000, rewardXp: 10, sponsorReward: true, category: null,
});
const wallet = {
  sponsorCoins: 135689, coins: 50000, xp: 1200, cardLock: true, excConvert: true, sponsorBalanceEnabled: true, sponsorApi: 1,
  withdrawalRatioPercent: 100, healthRatioPercent: 100, remainingWithdrawalLimit: 999999, monthlyWithdrawalLimit: 999999,
  phoneConfirmed: true, withdrawBudgetRub: 850, cards: [],
};
const GET = {
  '/api/stats': { shopClosed: true },
  '/api/profile': { telegramId: 1, username: 'smoke', firstName: 'Smoke', coins: 50000, xp: 1200, registrationCompleted: true, level: 3 },
  '/api/wallet': wallet,
  '/api/wallet/withdrawals': [],
  '/api/quests/games': [],
  '/api/quests/mine': [],
  '/api/quests': [],
  '/api/quests/boost': {},
  '/api/quests/recommended': [],
  '/api/quests/slots': {},
  '/api/quests/sponsored': [quest(1, 'Nextrp', 'Nextrp квест', 'games'), quest(2, 'Lineage 2', 'L2 квест', 'games'), quest(3, 'Банк', 'Карта банка', 'debit')],
  '/api/quests/sponsored/overview': {
    prizeRub: 0, picks: [],
    categories: [
      { key: 'games', title: 'Игровые партнёры', count: 2, prizeRub: 100, premium: false, done: 0 },
      { key: 'debit', title: 'Дебетовые карты', count: 1, prizeRub: 0, premium: false, done: 0 },
    ],
  },
  '/api/flyer': { enabled: true, url: 'https://t.me/x' },
  '/api/shop/items': [],
  '/api/events/current': {},
  '/api/leaderboard': { entries: [] },
  '/api/payouts/feed': [],
  '/api/daily-tasks': {},
  '/api/polls': [],
  '/api/squads/me': {},
  '/api/squads/catalog': [],
  '/api/profile/referrals': {},
  '/api/profile/referrals/ranking': [],
  '/api/wheel': {},
};
const unmocked = new Set();
const apiServer = http.createServer((req, res) => {
  let body = '';
  req.on('data', c => { body += c; });
  req.on('end', () => {
    res.setHeader('access-control-allow-origin', '*');
    res.setHeader('access-control-allow-headers', '*');
    res.setHeader('access-control-allow-methods', '*');
    if (req.method === 'OPTIONS') { res.writeHead(204); return res.end(); }
    const p = req.url.split('?')[0];
    res.setHeader('content-type', 'application/json');
    // небольшая задержка: ловит падения, когда экран рисуется раньше данных
    setTimeout(() => {
      if (req.method === 'POST') {
        if (p === '/api/wallet/withdraw/rub') return res.end(JSON.stringify({ success: true, message: 'Заявка создана' }));
        if (p === '/api/wallet/convert') return res.end(JSON.stringify({ success: true, message: 'Обмен выполнен' }));
        return res.end(JSON.stringify({ success: true }));
      }
      if (p in GET) return res.end(JSON.stringify(GET[p]));
      if (/^\/api\/quests\/\d+$/.test(p)) return res.end(JSON.stringify({ id: 1, title: 'Квест', description: 'Описание квеста', requirements: 'Условия' }));
      unmocked.add(p);
      res.end('{}');
    }, 120);
  });
});

// ───────── раздача собранного мини-аппа ─────────
const MIME = { '.html': 'text/html', '.js': 'text/javascript', '.css': 'text/css', '.json': 'application/json', '.svg': 'image/svg+xml', '.webp': 'image/webp', '.png': 'image/png', '.jpg': 'image/jpeg', '.woff2': 'font/woff2' };
const webServer = http.createServer((req, res) => {
  let file = path.join(DIST, decodeURIComponent(req.url.split('?')[0]));
  if (!file.startsWith(DIST) || !fs.existsSync(file) || fs.statSync(file).isDirectory()) file = path.join(DIST, 'index.html');
  res.setHeader('content-type', MIME[path.extname(file)] || 'application/octet-stream');
  fs.createReadStream(file).pipe(res);
});

// ───────── сценарии ─────────
// Нажатие настоящей мышью по центру элемента с этим текстом (как палец игрока)
const clickText = async (page, text) => {
  const pos = await page.evaluate(t => {
    const el = [...document.querySelectorAll('button, a, div, span')].filter(e => e.textContent.trim() === t || e.textContent.trim().startsWith(t)).sort((a, b) => a.textContent.length - b.textContent.length)[0];
    if (!el) return null;
    el.scrollIntoView({ block: 'center' });
    const r = el.getBoundingClientRect();
    return { x: r.x + r.width / 2, y: r.y + r.height / 2 };
  }, text);
  if (!pos) return false;
  await page.mouse.click(pos.x, pos.y);
  return true;
};
const step = async (page, text) => {
  await page.waitForFunction(t => document.body.innerText.includes(t), { timeout: 3000 }, text).catch(() => {});
  if (!(await clickText(page, text))) throw new Error(`не нашёл «${text}» для нажатия`);
  await new Promise(r => setTimeout(r, 500));
};
const typeInto = async (page, label, value) => { await page.type(`input[aria-label="${label}"]`, value); };

const SCENARIOS = [
  { name: 'Квесты', url: '/quests', expect: 'Мои квесты' },
  { name: 'Спонсоры: разделы', url: '/quests?section=sponsored', expect: ['Игровые партнёры', 'Задания партнёров'] },
  { name: 'Спонсоры: карточка игрового партнёра', url: '/quests?section=sponsored',
    run: async page => { await step(page, 'Игровые партнёры'); await step(page, 'Nextrp квест'); await page.waitForFunction(() => document.body.innerText.includes('Взять'), { timeout: 4000 }); } },
  { name: 'Выбери банк', url: '/quests?section=sponsored&cat=banks', expect: 'Выбери банк' },
  { name: 'Выбери банк с вывода: «Назад»', url: '/quests?section=sponsored&cat=banks&from=withdraw', expect: '← Кошелёк',
    run: async page => { await step(page, '← Кошелёк'); await page.waitForFunction(() => document.body.innerText.includes('Лимит вывода'), { timeout: 4000 }); } },
  { name: 'Кошелёк: баланс и обмен', url: '/wallet', expect: 'Обменять',
    run: async page => { await step(page, 'Обменять'); await page.waitForFunction(() => document.body.innerText.includes('Обмен EXC на рубли'), { timeout: 4000 }); } },
  { name: 'Вывод: отказ «Сумма больше лимита»', url: '/wallet?section=withdraw', expect: 'Лимит вывода',
    run: async page => { await typeInto(page, 'Сумма', '1200'); await step(page, 'Вывести'); await page.waitForFunction(() => document.body.innerText.includes('Сумма больше лимита'), { timeout: 4000 }); } },
  { name: 'Вывод: заявка', url: '/wallet?section=withdraw', expect: 'Лимит вывода',
    run: async page => {
      await typeInto(page, 'Сумма', '100'); await typeInto(page, 'Реквизиты', 'Т-Банк 9001234567');
      await step(page, 'Вывести'); await step(page, 'Отправить заявку');
      await page.waitForFunction(() => document.body.innerText.includes('Заявка создана'), { timeout: 4000 });
    } },
  // остальные экраны: падение здесь только предупреждение (подменные данные могут быть неполными)
  ...['/profile', '/top', '/referrals', '/wheel', '/polls', '/support', '/squads'].map(u => ({ name: `Экран ${u}`, url: u, soft: true })),
];

const IGNORE = [/Failed to load resource/i, /inapp\.telega\.io/i, /Telegram\.WebApp/i, /favicon/i, /ERR_CONNECTION/i, /net::ERR/i, /\[vite\]/i];

async function main() {
  console.log('Собираю мини-ап с подменным API…');
  execSync(`npx vite build --outDir "${DIST}" --emptyOutDir`, { cwd: ROOT, stdio: 'pipe', env: { ...process.env, VITE_API_URL: `http://localhost:${API_PORT}` } });
  await new Promise(r => apiServer.listen(API_PORT, r));
  await new Promise(r => webServer.listen(WEB_PORT, r));
  const browser = await puppeteer.launch({ executablePath: CHROME, headless: true, args: ['--no-sandbox'] });
  const b64 = o => Buffer.from(JSON.stringify(o)).toString('base64url');
  const token = `${b64({ alg: 'none' })}.${b64({ exp: Math.floor(Date.now() / 1000) + 86400 })}.x`;
  let failed = 0, warned = 0;
  for (const sc of SCENARIOS) {
    const page = await browser.newPage();
    await page.setViewport({ width: 390, height: 844 });
    await page.evaluateOnNewDocument(t => { localStorage.setItem('egc_token', t); }, token);
    const errors = [];
    page.on('pageerror', e => errors.push(`${e.message}`.split('\n')[0]));
    page.on('console', m => { if (m.type() === 'error' && !IGNORE.some(r => r.test(m.text()))) errors.push(m.text().split('\n')[0]); });
    let problem = null;
    try {
      await page.goto(`http://localhost:${WEB_PORT}${sc.url}`, { waitUntil: 'networkidle0', timeout: 15000 });
      await new Promise(r => setTimeout(r, 400));
      const text = await page.evaluate(() => document.body.innerText);
      if (text.trim().length < 15) problem = 'пустой экран';
      for (const need of [].concat(sc.expect || [])) if (!problem && !text.includes(need)) problem = `нет текста «${need}»`;
      if (!problem && sc.run) await sc.run(page);
    } catch (e) { problem = e.message.split('\n')[0]; }
    if (!problem && errors.length) problem = `ошибка в консоли: ${errors[0]}`;
    if (problem && errors.length && !problem.startsWith('ошибка')) problem += ` (консоль: ${errors[0]})`;
    const mark = !problem ? 'ok  ' : sc.soft ? 'warn' : 'FAIL';
    if (problem) { if (sc.soft) warned++; else failed++; }
    console.log(`${mark} ${sc.name}${problem ? ' - ' + problem : ''}`);
    await page.close();
  }
  await browser.close();
  apiServer.close(); webServer.close();
  if (unmocked.size) console.log(`\nНе описаны в подменном API (вернули {}): ${[...unmocked].join(', ')}`);
  console.log(`\nИтог: ${failed ? `ПАДЕНИЙ ${failed}` : 'всё хорошо'}${warned ? `, предупреждений ${warned}` : ''}`);
  process.exit(failed ? 1 : 0);
}
main().catch(e => { console.error('Скрипт проверки сломался:', e.message); process.exit(2); });
