import { useFarmMode } from '../hooks/useFarmMode';
import { rub } from '../utils/rub';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useSearchParams, useNavigate } from 'react-router-dom';
import { getFlyerStatus, getQuests, getUgcStatus, getSponsoredQuests, getSponsoredOverview, channelCheckQuest, getGames, getGamePhotoUrl, getQuestBoost, getWallet, getQuestDetail, takeQuest, submitQuestReport, getMyQuests, cancelMyQuest, getTournament, joinTournament, getTournamentLeaderboard, getTournamentPhotoUrl } from '../api/client';
import { useLottie } from '../components/LottieContext';
import { useParticles } from '../components/ParticlesContext';
import AdRewardCard from '../components/AdRewardCard';
import PurchaseSheet from '../components/PurchaseSheet';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import { useSaved } from '../hooks/useSaved';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { errorText } from '../utils/errorText';
import { starsApprox, useFundRatio } from '../utils/fundStars';
import PassUpsell from '../components/PassUpsell';
import './QuestsPage.css';
import QuestRow, { questIcon, timeLeft } from '../components/quests/QuestRow';
import QuestSheet from '../components/quests/QuestSheet';
import GameLinkForm, { GAME_LINK } from '../components/quests/GameLinkForm';
import ChannelGate from '../components/quests/ChannelGate';
import FlyerCard from '../components/quests/FlyerCard';
import { GAME_BANNERS } from '../data/gameBanners';
import '../components/quests/quests3.css';

const loadUgcQuests = () => getQuests('UGC');
const SORTS = ['По порядку', 'Награда ↓', 'Награда ↑'];

const NO_ANSWER = 'Не получили ответ. Прежде чем повторять, проверь «Мои квесты».';

const CATEGORY_ORDER = ['Лёгкие', 'Средние', 'Сложные'];
const CATEGORY_COLORS = { 'Лёгкие': '#66bb6a', 'Средние': '#ffa726', 'Сложные': '#ef5350' };
const CATEGORY_TICKETS = { 'Лёгкие': 1, 'Средние': 2, 'Сложные': 3 };
const QUEST_SECTIONS = [
  { key: 'gaming', label: 'Игровые' },
  { key: 'sponsored', label: 'Спонсоры' },
];

function pluralQuests(n) {
  if (n % 100 >= 11 && n % 100 <= 14) return 'квестов';
  const last = n % 10;
  if (last === 1) return 'квест';
  if (last >= 2 && last <= 4) return 'квеста';
  return 'квестов';
}

// Правило недельного лимита (3.4): почему награда EXC на карточке вдвое меньше номинала.
// q — элемент списка (есть weeklyLimit), d — детальная карточка (есть ещё weeklyCompleted, грузится позже).
function weeklyLimitText(q, d) {
  const limit = d?.weeklyLimit ?? q.weeklyLimit;
  const done = d?.weeklyCompleted;
  const already = done != null
    ? `${done} ${pluralQuests(done)}`
    : `${limit}+ ${pluralQuests(limit)}`;
  return `⚠️ EXC ×½: за 7 дней выполнено ${already}, полная награда — за первые ${limit}.`;
}

// Блоки текста через пустую строку (как splitQuestBlocks в боте): если текст начинается с номера шага (1️⃣), блок начинается только с номера.
function splitQuestBlocks(text) {
  if (!text || !text.trim()) return [];
  const numbered = /^\d\uFE0F?\u20E3/.test(text.trim());
  const parts = text.split(numbered ? /\n\s*\n(?=\d\uFE0F?\u20E3)/ : /\n\s*\n/);
  return parts.map(b => b.trim()).filter(Boolean).map(b => {
    const i = b.indexOf('\n');
    return i < 0 ? { head: b, body: '' } : { head: b.slice(0, i), body: b.slice(i + 1) };
  });
}

// Подробные шаги банковского квеста после «Взять» (как в боте, bankDetailedSteps): шаги с «менеджер» в заголовке и ссылки убираем, остальное перенумеровываем.
// null - шагов меньше двух (тогда показываем прежние два коротких пункта).
const OLD_REWARD_STEP = /(скин|steam|excash|выбери награду|награда придёт|от клуба|получи \d[\d\s]*₽)/i;
function bankDetailedSteps(instruction, farm) {
  const out = [];
  for (const b of splitQuestBlocks(instruction)) {
    // схема «карта = вывод»: шаги про выбор награды/скина и выплату клуба из старой механики не показываем
    if (farm && OLD_REWARD_STEP.test(`${b.head} ${b.body || ''}`)) continue;
    const head = b.head.replace(/^\d\uFE0F?\u20E3\s*/, '').trim();
    if (!head || /менеджер/i.test(head)) continue;
    const body = (b.body || '').replace(/https?:\/\/\S+/g, '').split(/(?<=[.!?])\s+/).filter(x => x.trim() && !/менеджер/i.test(x)).join(' ').trim();
    out.push({ head, body });
  }
  if (farm && out.length >= 2) out.push({ head: 'Когда банк подтвердит карту', body: 'Лимит вывода увеличится.' });
  return out.length >= 2 ? out.slice(0, 9) : null;
}
const KEYCAPS = ['1️⃣', '2️⃣', '3️⃣', '4️⃣', '5️⃣', '6️⃣', '7️⃣', '8️⃣', '9️⃣'];

// Раскрывающаяся цитата, как в Telegram: свёрнута до первых строк, нажатие раскрывает.
function ExpandableQuote({ title, children }) {
  const [open, setOpen] = useState(false);
  return (
    <div className={`sp-quote ${open ? 'open' : ''}`} onClick={e => { e.stopPropagation(); setOpen(o => !o); }}>
      <div className="sp-quote-title">{title}</div>
      <div className="sp-quote-body">{children}</div>
    </div>
  );
}

const SPONSOR_HEADINGS = ['Что ты получаешь:', 'Награда за квест:', 'Как это работает:'];

// Описание спонсорского квеста: блоки «Что ты получаешь» / «Награда за квест» / «Как это работает» - раскрывающиеся цитаты (как в карточке бота).
// У партнёрского квеста с шагами (miss) пустой хвостовой заголовок «Как это работает:» убираем: вместо него цитата с заголовками шагов (extra).
function SponsorDescription({ text, mission, instruction, requirements }) {
  const lines = (text || '').split('\n');
  const nodes = [];
  let plain = [];
  const flush = () => { if (plain.join('').trim()) nodes.push({ t: 'p', text: plain.join('\n').trim() }); plain = []; };
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i].trim();
    if (SPONSOR_HEADINGS.includes(line)) {
      flush();
      const body = [];
      let j = i + 1;
      while (j < lines.length && lines[j].trim() !== '') { body.push(lines[j]); j++; }
      if (!(mission && body.length === 0 && line === 'Как это работает:')) nodes.push({ t: 'q', title: line, text: body.join('\n') });
      i = j - 1;
    } else {
      plain.push(lines[i]);
    }
  }
  flush();
  const steps = mission ? splitQuestBlocks(instruction) : [];
  const conds = mission ? splitQuestBlocks(requirements) : [];
  return (
    <div className="sp-desc">
      {nodes.map((n, i) => n.t === 'p'
        ? <p key={i} className="quest-desc" style={{ whiteSpace: 'pre-line' }}>{renderTextWithLinks(n.text)}</p>
        : n.text
          ? <ExpandableQuote key={i} title={n.title}>{renderTextWithLinks(n.text)}</ExpandableQuote>
          : null)}
      {steps.length > 0 && (
        <ExpandableQuote title="Как это работает:">{steps.map(b => b.head).filter(h => !/менеджер/i.test(h)).join('\n')}</ExpandableQuote>
      )}
      {conds.map((c, i) => (
        <ExpandableQuote key={'c' + i} title={c.head}>{renderTextWithLinks(c.body)}</ExpandableQuote>
      ))}
    </div>
  );
}

// Баннеры UGC-квестов по площадке (quest.platform): youtube есть, tiktok и instagram появятся с одобрением картинок (onError прячет отсутствующий файл)
const UGC_BANNERS = { youtube: '/ugc/youtube.jpg', tiktok: '/ugc/tiktok.jpg', instagram: '/ugc/instagram.jpg' };
// Какую часть картинки раздела показывать в карточке (картинки с Экси 21:9, 03.12.2026): у «Игровых» монитор выше центра
const SPONSOR_CAT_FOCUS = { games: '50% 40%' };
const PARTNER_BANNERS = { otp: '/sponsored/otp.webp', vtb: '/sponsored/vtb.webp', alfa: '/sponsored/alfa.webp', fora: '/sponsored/fora.webp', psb: '/sponsored/psb.webp', ubrr: '/sponsored/ubrr.webp', sovcom: '/sponsored/sovcom.webp', otpcredit: '/sponsored/otpcredit.webp', tbankcredit: '/sponsored/tbankcredit.webp', vtbcredit: '/sponsored/vtbcredit.webp', tblack: '/sponsored/tblack.webp', tmobile: '/sponsored/tmobile.webp' };

// Квесты банков, где награда клуба - скин: у них своя шапка карточки с картинкой самого скина.
// price - сумма «выбери любой другой скин до N ₽» (QuestSkinService.SKINS), comp - возврат за покупку в ₽ (compensationExc/100), условия - из PartnerMissions: менять вместе с ними.
const SKIN_CARDS = {
  otp: { bank: 'ОТП Банк', mark: 'ОТП', price: 400, wear: 'FT', terms: ['Карта бесплатная', '18+ · РФ', 'Покупка от 100 ₽'] },
  tblack: { bank: 'Т-Банк Black', mark: 'Т', price: 250, wear: 'MW', terms: ['18+ · РФ', 'Покупка от 500 ₽'] },
  vtb: { bank: 'ВТБ Киберкарта', mark: 'ВТБ', price: 500, wear: 'FN', terms: ['Карта бесплатная', '18+ · РФ', 'Траты от 1 000 ₽'] },
  alfa: { bank: 'Альфа-Банк', mark: 'А', price: 300, wear: 'FT', terms: ['Карта бесплатная', '18+ · РФ', 'Одна покупка'] },
  fora: { bank: 'Фора-Банк', mark: 'Ф', price: 400, comp: 100, wear: 'FT', terms: ['18+ · РФ', 'Покупка от 500 ₽'] },
  psb: { bank: 'ПСБ', mark: 'ПСБ', price: 500, comp: 500, wear: 'MW', terms: ['Карта бесплатная', '18+ · РФ', 'Покупка от 1 000 ₽'] },
  ubrr: { bank: 'УБРиР', mark: 'УБ', price: 500, comp: 500, wear: 'FT', terms: ['Карта бесплатная', 'РФ', 'Покупка от 1 000 ₽'] },
  sovcom: { bank: 'Совкомбанк', mark: 'СК', price: 1500, wear: 'FT', terms: ['20–75 лет · РФ', 'Выдача карты'] },
  otpcredit: { bank: 'ОТП кредитка', mark: 'ОТП', price: 1500, wear: 'FT', terms: ['21+ · РФ', 'Покупка от 1 000 ₽'] },
  vtbcredit: { bank: 'ВТБ кредитка', mark: 'ВТБ', price: 1200, wear: 'FT', terms: ['Доход от 5 000 ₽', 'Траты от 2 000 ₽'] },
  tbankcredit: { bank: 'Т-Банк кредитка', mark: 'Т', price: 1000, wear: 'FT', terms: ['18–70 лет · РФ', 'Операция по карте'] },
  mtsmoney: { bank: 'МТС Деньги', mark: 'МТС', price: 400, wear: 'FT', terms: ['Карта бесплатная', '18+ · РФ', 'Покупка от 500 ₽'] },
  renessans: { bank: 'Ренессанс Банк', mark: 'РБ', price: 400, wear: 'FT', terms: ['Карта бесплатная', '18+ · РФ', 'Покупки от 1 000 ₽'] },
  tbankblack: { bank: 'Т-Банк Black', mark: 'Т', price: 400, wear: 'FN', terms: ['Заявка из РФ', 'Первая операция по карте'] },
};
const TERM_ICONS = { 'Карта бесплатная': '🎁', '18+ · РФ': '👤', 'РФ': '👤', 'Заявка из РФ': '👤' };

// Главная награда спонсорского квеста одной строкой: «132 ₽» / «до 400 ₽». Скины и банковские награды показываются своей шапкой - для них null
function mainRewardLabel(q) {
  if (!q || !q.sponsored || (q.bonusItem && q.bonusItem.includes('скин '))) return null;
  if (q.gameOfferReward) return q.gameOfferReward;
  if (q.sponsorReward && q.rewardCoins > 0) return rub(q.rewardCoins);
  return null;
}

function skinPrizeLines(q, bonusItem, card) {
  // «400 ₽ или скин X» (с выбором) и прежнее «скин X в Steam» (пока бэкенд не обновлён)
  const withMoney = bonusItem.includes('или скин');
  const excashRub = q.sponsorReward ? Math.round(q.rewardCoins / 100) : 0;
  return (
    <>
      <div className="q3-prize">{withMoney ? `${card.price.toLocaleString('ru-RU')} ₽ или скин` : `Скин до ${card.price.toLocaleString('ru-RU')} ₽`}</div>
      {q.bankRewardRub > 0 && <div className="q3-extra">+ {q.bankRewardRub.toLocaleString('ru-RU')} ₽ от банка</div>}
      {excashRub > 0 && <div className="q3-extra">+ {excashRub.toLocaleString('ru-RU')} ₽ на баланс</div>}
      {excashRub === 0 && card.comp > 0 && <div className="q3-extra">+ {card.comp.toLocaleString('ru-RU')} ₽ на баланс за покупку</div>}
    </>
  );
}

const skinNameOf = (bonusItem, card) => `${bonusItem.replace(/^.*?скин /, '').replace(/ в Steam$/, '')} (${card.wear})`;

function LinkPill({ url }) {
  const [copied, setCopied] = useState(false);

  function handleOpen(e) {
    e.stopPropagation();
    const tg = window.Telegram?.WebApp;
    if (tg) {
      url.includes('t.me/') ? tg.openTelegramLink(url) : tg.openLink(url);
    } else {
      window.open(url, '_blank', 'noopener');
    }
  }

  function handleCopy(e) {
    e.stopPropagation();
    navigator.clipboard.writeText(url).then(() => {
      setCopied(true);
      setTimeout(() => setCopied(false), 1500);
    });
  }

  const display = url.replace(/^https?:\/\//, '').replace(/\/$/, '');

  return (
    <span className="quest-link-pill" onClick={e => e.stopPropagation()}>
      <span className="quest-link-url" onClick={handleOpen}>🔗 {display}</span>
      <button className="quest-link-copy" onClick={handleCopy} title="Копировать ссылку">
        {copied ? '✓' : '⎘'}
      </button>
    </span>
  );
}

function renderTextWithLinks(text) {
  if (!text) return null;
  const parts = text.split(/(https?:\/\/[^\s<>"']+)/);
  return parts.map((part, i) =>
    /^https?:\/\//.test(part) ? <LinkPill key={i} url={part} /> : part
  );
}

/** Подсказка после взятия квеста: человек должен сразу пойти в игру (в карточке она держится, пока квест в работе). */
const URL_RE = /https?:\/\/[^\s<>\"')]+|\b(?:[a-z0-9-]+\.)+(?:online|ru|com|net|org|io|me|club|app|site|link|su|gg|pro|xyz|top|co|tv|cc|ly|games|game|store|shop|world|fun|click|website|space|live|tech|info|biz|ink|one)\b(?:[\/?#][^\s<>\"')]*)?/gi;
function firstUrl(text) {
  const m = String(text || '').match(URL_RE);
  if (!m) return null;
  const u = m[0].replace(/[.,;:!?]+$/, '');
  return /^https?:/i.test(u) ? u : `https://${u}`;
}
/** Простая карточка до взятия: одна строка «что сделать» из первой строки инструкции (без нумерации и ссылок), иначе из описания. */
function shortTask(instruction, description) {
  const clean = (t) => String(t || '').replace(/^[^\p{L}\p{N}]+/u, '').replace(/^\d+[.)]\s*/, '').replace(/[:;,\s]+$/, '').replace(/\.$/, '').trim();
  const firstLine = (t) => String(t || '').split('\n').map(clean).find(l => l.length > 3) || '';
  let t = firstLine(instruction);
  if (!t) t = clean((String(description || '').split(/(?<=[.!?])\s/)[0]) || '');
  return t.length > 140 ? t.slice(0, 137).trimEnd() + '...' : t;
}
/** «Кому доступно»: платформа и география плюс возраст из условий, если указан. */
function audienceLine(platform, text) {
  const age = String(text || '').match(/(\d{1,2})\+/);
  return [String(platform || '').trim(), age ? `от ${age[1]} лет` : ''].filter(Boolean).join(' · ');
}
// Спонсорский квест: ссылка на выполнение открывается только после взятия, до этого в тексте её нет
function stripUrls(text) {
  return String(text || '').replace(URL_RE, '').replace(/[ \t]+\n/g, '\n').replace(/\n{3,}/g, '\n\n').trim();
}

function GoLink({ detail }) {
  const url = firstUrl(detail.instruction) || firstUrl(detail.requirements);
  if (!url) return null;
  function open() {
    const tg = window.Telegram?.WebApp;
    if (tg) { url.includes('t.me/') ? tg.openTelegramLink(url) : tg.openLink(url); }
    else window.open(url, '_blank', 'noopener');
  }
  return (
    <div className="quest-go-hint">
      <div className="quest-go-hint-title">Квест взят: переходи к выполнению</div>
      <div className="quest-go-hint-text">Выполни задание по шагам, награду начислим после подтверждения.</div>
      <button className="quest-btn" style={{ marginTop: 8 }} onClick={open}>Перейти к выполнению</button>
    </div>
  );
}

function GoPlayHint({ gameName, auto }) {
  return (
    <div className="quest-go-hint">
      <div className="quest-go-hint-title">Запускай {gameName ? `«${gameName}»` : 'игру'} и выполняй задание</div>
      <div className="quest-go-hint-text">
        {auto ? 'Квест уже идёт, прогресс засчитается сам.' : 'Потом отправь отчёт здесь.'}
      </div>
    </div>
  );
}

/** Убирает из инструкции квеста с автопроверкой фразы про автоматический учёт: вместо них одна общая строка (упрощение карточки, 05.10.2026). */
function simplifyAutoInstruction(text) {
  if (!text) return '';
  // Без lookbehind в регулярке: на iOS старше 16.4 он ломает разбор всего бандла
  return (text.trim().match(/[^.!?]+[.!?]*\s*/g) || []).map(x => x.trim()).filter(Boolean).filter(sentence => {
    const low = sentence.toLowerCase();
    const autoPhrase = (low.includes('автоматическ') && (low.includes('прогресс') || low.includes('проверя')))
      || low.includes('ничего сообщать') || low.includes('ничего отправлять') || low.includes('отчёт отправлять не нужно');
    return !autoPhrase;
  }).join(' ');
}

function QuestSkeleton() {
  return (
    <div className="quest-skeleton-item">
      <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 10 }}>
        <div className="skel" style={{ height: 14, width: '55%' }} />
        <div className="skel" style={{ height: 14, width: '20%' }} />
      </div>
      <div className="skel" style={{ height: 11, width: '100%', marginBottom: 6 }} />
      <div className="skel" style={{ height: 11, width: '70%', marginBottom: 12 }} />
      <div style={{ display: 'flex', gap: 8 }}>
        <div className="skel" style={{ height: 20, width: 80 }} />
        <div className="skel" style={{ height: 20, width: 64 }} />
      </div>
    </div>
  );
}

const STATUS_LABELS = {
  DRAFT: 'В процессе',
  PENDING: 'На проверке',
  APPROVED: 'Выполнен',
  REJECTED: 'Отклонён',
  NEEDS_INFO: 'Нужны уточнения',
};
const STATUS_COLORS = {
  DRAFT: '#66bb6a',
  PENDING: '#ffa726',
  APPROVED: '#66bb6a',
  REJECTED: '#ef5350',
  NEEDS_INFO: '#ef5350',
};
// Ступени прогресса автоквестов: последний шаг начинается, когда осталось max(1, цель/10) (как QuestProgressNotifier в боте).
function lastStepAt(target) {
  return target - Math.max(1, Math.floor(target / 10));
}

function stepHint(progress, target) {
  const left = target - progress;
  if (progress >= lastStepAt(target)) return `Последний шаг: осталось ${left}`;
  if (progress * 2 >= target) return `Половина пути: осталось ${left}`;
  return `Осталось ${left}`;
}

const CANCELABLE_STATUSES = ['DRAFT', 'PENDING', 'NEEDS_INFO', 'REJECTED'];

function QuestActions({ quest, detail, onChanged }) {
  const farmBank = useFarmMode() && !!detail?.partnerKey; // заявка на карту банка, не квест
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const [needsChannel, setNeedsChannel] = useState(false);
  const [gameLink, setGameLink] = useState(null);
  // busy обновляется только после перерисовки: второе мгновенное нажатие отсекаем сразу
  const sending = useRef(false);
  const [photo, setPhoto] = useState(null);
  const [externalLink, setExternalLink] = useState('');
  const [comment, setComment] = useState('');
  const playLottie = useLottie();
  const playParticles = useParticles();
  const prevStatus = useRef(quest.submissionStatus);
  const status = detail?.submissionStatus;
  const takeReward = mainRewardLabel({ ...quest, ...(detail || {}), sponsored: quest.sponsored || detail?.sponsored });

  useEffect(() => {
    if (prevStatus.current !== 'APPROVED' && status === 'APPROVED') {
      playLottie?.();
      playParticles?.('questApproved', 4000);
    }
    prevStatus.current = status;
  }, [status]);

  if (!detail) {
    return <div className="quest-detail-loading">Загрузка...</div>;
  }
  if (detail.loadError) {
    return <LoadFailed text="Не удалось загрузить квест." onRetry={onChanged} />;
  }

  async function handleTake() {
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setMessage(null);
    setNeedsChannel(false);
    setGameLink(null);
    try {
      const res = await takeQuest(quest.id);
      const link = GAME_LINK[res.status] || null;
      const channel = res.status === 'NEEDS_CHANNEL_SUBSCRIPTION';
      setGameLink(link);
      setNeedsChannel(channel);
      setMessage(link || channel ? null : res.message);
      if (res.success) onChanged();
    } catch (e) {
      setMessage(errorText(e, NO_ANSWER));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  function openChannel(url) {
    const tg = window.Telegram?.WebApp;
    if (tg) {
      url.includes('t.me/') ? tg.openTelegramLink(url) : tg.openLink(url);
    } else {
      window.open(url, '_blank', 'noopener');
    }
  }

  // «Я подписался»: сервер сам проверит подписку и начислит награду (как кнопка в боте).
  async function handleChannelCheck() {
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setMessage(null);
    try {
      const res = await channelCheckQuest(quest.id);
      setMessage(res.message);
      if (res.success) onChanged();
    } catch (e) {
      setMessage(errorText(e, 'Не получилось, попробуйте чуть позже.'));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  async function handleSubmit() {
    if (!photo && !externalLink.trim()) {
      setMessage('Прикрепите скриншот или ссылку на подтверждение.');
      return;
    }
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setMessage(null);
    try {
      const res = await submitQuestReport(quest.id, { photo, externalLink, comment });
      setMessage(res.message);
      if (res.success) {
        setPhoto(null);
        setExternalLink('');
        setComment('');
        onChanged();
      }
    } catch (e) {
      setMessage(errorText(e, NO_ANSWER));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  // Спонсорская подписка на канал: сдаётся кнопкой «Я подписался», повторно не проходится.
  const seatsLine = detail.channelCheck && detail.seatsTotal != null
    ? <div className="quest-seats">👥 Осталось мест: <b>{detail.seatsLeft}</b> из {detail.seatsTotal}</div>
    : null;
  if (detail.channelCheck) {
    if (status === 'APPROVED') {
      return (
        <div>
          {seatsLine}
          <div className="quest-status quest-status-approved"><i className="ti ti-circle-check"></i> Подписка подтверждена, квест выполнен и оплачен</div>
        </div>
      );
    }
    if (detail.campaignClosed) {
      return (
        <div>
          {seatsLine}
          <div className="quest-status quest-status-pending">Мест больше нет.</div>
        </div>
      );
    }
    if (status === 'DRAFT') {
      return (
        <div className="quest-submit-form">
          {seatsLine}
          <div className="quest-go-hint">
            <div className="quest-go-hint-title">Подпишись на канал</div>
            <div className="quest-go-hint-text">Потом «Я подписался» — награда сразу.</div>
          </div>
          {detail.channelUrl && (
            <button className="quest-btn quest-btn-outline" disabled={busy} onClick={() => openChannel(detail.channelUrl)}>
              Открыть канал
            </button>
          )}
          <button className="quest-btn" disabled={busy} onClick={handleChannelCheck}>
            {busy ? 'Проверяем...' : 'Я подписался'}
          </button>
          {message && <div className="quest-message">{message}</div>}
        </div>
      );
    }
  }

  // Партнёрский квест банка (ОТП и др.): всё ведёт менеджер, отчётов нет (как в боте, sendPartnerManagerMission).
  // Признак - сам партнёр (как в боте), а не сумма от банка: у большинства партнёров bankRewardRub = 0
  if (detail.partnerKey) {
    if (status === 'DRAFT' && detail.partnerManagerFlow) {
      return (
        <div className="quest-submit-form">
          <div className="quest-go-hint">
            <div className="quest-go-hint-title">
              {detail.processingRub > 0
                ? `Квест активен. +${detail.processingRub.toLocaleString('ru-RU')} ₽ добавлены в «В обработке»`
                : (farmBank ? 'Заявка создана' : 'Квест активен')}
            </div>
            <div className="quest-go-hint-text">
              {(() => {
                const steps = bankDetailedSteps(detail.instruction, farmBank);
                if (steps) {
                  return steps.map((st, i) => (
                    <p key={i}><b>{KEYCAPS[i]} {st.head}</b>{st.body ? <><br />{st.body}</> : null}</p>
                  ));
                }
                return (
                  <>
                    {detail.partnerApplyUrl ? (
                      <p>1️⃣ «Оформить карту» → заявка.{detail.partnerApplyHint ? ` ${detail.partnerApplyHint}` : ''}</p>
                    ) : (
                      <p>1️⃣ Открой ссылку на заявку.</p>
                    )}
                    <p>2️⃣ Выполни условия. Награда придёт сама после одобрения банком.</p>
                  </>
                );
              })()}
            </div>
          </div>
          {detail.partnerApplyUrl && (
            <button className="quest-btn" onClick={() => openChannel(detail.partnerApplyUrl)}>💳 Оформить карту</button>
          )}
        </div>
      );
    }
    if (status === 'APPROVED') {
      return (
        <div>
          <div className="quest-status quest-status-approved"><i className="ti ti-circle-check"></i> Банк подтвердил. Награда начисляется автоматически, сообщение придёт в бот.</div>
        </div>
      );
    }
    if (status === 'REJECTED') {
      return (
        <div>
          <div className="quest-status quest-status-pending">Квест не засчитан{detail.moderatorComment ? `: ${detail.moderatorComment}` : ''}.</div>
        </div>
      );
    }
  }

  // Квест-веха (oneTimePerAccount) и внешние партнёрские авто-квесты — единственные случаи, где
  // повтор в принципе невозможен, поэтому только для них тупиковое сообщение навсегда. Для всех
  // остальных APPROVED-квестов (обычных с суточным кулдауном и decay-пилота без кулдауна вовсе)
  // показываем кнопку "Пройти ещё раз" — если кулдаун ещё не истёк, об этом скажет ответ сервера
  // при нажатии ("Этот квест можно выполнять не чаще 1 раза в ..."), а не молчаливый дед-энд.
  if (status === 'APPROVED' && (detail.externalAutoApprove || detail.oneTimePerAccount)) {
    return <div className="quest-status quest-status-approved"><i className="ti ti-circle-check"></i> Квест выполнен и оплачен</div>;
  }

  if (status === 'APPROVED') {
    const note = detail.repeatableNoCooldownEligible
      ? 'Засчитано! Повтор сегодня дешевле, завтра — полная награда.'
      : 'Оплачено. Повтор — после кулдауна.';
    return (
      <div>
        <div className="quest-status quest-status-approved" style={{ marginBottom: 8 }}>
          <i className="ti ti-circle-check"></i> {note}
        </div>
        <button className="quest-btn" disabled={busy} onClick={handleTake}>
          {busy ? 'Загрузка...' : 'Пройти ещё раз'}
        </button>
        {message && <div className="quest-message">{message}</div>}
      </div>
    );
  }

  if (status === 'PENDING') {
    return <div className="quest-status quest-status-pending"><i className="ti ti-clock"></i> Отчёт на проверке у модератора</div>;
  }

  if (detail.externalAutoApprove && status === 'DRAFT') {
    return (
      <>
        {(detail.sponsored || detail.externalAutoApprove) && <GoLink detail={detail} />}
        <div className="quest-status quest-status-pending"><i className="ti ti-clock"></i> Ждём подтверждения партнёра</div>
      </>
    );
  }

  if (detail.brawlAutoVerify && status === 'DRAFT') {
    const target = detail.autoVerifyTarget;
    const progress = detail.autoVerifyProgress;
    if (target != null && progress != null) {
      const pct = Math.min(100, Math.round((progress / target) * 100));
      return (
        <>
        <div className="quest-status quest-status-pending">
          <div><i className="ti ti-clock"></i> Считаем прогресс в {detail.gameName}</div>
          <div className="quest-progress-track">
            <div className="quest-progress-fill" style={{ width: pct + '%' }} />
            {/* Ступени как в боте (QuestProgressNotifier): половина пути и последний шаг; только для целей от 5 */}
            {target >= 5 && (
              <>
                <span className={`quest-progress-tick ${progress * 2 >= target ? 'reached' : ''}`} style={{ left: '50%' }} />
                <span className={`quest-progress-tick ${progress >= lastStepAt(target) ? 'reached' : ''}`} style={{ left: (lastStepAt(target) / target * 100) + '%' }} />
              </>
            )}
          </div>
          <div className="quest-progress-label">{progress} / {target}</div>
          {target >= 5 && progress < target && (
            <div className="quest-progress-hint">{stepHint(progress, target)}</div>
          )}
        </div>
        <GoPlayHint gameName={detail.gameName} auto />
        </>
      );
    }
    return (
      <>
      <div className="quest-status quest-status-pending">
        <i className="ti ti-check"></i> Квест взят
      </div>
      <GoPlayHint gameName={detail.gameName} auto />
      </>
    );
  }

  if (status === 'DRAFT' || status === 'REJECTED' || status === 'NEEDS_INFO') {
    return (
      <div className="quest-submit-form">
        {status === 'DRAFT' && detail.sponsored && <GoLink detail={detail} />}
        {status === 'DRAFT' && <GoPlayHint gameName={detail.gameName} />}
        {(status === 'REJECTED' || status === 'NEEDS_INFO') && detail.moderatorComment && (
          <div className="quest-mod-comment">
            <div className="quest-section-title">Комментарий модератора</div>
            <p>{detail.moderatorComment}</p>
          </div>
        )}
        <input
          type="file"
          accept="image/*,video/*"
          onChange={e => setPhoto(e.target.files?.[0] || null)}
          className="quest-file-input"
        />
        <input
          type="text"
          placeholder="Ссылка на подтверждение (необязательно)"
          value={externalLink}
          onChange={e => setExternalLink(e.target.value)}
          className="quest-text-input"
        />
        <textarea
          placeholder="Комментарий (необязательно)"
          value={comment}
          onChange={e => setComment(e.target.value)}
          className="quest-textarea"
        />
        <button className="quest-btn" disabled={busy} onClick={handleSubmit}>
          {busy ? 'Отправка...' : 'Отправить отчёт'}
        </button>
        {message && <div className="quest-message">{message}</div>}
      </div>
    );
  }

  return (
    <div>
      {seatsLine}
      {gameLink ? (
        <GameLinkForm link={gameLink} onLinked={handleTake} />
      ) : needsChannel ? (
        <ChannelGate onDone={handleTake} />
      ) : (
        <button className="quest-btn" disabled={busy} onClick={handleTake}>
          {busy ? 'Загрузка...' : detail.missionQuest ? (farmBank ? 'Оформить карту: мне 18+, я из РФ' : 'Взять квест: мне 18+, я из РФ') : (farmBank ? 'Оформить карту' : takeReward ? `Взять · ${takeReward}` : 'Взять квест')}
        </button>
      )}
      {message && (
        <div className="quest-message">
          {message}
          <PassUpsell message={message} />
        </div>
      )}
    </div>
  );
}

function QuestCard({ q, expanded, onToggle, details, onDetailChanged }) {
  const farm = useFarmMode();
  const fundRatio = useFundRatio();
  // Статус берём из уже подгруженного детейла квеста, если он есть (details обновляется сразу после
  // взятия/сдачи отчёта), иначе — из общего списка квестов игры (details ещё не запрашивался). Без этого
  // бейдж в свёрнутой карточке "Все квесты" оставался бы старым до перезагрузки всего списка игры.
  const detail = details[q.id];
  const submissionStatus = detail?.submissionStatus ?? q.submissionStatus;
  const brawlAutoVerify = detail?.brawlAutoVerify ?? q.brawlAutoVerify;
  const externalAutoApprove = detail?.externalAutoApprove ?? q.externalAutoApprove;

  // Бейдж "🆕 Новое" на каждой карточке был избыточен, когда сразу много квестов одной игры
  // становятся "новыми" одновременно (например, все квесты игры добавлены одним деплоем) —
  // вместо флажка подсвечиваем фон карточки, и только пока квест ещё не взят (после взятия
  // важнее статус прохождения, чем то, что квест недавно добавили).
  const isNew = q.highlightNew && !submissionStatus;

  const partnerKey = detail?.partnerKey ?? q.partnerKey;
  const bonusItem = detail?.bonusItem ?? q.bonusItem;
  // Проверяем и текст подарка: если у квеста награда сменится не на скин, картинка не останется
  const skinCard = bonusItem?.includes('скин ') ? SKIN_CARDS[partnerKey] : null;
  const statusLabel = submissionStatus === 'DRAFT' && (brawlAutoVerify || externalAutoApprove)
    ? 'Авто-отслеживание'
    : (STATUS_LABELS[submissionStatus] || submissionStatus);

  const status = submissionStatus ? { label: statusLabel, color: STATUS_COLORS[submissionStatus] || '#a0a4c0' } : null;
  const isUgc = q.gameName === 'UGC';
  const lockUrls = !!(q.sponsored || detail?.sponsored || detail?.externalAutoApprove || q.externalAutoApprove) && !submissionStatus;
  const cut = (t) => (lockUrls ? stripUrls(t) : t);
  // До взятия: только главное (название, награда, что сделать, кому доступно); подробности и ссылка после «Взять»
  const simple = lockUrls && !skinCard && !partnerKey && !details[q.id]?.missionQuest && !(brawlAutoVerify && !externalAutoApprove);
  const simpleTask = simple ? shortTask(cut(details[q.id]?.instruction), cut(details[q.id]?.description ?? q.description)) : '';
  const simpleWho = simple ? audienceLine(q.platform, `${cut(details[q.id]?.requirements)}\n${cut(details[q.id]?.description ?? q.description)}`) : '';
  const plaqueReward = submissionStatus === 'APPROVED' ? null : mainRewardLabel({ ...q, ...(details[q.id] || {}) });
  const rewards = skinCard ? skinPrizeLines(q, bonusItem, skinCard) : (
        <div className="q3-reward">
          {farm && partnerKey && <span className="reward-exc">💳 Увеличит лимит вывода</span>}
          {!(farm && partnerKey) && q.bankRewardRub > 0 && <span className="reward-exc">💳 {q.bankRewardRub.toLocaleString('ru-RU')} ₽ от банка</span>}
          {!(farm && partnerKey) && q.bonusItem && <span className="reward-xp">🎁 {q.bonusItem.replace(' на 1 месяц', '')}</span>}
          {!(farm && partnerKey) && !(q.rewardCoins === 0 && q.bankRewardRub > 0) && !(q.gameOfferReward && submissionStatus === 'APPROVED') && (
          q.gameOfferReward
            ? <span className="reward-exc">💎 {q.gameOfferReward}</span>
            : q.sponsorReward
            ? <span className="reward-exc">💰 {rub(q.rewardCoins)}</span>
            : q.ugcExcash
            ? <span className="reward-exc">💎 до 1 500 ₽ за ролик</span>
            : <span className="reward-exc"><i className="ti ti-coin"></i> {q.gameName === 'UGC' && !q.sponsored ? 'до 150 000' : q.rewardCoins.toLocaleString()} EXC{fundRatio != null && <> ({starsApprox(q.gameName === 'UGC' && !q.sponsored ? 150000 : q.rewardCoins, fundRatio)})</>}</span>
          )}
          {(details[q.id]?.rewardDiminished ?? q.rewardDiminished) && (
            <span className="reward-diminished">×½ лимит недели</span>
          )}
          {q.rewardXp > 0 && (
          <span className="reward-xp"><i className="ti ti-star"></i> {q.rewardXp} XP</span>
          )}
          {!q.sponsored && q.gameName !== 'UGC' && (q.ticketReward > 0 || CATEGORY_TICKETS[q.category]) && (
            <span className="reward-ticket">🎟 +{q.ticketReward > 0 ? q.ticketReward : CATEGORY_TICKETS[q.category]}</span>
          )}
        </div>
  );

  // что показать слева: скин, баннер площадки UGC, значок игрового партнёра или значок задания
  const art = skinCard ? { image: `/sponsored/skins/${partnerKey}.webp`, wideArt: true }
    : farm && partnerKey ? { image: '/sponsored/debit.webp', emoji: '💳', wideArt: true, photoArt: true }
    : isUgc ? { image: UGC_BANNERS[String(q.platform || '').toLowerCase()], emoji: '🤳', wideArt: true, photoArt: true }
    : q.sponsored && !partnerKey && GAME_BANNERS[q.gameName] ? { image: GAME_BANNERS[q.gameName], emoji: '🎮', wideArt: true, photoArt: true }
    : { emoji: q.sponsored ? (partnerKey ? '💳' : '🎮') : questIcon(q.title) };
  const meta = skinCard ? null : (
    <>
      {isNew && q.sponsored && <span className="q3-fire">⚡️ Новое</span>}
      {q.category && !q.sponsored && !isUgc && <span style={{ color: CATEGORY_COLORS[q.category] }}>{q.category}</span>}
      {q.durationDays > 0 && <span>⏱ {q.durationDays === 1 ? '24 ч' : q.durationDays + ' дн'}</span>}
      {isUgc && <span>{q.platform}</span>}
      {q.channelCheck && q.campaignClosed && !submissionStatus && <span>😔 Закрыт</span>}
      {q.channelCheck && !q.campaignClosed && q.seatsTotal != null && <span>👥 {q.seatsLeft} из {q.seatsTotal}</span>}
    </>
  );

  return (
    <QuestRow
      {...art}
      title={skinCard ? skinCard.bank : q.title}
      reward={rewards}
      note={skinCard ? <>{skinNameOf(bonusItem, skinCard)}<br />{skinCard.terms.join(' · ')}</> : null}
      meta={meta}
      status={status}
      highlight={isNew}
      onClick={() => onToggle(q.id)}
    >
      {expanded === q.id && (
        <QuestSheet onClose={() => onToggle(q.id)}>
          {skinCard && <img className="q3-sheet-art" src={`/sponsored/skins/${partnerKey}.webp`} alt="" onError={(e) => { e.currentTarget.style.display = 'none'; }} />}
          <div className="q3-sheet-head">
            <div className="q3-title">{q.title}</div>
            {rewards}
            {skinCard && <div className="q3-note">{skinNameOf(bonusItem, skinCard)}</div>}
          </div>
          {skinCard && (
            <div className="skin-terms">
              {skinCard.terms.map(t => <span key={t}>{TERM_ICONS[t] || '🛒'} {t}</span>)}
            </div>
          )}
        <div className="quest-detail">
          {simple ? (
            <div className="q-simple">
              {!partnerKey && GAME_BANNERS[q.gameName] && (
                <img className="sponsor-banner" src={GAME_BANNERS[q.gameName]} alt="" onError={(e) => { e.currentTarget.style.display = 'none'; }} />
              )}
              {q.gameName && <div className="q-simple-game">{q.gameName}</div>}
              {plaqueReward && <div className="q-simple-reward"><span>Ты получишь</span><b>{plaqueReward}</b></div>}
              {simpleTask && <div className="q-simple-row"><i className="ti ti-list-check"></i><div><span>Что нужно сделать</span><p>{simpleTask}</p></div></div>}
              {simpleWho && <div className="q-simple-row"><i className="ti ti-users"></i><div><span>Кому доступно</span><p>{simpleWho}</p></div></div>}
              <div className="q-simple-hint">Подробные шаги и ссылка откроются после «Взять»</div>
            </div>
          ) : (<>
          {brawlAutoVerify && !externalAutoApprove ? (
            <p className="quest-desc">
              {(details[q.id]?.description ?? q.description)
                ? renderTextWithLinks(details[q.id]?.description ?? q.description)
                : simplifyAutoInstruction(details[q.id]?.instruction)}
            </p>
          ) : (q.sponsored || details[q.id]?.sponsored) ? (
            <>
              {!skinCard && PARTNER_BANNERS[partnerKey] && (
                <img className="sponsor-banner" src={PARTNER_BANNERS[partnerKey]} alt="" />
              )}
              {!skinCard && !partnerKey && GAME_BANNERS[q.gameName] && (
                <img className="sponsor-banner" src={GAME_BANNERS[q.gameName]} alt="" onError={(e) => { e.currentTarget.style.display = 'none'; }} />
              )}
              {plaqueReward && (
                <div className="q-reward-plaque"><span>Награда за квест</span><b>{plaqueReward}</b></div>
              )}
              <SponsorDescription
                text={cut(plaqueReward ? String(details[q.id]?.description ?? q.description ?? '').replace(/^[ \t]*Награда:.*\n?/gm, '') : (details[q.id]?.description ?? q.description))}
                mission={!!details[q.id]?.missionQuest}
                instruction={cut(details[q.id]?.instruction)}
                requirements={cut(details[q.id]?.requirements)}
              />
            </>
          ) : (
            <>
              {q.gameName === 'UGC' && UGC_BANNERS[String(q.platform || '').toLowerCase()] && (
                <img className="sponsor-banner" src={UGC_BANNERS[String(q.platform).toLowerCase()]} alt="" onError={(e) => { e.currentTarget.style.display = 'none'; }} />
              )}
              <p className="quest-desc">{renderTextWithLinks(cut(details[q.id]?.description ?? q.description))}</p>
            </>
          )}
          {!(brawlAutoVerify && !externalAutoApprove) && !details[q.id]?.missionQuest && cut(details[q.id]?.instruction) && (
            <>
              <div className="quest-section-title">Как выполнить</div>
              <p className="quest-instruction">{renderTextWithLinks(cut(details[q.id].instruction))}</p>
            </>
          )}
          {q.gameName === 'UGC' && (
            <>
              {/* Игрок сам выбирает формат баннера: вертикальный или горизонтальный, любой подойдёт */}
              <a className="quest-btn" style={{ display: 'block', textAlign: 'center', textDecoration: 'none', marginTop: 8 }}
                href="/ugc/egc-banner-vertical.mp4" download="EGC-banner-vertical.mp4" target="_blank" rel="noopener noreferrer">
                📱 Скачать баннер: вертикальный
              </a>
              <a className="quest-btn" style={{ display: 'block', textAlign: 'center', textDecoration: 'none', marginTop: 8 }}
                href="/ugc/egc-banner.mp4" download="EGC-banner-horizontal.mp4" target="_blank" rel="noopener noreferrer">
                🖥 Скачать баннер: горизонтальный
              </a>
              <p className="quest-desc" style={{ marginTop: 6 }}>
                Обычный: с 6-й секунды, все 10 сек, без обрезки и ускорения.
              </p>
              <a className="quest-btn" style={{ display: 'block', textAlign: 'center', textDecoration: 'none', marginTop: 8 }}
                href="/ugc/egc-banner-rubli.mp4" download="EGC-banner-rubli.mp4" target="_blank" rel="noopener noreferrer">
                💸 Скачать баннер: «Токены на рубли»
              </a>
              <p className="quest-desc" style={{ marginTop: 6 }}>
                {'«Рубли»: в первой половине ролика, по центру, все 7 сек.\nФон в CapCut: «Оверлей» → «Удалить фон» → «Хромакей».'}
              </p>
              <a className="quest-btn" style={{ display: 'block', textAlign: 'center', textDecoration: 'none', marginTop: 8 }}
                href="/ugc/egc-plashka.png" download="EGC-plashka.png" target="_blank" rel="noopener noreferrer">
                🎮 Скачать плашку «Вакансия: игрок»
              </a>
              <p className="quest-desc" style={{ marginTop: 6 }}>
                Плашка: на экране весь ролик, на всю ширину.
              </p>
            </>
          )}
          {!(brawlAutoVerify && !externalAutoApprove) && !details[q.id]?.missionQuest && cut(details[q.id]?.requirements) && (
            <>
              <div className="quest-section-title">
                {(details[q.id]?.brawlAutoVerify || details[q.id]?.externalAutoApprove) ? 'ℹ️ Информация' : 'Требования'}
              </div>
              <p className="quest-requirements">{renderTextWithLinks(cut(details[q.id].requirements))}</p>
            </>
          )}
          {(details[q.id]?.rewardDiminished ?? q.rewardDiminished) && (
            <div className="quest-limit-note">{weeklyLimitText(q, details[q.id])}</div>
          )}
          {!q.ugcExcash && (details[q.id]?.egcPassBonusCoins > 0 || details[q.id]?.egcPassBonusXp > 0) && (
            <div className="quest-egc-note">
              ⭐ EGC Pass сверху к награде:{' '}
              {details[q.id].egcPassBonusCoins > 0 && `+${details[q.id].egcPassBonusCoins.toLocaleString()} EXC (+10%)`}
              {details[q.id].egcPassBonusCoins > 0 && details[q.id].egcPassBonusXp > 0 && ', '}
              {details[q.id].egcPassBonusXp > 0 && `+${details[q.id].egcPassBonusXp.toLocaleString()} XP (+5%)`}
            </div>
          )}
          {details[q.id]?.egcPassBoostExhausted && (
            <div className="quest-egc-note">⭐ EGC Pass: бонус +10% за этот месяц исчерпан — вернётся 1-го числа</div>
          )}
          </>)}
          <QuestActions
            quest={q}
            detail={details[q.id]}
            onChanged={() => onDetailChanged(q.id)}
          />
        </div>
        </QuestSheet>
      )}
    </QuestRow>
  );
}

function QuestBoostBanner() {
  // Буст с прошлого раза показываем сразу (таймер считается от времени окончания), свежий ответ подменяет его в фоне
  const boost = useSaved('questBoost', getQuestBoost).data;
  const [countdown, setCountdown] = useState(null);

  useEffect(() => {
    if (!boost?.active || !boost?.endsAt) { setCountdown(null); return; }
    const tick = () => {
      const diff = new Date(boost.endsAt).getTime() - Date.now();
      if (diff <= 0) { setCountdown(null); return; }
      const totalSeconds = Math.floor(diff / 1000);
      const h = String(Math.floor(totalSeconds / 3600)).padStart(2, '0');
      const m = String(Math.floor((totalSeconds % 3600) / 60)).padStart(2, '0');
      const s = String(totalSeconds % 60).padStart(2, '0');
      setCountdown(`${h}:${m}:${s}`);
    };
    tick();
    const timer = setInterval(tick, 1000);
    return () => clearInterval(timer);
  }, [boost?.active, boost?.endsAt]);

  if (!boost?.active || !countdown) return null;

  return (
    <div className="quest-boost-banner">
      {boost.percent != null && boost.percent % 100 !== 0
        ? `🔥 Буст выходных: +${boost.percent}% EXC за первые ${boost.maxQuests || 3} ${(boost.maxQuests || 3) < 5 ? 'квеста' : 'квестов'}!`
        : `🔥 Буст выходных ×${boost.multiplier}! EXC за квесты умножены`}
      <div className="quest-boost-banner-timer">Осталось: {countdown}</div>
    </div>
  );
}

// Лёгкие копии обложек из src/main/resources/game-covers; для остальных игр (Dota 2 и новых) картинка с сервера
const LOCAL_COVERS = {
  'Brawl Stars': 'brawl-stars', 'Clash Royale': 'clash-royale', 'Clash of Clans': 'clash-of-clans',
  'CS2': 'cs2', 'PUBG Mobile': 'pubg-mobile', 'PUBG PC': 'pubg-pc',
};

function GameCard({ name, active, onClick }) {
  const sources = [LOCAL_COVERS[name] && `${import.meta.env.BASE_URL}covers/${LOCAL_COVERS[name]}.jpg`, getGamePhotoUrl(name)].filter(Boolean);
  const [failedCount, setFailedCount] = useState(0);

  return (
    <button className={`game-card ${active ? 'active' : ''}`} onClick={onClick}>
      {failedCount < sources.length && (
        <img
          className="game-card-img"
          src={sources[failedCount]}
          alt={name}
          loading="lazy"
          decoding="async"
          onError={() => setFailedCount(n => n + 1)}
        />
      )}
      <div className="game-card-scrim" />
      <span className="game-card-name">{name}</span>
    </button>
  );
}

const BANK_CATS = ['debit', 'credit', 'mobile'];

function AllQuestsView({ expanded, details, onToggle, onDetailChanged, initialSection, onSectionChange, onCollapse }) {
  const farmMode = useFarmMode();
  const [activeSection, setActiveSection] = useState(initialSection === 'sponsored' ? 'sponsored' : 'gaming');
  useEffect(() => { onSectionChange?.(activeSection); }, [activeSection]);
  const [searchParams] = useSearchParams();
  const navigate = useNavigate();
  // ?from=withdraw: в банки пришли с экрана вывода, «Назад» возвращает туда
  const fromWithdraw = searchParams.get('from') === 'withdraw';
  const [sponsorCategory, setSponsorCategory] = useState(searchParams.get('cat') === 'banks' ? 'banks' : null);
  // «Игровые партнёры»: сортировка по награде, сначала большие (desc) или сначала малые (asc)
  const [rewardSort, setRewardSort] = useState('desc');
  // Раздел открывается с начала страницы, а не с места, где игрок листал список разделов
  useEffect(() => { window.scrollTo(0, 0); }, [sponsorCategory]);
  const [pickedGame, setPickedGame] = useState(null);
  const [difficulty, setDifficulty] = useState('');
  const [sort, setSort] = useState(0);

  const gamesState = useSaved('questGames', getGames, activeSection === 'gaming');
  // CS2, Dota 2 и PUBG PC всегда первые (12.12.2026, владелец), остальные - в порядке сервера
  const GAME_FIRST = ['CS2', 'Dota 2', 'PUBG PC'];
  const gameRank = g => { const i = GAME_FIRST.indexOf(g); return i === -1 ? GAME_FIRST.length : i; };
  const games = (gamesState.data || []).filter(name => name !== 'UGC')
    .map((g, i) => [g, i]).sort((a, b) => gameRank(a[0]) - gameRank(b[0]) || a[1] - b[1]).map(x => x[0]);
  const selectedGame = pickedGame || games[0] || null;
  const loadGameQuests = useCallback(() => getQuests(selectedGame), [selectedGame]);
  const gameState = useSaved(selectedGame ? `quests:${selectedGame}` : null, loadGameQuests, activeSection === 'gaming');
  const quests = gameState.data || [];
  const ugcState = useSaved('quests:UGC', loadUgcQuests, activeSection === 'ugc');
  // null - ещё узнаём; true - раздел закрыт на технические работы
  const [ugcClosed, setUgcClosed] = useState(null);
  useEffect(() => {
    if (activeSection !== 'ugc') return undefined;
    let cancelled = false;
    getUgcStatus().then(st => { if (!cancelled) setUgcClosed(st.closed); });
    return () => { cancelled = true; };
  }, [activeSection]);
  const ugcQuests = ugcState.data || [];
  const sponsoredState = useSaved('questsSponsored', getSponsoredQuests, activeSection === 'sponsored');
  const sponsoredQuests = sponsoredState.data || [];
  const overviewState = useSaved('sponsorOverview', getSponsoredOverview, activeSection === 'sponsored');
  // «Задания партнёров»: статус грузим вместе с разделами и помним на телефоне - карточка появляется сразу со всеми
  const flyerStatus = useSaved('flyerStatus', getFlyerStatus, activeSection === 'sponsored').data;
  const walletRub = useSaved('questsWallet', getWallet, activeSection === 'sponsored').data?.sponsorCoins;
  const sponsorOverview = overviewState.data;

  const loading = gameState.data === null && !gameState.failed;
  const ugcLoading = ugcState.data === null && !ugcState.failed;
  const sponsoredLoading = (sponsoredState.data === null && !sponsoredState.failed) || (sponsorOverview === null && !overviewState.failed);
  const failed = { games: gamesState.failed, game: gameState.failed, ugc: ugcState.failed, sponsored: sponsoredState.failed };

  // После выполнения квеста суммы «до N ₽» пересчитываем (выполненные в них не входят)
  function handleSponsorDetailChanged(id) {
    onDetailChanged(id);
    overviewState.reload();
    sponsoredState.reload();
  }

  // системная «Назад»: из раздела спонсоров к списку разделов
  const leaveSponsorCategory = () => {
    if (fromWithdraw && sponsorCategory === 'banks') { navigate('/wallet?section=withdraw'); return; }
    onCollapse(); setSponsorCategory(null);
  };
  useTelegramBack(activeSection === 'sponsored' && !!sponsorCategory, leaveSponsorCategory);

  // Клик по игре в ленте: список сразу под ней, прокручивать не нужно.
  function handleSelectGame(g) {
    if (g !== selectedGame) onCollapse();
    setPickedGame(g);
  }

  const difficulties = CATEGORY_ORDER.filter(cat => quests.some(q => q.category === cat));
  const shownDifficulty = difficulties.includes(difficulty) ? difficulty : '';
  // «по порядку»: как раньше - сначала без категории, затем по сложности
  const ordered = [...quests.filter(q => !q.category), ...CATEGORY_ORDER.flatMap(cat => quests.filter(q => q.category === cat))]
    .filter(q => !shownDifficulty || q.category === shownDifficulty);
  const shownQuests = sort === 0 ? ordered : [...ordered].sort((a, b) => (sort === 1 ? b.rewardCoins - a.rewardCoins : a.rewardCoins - b.rewardCoins));


  return (
    <>
      <QuestBoostBanner />

      {!(fromWithdraw && sponsorCategory === 'banks') && <div className="view-toggle quest-section-tabs">
        {QUEST_SECTIONS.map(s => (
          <button
            key={s.key}
            className={`view-tab ${activeSection === s.key ? 'active' : ''}`}
            onClick={() => { if (s.key !== activeSection) onCollapse(); setActiveSection(s.key); }}
          >
            {s.label}
          </button>
        ))}
      </div>}

      {activeSection === 'gaming' && (
        <>
          {gamesState.data === null && !gamesState.failed && <div className="game-section"><Skeleton tiles count={2} /></div>}
          {games.length > 0 && (
            <div className="q3-strip">
              {games.map(g => (
                <GameCard key={g} name={g} active={selectedGame === g} onClick={() => handleSelectGame(g)} />
              ))}
            </div>
          )}
          {(difficulties.length > 1 || quests.length > 1) && (
            <div className="q3-tools">
              {difficulties.length > 1 && ['', ...difficulties].map(d => (
                <button key={d || 'all'} type="button" className={`q3-chip ${shownDifficulty === d ? 'active' : ''}`} onClick={() => setDifficulty(d)}>{d || 'Все'}</button>
              ))}
              {quests.length > 1 && (
                <button type="button" className="q3-chip q3-chip-sort" onClick={() => setSort(v => (v + 1) % SORTS.length)}>{SORTS[sort]}</button>
              )}
            </div>
          )}
          {failed.games && <div className="game-section"><LoadFailed text="Не удалось загрузить игры." onRetry={gamesState.reload} /></div>}

          <div>
            {failed.game && <LoadFailed text="Не удалось загрузить квесты." onRetry={gameState.reload} />}
            {loading && (
              <div className="category-section">
                {[1,2,3].map(i => <QuestSkeleton key={i} />)}
              </div>
            )}
            {!loading && (
              <div className="category-section">
                {shownQuests.map(q => (
                  <QuestCard key={q.id} q={q} expanded={expanded} onToggle={onToggle} details={details} onDetailChanged={onDetailChanged} />
                ))}
              </div>
            )}
          </div>
        </>
      )}

      {activeSection === 'sponsored' && (
        <>
          {sponsoredLoading && !sponsorOverview && <div className="category-section"><Skeleton /></div>}
          {failed.sponsored && <div className="category-section"><LoadFailed text="Не удалось загрузить квесты." onRetry={() => { sponsoredState.reload(); overviewState.reload(); }} /></div>}
          {!sponsorCategory && sponsorOverview && (
            <>
              {(() => {
                // Главный экран «Спонсоров», вариант 3 (03.12.2026): строка с суммой и прогрессом, разделы - крупные карточки-картинки
                const cats = sponsorOverview.categories.filter(c => c.count > 0 && !(farmMode && BANK_CATS.includes(c.key)));
                const total = cats.reduce((n, c) => n + c.count, 0);
                const hasDone = cats.length > 0 && cats.every(c => c.done != null);
                const doneAll = hasDone ? cats.reduce((n, c) => n + c.done, 0) : 0;
                return (
                  <>
                    <div className="sp-top">
                      {!farmMode && (
                      <div>
                        <div className="sp-top-label">Можно получить</div>
                        <div className="sp-top-sum">{sponsorOverview.prizeRub > 0 ? `до ${sponsorOverview.prizeRub.toLocaleString('ru-RU')} ₽` : 'Всё получено'}</div>
                      </div>
                      )}
                      <div className="sp-top-side">
                        <div className="sp-top-label">{hasDone ? 'выполнено' : 'квестов'}</div>
                        <b>{hasDone ? `${doneAll} из ${total}` : total}</b>
                      </div>
                    </div>
                    <div className="sp-cats">
                      {cats.map(c => {
                        const left = c.done != null ? c.count - c.done : null;
                        return (
                          <button key={c.key} type="button" className="sp-cat" onClick={() => setSponsorCategory(c.key)}>
                            <img src={`/sponsored/${c.key}.webp`} alt={c.title} loading="lazy" style={{ objectPosition: SPONSOR_CAT_FOCUS[c.key] || '50% 50%' }}
                              onError={(e) => { e.currentTarget.style.display = 'none'; }} />
                            <span className="sp-cat-info">
                              <span className="sp-cat-text">
                              <b className="sp-cat-title">{c.title}</b>
                              <span className="sp-cat-left">
                                {left === 0 ? <span className="sp-cat-done">✓ Всё выполнено</span>
                                  : <>{left != null ? `осталось ${left}` : `${c.count} ${pluralQuests(c.count)}`}{c.premium && !farmMode && <span className="sp-cat-chip">скины</span>}</>}
                              </span>
                              </span>
                              {!farmMode && c.prizeRub > 0 && left !== 0 && <span className="sp-cat-sum">до {c.prizeRub.toLocaleString('ru-RU')} ₽</span>}
                            </span>
                          </button>
                        );
                      })}
                    </div>
                    <FlyerCard status={flyerStatus} />
                  </>
                );
              })()}
            </>
          )}
          {sponsorCategory && sponsorOverview && (() => {
            // «banks» - виртуальный раздел: дебетовые и кредитные карты, открывается только из кошелька (кнопка «Выбрать банк»)
            const isBanks = sponsorCategory === 'banks';
            const cat = isBanks ? { key: 'banks', title: 'Выбери банк', prizeRub: 0, premium: false } : sponsorOverview.categories.find(c => c.key === sponsorCategory);
            let list = sponsoredQuests.filter(q => isBanks ? (q.sponsorCategory === 'debit' || q.sponsorCategory === 'credit') : q.sponsorCategory === sponsorCategory);
            const sortable = sponsorCategory === 'games';
            if (sortable) {
              // Максимум награды в рублях: из подписи «до 54 ₽» / «87,21 ₽», иначе из суммы квеста
              const rewardKey = q => {
                const m = String(q.gameOfferReward || '').match(/(\d[\d\s]*(?:[.,]\d+)?)/);
                if (m) return parseFloat(m[1].replace(/\s/g, '').replace(',', '.')) || 0;
                return q.sponsorReward ? (q.rewardCoins || 0) / 100 : 0;
              };
              const dir = rewardSort === 'asc' ? 1 : -1;
              // «Сначала новые»: новые (огонёк) выше, внутри групп - по награде от большей к меньшей
              list = rewardSort === 'new'
                ? [...list].sort((a, b) => (b.highlightNew ? 1 : 0) - (a.highlightNew ? 1 : 0) || rewardKey(b) - rewardKey(a))
                : [...list].sort((a, b) => dir * (rewardKey(a) - rewardKey(b)));
            }
            return (
              <div className="category-section">
                <button className="sponsor-back" onClick={leaveSponsorCategory}>{fromWithdraw && sponsorCategory === 'banks' ? '← Кошелёк' : '← Разделы'}</button>
                <div className="sponsor-title">{cat?.title}</div>
                {!farmMode && cat && (cat.prizeRub > 0 || cat.premium) && walletRub == null && (
                  <div className="sponsor-prize">
                    🎁 В этом разделе: {cat.prizeRub > 0 ? `до ${cat.prizeRub.toLocaleString('ru-RU')} ₽` : ''}{cat.premium ? `${cat.prizeRub > 0 ? ', включая ' : ''}скины CS2 в Steam` : ''}
                  </div>
                )}
                {walletRub != null && !(isBanks && fromWithdraw) && (
                  <div className={`sponsor-balance${(!farmMode && (cat?.prizeRub > 0 || cat?.premium)) ? '' : ' single'}`}>
                    <div><span>Твой баланс</span><b>{rub(walletRub)}</b></div>
                    {!farmMode && (cat?.prizeRub > 0 || cat?.premium) && (
                      <div className="sponsor-balance-prize">
                        <span>Можно получить</span>
                        <b>{cat.prizeRub > 0 ? `до ${cat.prizeRub.toLocaleString('ru-RU')} ₽` : 'скины CS2'}</b>
                        {cat.premium && cat.prizeRub > 0 && <span className="sponsor-balance-extra">+ скины CS2 в Steam</span>}
                      </div>
                    )}
                  </div>
                )}
                {sortable && list.length > 1 && (
                  <div className="reward-sort">
                    <button type="button" className={rewardSort === 'new' ? 'active' : ''} onClick={() => setRewardSort('new')}>🔥 Сначала новые</button>
                    <button type="button" className={rewardSort === 'desc' ? 'active' : ''} onClick={() => setRewardSort('desc')}>Награда ↓</button>
                    <button type="button" className={rewardSort === 'asc' ? 'active' : ''} onClick={() => setRewardSort('asc')}>Награда ↑</button>
                  </div>
                )}
                {list.length === 0 && <div className="quest-empty-section">Пока заданий нет.</div>}
                {list.map(q => (
                  <QuestCard key={q.id} q={q} expanded={expanded} onToggle={onToggle} details={details} onDetailChanged={handleSponsorDetailChanged} />
                ))}
              </div>
            );
          })()}
          {/* Запасной вид, пока бэкенд без разделов (старая версия): плоский список, как раньше */}
          {!sponsorOverview && !sponsoredLoading && !failed.sponsored && sponsoredQuests.length === 0 && (
            <div className="quest-empty-section">Спонсорских квестов пока нет</div>
          )}
          {!sponsorOverview && !sponsoredLoading && sponsoredQuests.length > 0 && (
            <div className="category-section">
              {sponsoredQuests.map(q => (
                <QuestCard key={q.id} q={q} expanded={expanded} onToggle={onToggle} details={details} onDetailChanged={handleSponsorDetailChanged} />
              ))}
            </div>
          )}
        </>
      )}

      {activeSection === 'ugc' && ugcClosed === null && <div className="category-section"><Skeleton /></div>}
      {activeSection === 'ugc' && ugcClosed === true && (
        <div className="quest-empty-section">
          <div style={{ fontSize: 40 }}>🛠</div>
          <b>Технические работы</b>
          <div>Раздел UGC временно закрыт.</div>
        </div>
      )}
      {activeSection === 'ugc' && ugcClosed === false && (
        <>
          {ugcLoading && <div className="category-section"><Skeleton /></div>}
          {failed.ugc && <div className="category-section"><LoadFailed text="Не удалось загрузить квесты." onRetry={ugcState.reload} /></div>}
          {!ugcLoading && !failed.ugc && ugcQuests.length === 0 && (
            <div className="quest-empty-section">Нет активных контент-квестов</div>
          )}
          {!ugcLoading && ugcQuests.length > 0 && (
            <div className="category-section">
              {ugcQuests.map(q => (
                <QuestCard key={q.id} q={q} expanded={expanded} onToggle={onToggle} details={details} onDetailChanged={onDetailChanged} />
              ))}
            </div>
          )}
        </>
      )}

      {activeSection === 'ads' && (
        <div className="category-section">
          <AdRewardCard placement="quests" />
        </div>
      )}
    </>
  );
}

function MyQuestsView({ expanded, details, onToggle, onDetailChanged, kind, onKindChange }) {
  const fundRatio = useFundRatio();
  const mine = useSaved('myQuests', getMyQuests);
  const { data: myQuests, failed: error, reload } = mine;
  const [cancelTarget, setCancelTarget] = useState(null);
  // onDetailChanged (=loadDetail в родителе) не обёрнут в useCallback — новая ссылка на каждый
  // рендер. Держим текущие expanded/onDetailChanged в ref, чтобы не пересоздавать интервал ниже
  // на каждый чих родителя (эффект с пустыми зависимостями настраивается один раз при монтировании).
  const expandedRef = useRef(expanded);
  const onDetailChangedRef = useRef(onDetailChanged);
  expandedRef.current = expanded;
  onDetailChangedRef.current = onDetailChanged;

  useEffect(() => {
    // Авто-верификация (Brawl Stars/Clash/Dota/CS2/PUBG) засчитывает квест в фоне на сервере —
    // без опроса игрок видел бы старый статус ("Авто-отслеживание", 0/N), пока не выйдет и не
    // зайдёт заново на этот экран. Обновление в чате бота приходит всегда, но если игрок сидит
    // именно тут в ожидании — экран должен обновляться сам. reload() обновляет сам список (бейджи
    // статуса свёрнутых карточек), а onDetailChanged(expanded) — прогресс-бар РАЗВЁРНУТОЙ карточки
    // (он читается из отдельного details[id], а не из списка) — без второго вызова прогресс-бар
    // у открытой карточки не двигался бы, пока список рядом уже обновился.
    function tick() {
      // свёрнутое приложение не опрашиваем; при возвращении сработает onVisible
      if (document.visibilityState === 'hidden') return;
      reload();
      if (expandedRef.current != null) onDetailChangedRef.current(expandedRef.current);
    }
    if (expandedRef.current != null) onDetailChangedRef.current(expandedRef.current);
    const interval = setInterval(tick, 15000);
    function onVisible() { if (document.visibilityState === 'visible') tick(); }
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      clearInterval(interval);
      document.removeEventListener('visibilitychange', onVisible);
    };
  }, []);

  // отмена только после подтверждения в окне; ошибка сервера показывается там же
  async function confirmCancel() {
    try {
      const res = await cancelMyQuest(cancelTarget.submissionId);
      if (res.success && expandedRef.current === cancelTarget.questId) onToggle(cancelTarget.questId);
      return { success: res.success, message: res.message };
    } finally {
      reload();
    }
  }

  const cancelSheet = cancelTarget && (
    <PurchaseSheet
      title="Отменить квест?"
      subtitle={cancelTarget.title}
      buyLabel="Да, отменить"
      noAnswerText={NO_ANSWER}
      onBuy={confirmCancel}
      onClose={() => setCancelTarget(null)}
    >
      <p className="sheet-hint">{cancelTarget.status === 'DRAFT' ? 'Прогресс по квесту не сохранится.' : 'Отправленный отчёт тоже отменится.'}</p>
    </PurchaseSheet>
  );

  if (error && myQuests === null) {
    return <div className="category-section" style={{ marginTop: 12 }}><LoadFailed text="Не удалось загрузить квесты." onRetry={reload} /></div>;
  }

  if (myQuests === null) {
    return <div className="category-section" style={{ marginTop: 12 }}><Skeleton /></div>;
  }

  const gameCount = myQuests.filter(m => !m.sponsoredKind).length;
  const sponsorCount = myQuests.filter(m => m.sponsoredKind).length;
  const shownQuests = myQuests.filter(m => !!m.sponsoredKind === (kind === 'sponsored'));
  const kindToggle = (
    <div className="view-toggle" style={{ padding: '8px 0 16px' }}>
      <button className={`view-tab ${kind !== 'sponsored' ? 'active' : ''}`} onClick={() => onKindChange('game')}>Мои игровые{gameCount > 0 ? ` · ${gameCount}` : ''}</button>
      <button className={`view-tab ${kind === 'sponsored' ? 'active' : ''}`} onClick={() => onKindChange('sponsored')}>Мои спонсорские{sponsorCount > 0 ? ` · ${sponsorCount}` : ''}</button>
    </div>
  );

  // Одна и та же обёртка и для пустого списка, и для списка: переключатель не сдвигается при смене вкладки
  return (
    <div className="category-section" style={{ marginTop: 12 }}>
      {cancelSheet}
      {kindToggle}
      {error && <LoadFailed text="Список не обновился." onRetry={reload} />}
      {shownQuests.length === 0 && (
        <div className="my-empty">
          {kind === 'sponsored'
            ? 'Пока пусто. Возьми квест: «Все квесты» → «Спонсоры».'
            : 'Пока пусто. Возьми квест в «Все квесты».'}
        </div>
      )}
      {shownQuests.map(m => {
        const label = m.status === 'DRAFT' && (m.brawlAutoVerify || m.externalAutoApprove) ? 'Авто-отслеживание' : (STATUS_LABELS[m.status] || m.status);
        const reward = (
          <div className="q3-reward">
            {m.bankRewardRub > 0 && <span className="reward-exc">💳 {m.bankRewardRub.toLocaleString('ru-RU')} ₽ от банка</span>}
            {m.ugcExcash && <span className="reward-exc">💎 до 1 500 ₽</span>}
            {!m.ugcExcash && !(m.rewardCoins === 0 && m.bankRewardRub > 0) && (
              m.sponsorReward
                ? <span className="reward-exc">💰 {rub(m.rewardCoins)}</span>
                : <span className="reward-exc"><i className="ti ti-coin"></i> {m.rewardCoins.toLocaleString()} EXC{fundRatio != null && <> ({starsApprox(m.rewardCoins, fundRatio)})</>}</span>
            )}
            {m.rewardXp > 0 && (
              <span className="reward-xp"><i className="ti ti-star"></i> {m.rewardXp} XP</span>
            )}
          </div>
        );
        const left = m.status === 'DRAFT' ? timeLeft(m.expiresAt) : null;
        const cover = LOCAL_COVERS[m.gameName] ? `${import.meta.env.BASE_URL}covers/${LOCAL_COVERS[m.gameName]}.jpg` : null;
        return (
          <div key={m.submissionId} className="q3-photo">
            <QuestRow
              image={cover}
              wideArt={!!cover}
              emoji={m.sponsoredKind ? '💼' : questIcon(m.title)}
              title={m.title}
              reward={reward}
              status={{ label, color: STATUS_COLORS[m.status] || '#a0a4c0' }}
              meta={<>{left && <span>⏱ {left}</span>}<span>{m.gameName}</span></>}
              progress={m.status === 'DRAFT' && m.autoVerifyTarget > 0 && m.autoVerifyProgress != null ? { value: m.autoVerifyProgress, max: m.autoVerifyTarget } : null}
              onClick={() => onToggle(m.questId)}
            >
              {expanded === m.questId && (
                <QuestSheet onClose={() => onToggle(m.questId)}>
                  <div className="q3-sheet-head">
                    <div className="q3-title">{m.title}</div>
                    {reward}
                  </div>
                  <QuestActions
                    quest={{ id: m.questId, title: m.title, rewardXp: m.rewardXp, rewardCoins: m.rewardCoins }}
                    detail={details[m.questId]}
                    onChanged={() => { onDetailChanged(m.questId); reload(); }}
                  />
                  {CANCELABLE_STATUSES.includes(m.status) && (
                    <button
                      className="quest-btn quest-btn-secondary"
                      style={{ marginTop: 8 }}
                      onClick={() => setCancelTarget(m)}
                    >
                      Отменить квест
                    </button>
                  )}
                </QuestSheet>
              )}
            </QuestRow>
          </div>
        );
      })}
    </div>
  );
}

function TournamentLeaderboard({ id }) {
  const [entries, setEntries] = useState(null);

  const [failed, setFailed] = useState(false);
  const load = () => { setFailed(false); getTournamentLeaderboard(id).then(setEntries).catch(() => setFailed(true)); };

  useEffect(() => { load(); }, [id]);

  if (failed) return <LoadFailed text="Список не загрузился." onRetry={load} />;

  if (entries === null) return <div className="quest-detail-loading">Загрузка...</div>;
  if (entries.length === 0) return <div className="quest-message">Пока никто не записался.</div>;

  return (
    <div className="category-section" style={{ padding: 0, marginTop: 8 }}>
      {entries.slice(0, 20).map(e => (
        <div key={e.rank} className="quest-meta" style={{ padding: '6px 0' }}>
          <span>{e.rank}. {e.nickname}</span>
          {e.prizeExc > 0 && <span className="reward-exc">🏆 +{e.prizeExc} EXC</span>}
        </div>
      ))}
      {entries.length > 20 && <div className="quest-message">...и ещё {entries.length - 20}</div>}
    </div>
  );
}

function TournamentView() {
  const [tournament, setTournament] = useState(undefined);
  const [loadFailed, setLoadFailed] = useState(false);
  const [confirmJoin, setConfirmJoin] = useState(false);
  const [bannerFailed, setBannerFailed] = useState(false);

  function reload() {
    setLoadFailed(false);
    // 404 - турнира действительно нет; остальное - сбой, а не «турниров нет»
    getTournament().then(setTournament).catch(e => {
      if (e?.response?.status === 404) setTournament(null); else setLoadFailed(true);
    });
  }

  useEffect(() => { reload(); }, []);
  useEffect(() => { setBannerFailed(false); }, [tournament?.id]);

  async function handleJoin() {
    const res = await joinTournament(tournament.id);
    if (res.success) reload();
    return res;
  }

  if (loadFailed && !tournament) {
    return <div className="category-section" style={{ marginTop: 12 }}><LoadFailed text="Не удалось загрузить турнир." onRetry={reload} /></div>;
  }
  if (tournament === undefined) return <div className="page-center">Загрузка...</div>;
  if (tournament === null) {
    return <div className="page-center">⏳ Активных турниров нет. Следите за новостями клуба!</div>;
  }

  const isReg = tournament.status === 'REGISTRATION';
  const isActive = tournament.status === 'ACTIVE';

  return (
    <div className="category-section" style={{ marginTop: 12 }}>
      <div className="quest-card" style={{ cursor: 'default' }}>
        {!bannerFailed && (
          <img
            className="tournament-banner"
            src={getTournamentPhotoUrl(tournament.id)}
            alt={tournament.name}
            loading="lazy"
            onError={() => setBannerFailed(true)}
          />
        )}
        <div className="quest-top">
          <div className="quest-title">📌 {tournament.name}</div>
        </div>
        <div className="quest-meta" style={{ marginBottom: 8 }}>
          {tournament.gameName && <span>🎮 {tournament.gameName}</span>}
          <span>👥 {tournament.entryCount} участников</span>
        </div>
        {tournament.description && (
          <p className="quest-desc" style={{ margin: '0 0 8px' }}>{tournament.description}</p>
        )}
        <p className="quest-desc" style={{ margin: '0 0 8px' }}>
          💰 Взнос: <b>{tournament.entryFeeExc.toLocaleString()} EXC</b><br />
          🏅 Призовой фонд: <b>{tournament.prizePoolExc.toLocaleString()} EXC</b><br />
          {tournament.startDate && <>🔒 Закрытие регистрации: {tournament.startDate} (UTC)<br /></>}
          {tournament.endDate && <>⏰ Финиш: {tournament.endDate} (UTC)<br /></>}
        </p>
        {(isReg || isActive) && (
          <p className="quest-desc" style={{ margin: '0 0 8px' }}>
            {isActive ? '🔥 Идёт турнир: больше всех квестов — победа.' : 'Идёт регистрация.'}<br />
            🥇 1 место — 60% призового фонда<br />
            🥈-🥉 2–10 места — остаток фонда поровну
          </p>
        )}

        {isReg && !tournament.entered && (
          <button className="quest-btn" onClick={() => setConfirmJoin(true)}>
            ⚔️ Участвовать ({tournament.entryFeeExc.toLocaleString()} EXC)
          </button>
        )}
        {confirmJoin && (
          <PurchaseSheet
            title="Участвовать в турнире?"
            subtitle={tournament.name}
            priceText={`${tournament.entryFeeExc.toLocaleString('ru-RU')} EXC`}
            cost={tournament.entryFeeExc}
            buyLabel={`Внести ${tournament.entryFeeExc.toLocaleString('ru-RU')} EXC`}
            noAnswerText="Не получили ответ. Прежде чем повторять, проверь баланс и участие."
            onBuy={handleJoin}
            onClose={() => setConfirmJoin(false)}
          />
        )}
        {tournament.entered && <div className="quest-status quest-status-approved" style={{ marginTop: 16 }}>Вы зарегистрированы</div>}

        {(tournament.entered || isActive) && (
          <>
            <div className="quest-section-title" style={{ marginTop: 12 }}>Список участников</div>
            <TournamentLeaderboard id={tournament.id} />
          </>
        )}
      </div>
    </div>
  );
}

export default function QuestsPage() {
  const farmMode = useFarmMode();
  const [searchParams] = useSearchParams();
  const initialSection = searchParams.get('section');
  // ?view=mine - переход сразу в «Мои квесты» (карточка «Квесты» в профиле)
  const [view, setView] = useState(searchParams.get('view') === 'mine' ? 'mine' : 'all');
  const [expanded, setExpanded] = useState(null);
  const [details, setDetails] = useState({});
  const [, setAllSection] = useState('gaming');
  const [myKind, setMyKind] = useState('game');

  function loadDetail(id) {
    // повтор после сбоя: снова показываем «Загрузка...»
    setDetails(prev => (prev[id]?.loadError ? { ...prev, [id]: undefined } : prev));
    getQuestDetail(id)
      .then(d => setDetails(prev => ({ ...prev, [id]: d })))
      // уже загруженную карточку сбой фонового обновления не трогает
      .catch(() => setDetails(prev => (prev[id] ? prev : { ...prev, [id]: { loadError: true } })));
  }

  useTelegramBack(expanded !== null, () => setExpanded(null));

  function toggleExpand(id) {
    if (expanded === id) {
      setExpanded(null);
      return;
    }
    setExpanded(id);
    loadDetail(id);
  }

  function switchView(v) {
    setView(v);
    setExpanded(null);
  }

  return (
    <div className="quests-page">
      {!(searchParams.get('cat') === 'banks' && searchParams.get('from') === 'withdraw') && <div className="view-toggle">
        <button className={`view-tab ${view === 'all' ? 'active' : ''}`} onClick={() => switchView('all')}>
          Все квесты
        </button>
        <button className={`view-tab ${view === 'mine' ? 'active' : ''}`} onClick={() => switchView('mine')}>
          Мои квесты
        </button>
      </div>}

      {view === 'all' && <AllQuestsView expanded={expanded} details={details} onToggle={toggleExpand} onDetailChanged={loadDetail} initialSection={initialSection} onSectionChange={setAllSection} onCollapse={() => setExpanded(null)} />}
      {view === 'mine' && <MyQuestsView expanded={expanded} details={details} onToggle={toggleExpand} onDetailChanged={loadDetail} kind={myKind} onKindChange={setMyKind} />}
      {view === 'tournament' && <TournamentView />}
    </div>
  );
}
