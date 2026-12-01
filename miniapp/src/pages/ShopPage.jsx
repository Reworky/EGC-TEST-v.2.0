import { useEffect, useState } from 'react';
import { getDonateCatalog, getCs2Skins, getCs2Cases, getWallet, getShopItems, getShopStats, purchaseItem, getMyRewards, getProfile, getPerksState, purchasePerk, sendGiftBoost, sendExcTransfer, cancelReward, equipFrame, getStarsInvoiceLink, getStarsPrices } from '../api/client';
import { openStarsInvoice } from '../utils/stars';
import BackButton from '../components/BackButton';
import PurchaseSheet from '../components/PurchaseSheet';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import { useSaved, pendingLabel } from '../hooks/useSaved';
import { peekSaved, save } from '../utils/savedData';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { errorText } from '../utils/errorText';
import DonateView from './DonateView';
import './QuestsPage.css';
import PassUpsell from '../components/PassUpsell';
import './ShopPage.css';

const PERK_CATEGORIES = [
  {
    title: 'Бусты',
    items: [
      { key: 'xpboost24', title: '⚡ XP +20% • 24ч', price: 4000, blockedBy: 'xpBoostActive', activeUntilField: 'xpBoostUntil', description: 'С Pass +40% XP. Бустов в сутки: 3 (с Pass — 5).' },
      { key: 'xpboost72', title: '⚡ XP +20% • 72ч', price: 10000, blockedBy: 'xpBoostActive', activeUntilField: 'xpBoostUntil', description: 'С Pass +40% XP. Бустов в сутки: 3 (с Pass — 5).' },
      { key: 'excboost24', title: '⚡ EXC +20% • 24ч', price: 4000, blockedBy: 'excBoostActive', activeUntilField: 'excBoostUntil' },
      { key: 'excboost72', title: '⚡ EXC +20% • 72ч', price: 10000, blockedBy: 'excBoostActive', activeUntilField: 'excBoostUntil' },
      { key: 'doubleboost24', title: '⚡⚡ Двойной буст • 24ч', price: 6500, hideIf: s => s.xpBoostActive || s.excBoostActive },
    ],
  },
  {
    title: 'Квесты',
    items: [
      { key: 'insurance', title: '🛡️ Страховка провала', price: 1500, blockedBy: 'insuranceActive', description: 'Повторная отправка отклонённого отчёта без штрафа.' },
      { key: 'passinsurance', title: '🛡️ Страховка по EGC Pass', price: 0, blockedBy: 'passInsuranceUsed', activeLabel: 'Уже взята в этом месяце', hideIf: s => !s.egcPass, description: 'Бесплатно раз в месяц.' },
      { key: 'extraslot', title: '📂 Доп. слот квеста 48ч', price: 3500, blockedBy: 'extraSlotActive', activeUntilField: 'extraSlotUntil', description: '+1 квест одновременно на 48ч. Пауза 1 час между квестами остаётся. 3-й слот — только с EGC Pass.' },
      { key: 'cooldown', title: '⏱️ Снятие кулдауна', price: 3000, blockedBy: 'cooldownBypassActive', activeLabel: 'Ждёт квест с кулдауном', description: 'Сработает на следующем квесте с кулдауном, лимит «1 квест в час» остаётся. 2 в сутки (с Pass — 4). Без активного кулдауна не купить. Неиспользованное можно вернуть.' },
    ],
  },
  {
    title: 'Кастомизация',
    items: [
      { key: 'title_basic', title: '🌱 Новый игрок', price: 1500, description: 'Титул отображается в профиле.' },
      { key: 'title_rare', title: '🔥 Квест-хантер', price: 4500, description: 'Титул отображается в профиле.' },
      { key: 'title_epic', title: '👑 Элита клуба', price: 7500, description: 'Титул отображается в профиле.' },
    ],
  },
];

// Игры с донатом за реальные деньги (Купикод). Ключ - название карточки магазина, значение - gameKey каталога доната (GemPurchaseService).
const STEAM_CARD = 'Пополнение Steam';
const DONATE_GAMES = {
  [STEAM_CARD]: 'steam_topup',
  'Brawl Stars': 'brawl_stars',
  'Clash Royale': 'clash_royale',
  'Clash of Clans': 'clash_of_clans',
  'PUBG Mobile': 'pubg_mobile',
  'PUBG PC': 'pubg_pc',
};

// Порядок карточек на первом экране «Товаров» (29.11.2026, владелец), как в боте: Telegram Stars (отдельная карточка перед списком),
// CS2, пополнение Steam, PUBG, Supercell, остальное.
const CARD_ORDER = ['CS2', STEAM_CARD, 'PUBG Mobile', 'PUBG PC', 'Brawl Stars', 'Clash Royale', 'Clash of Clans'];

// Карточки на первом экране: картинка (из баннеров бота) или пустой градиент. Значков и подписей нет - только название (позже будут логотипы игр).
const GAME_META = {
  'Brawl Stars': { img: 'brawl_stars' },
  'Clash Royale': { img: 'clash_royale' },
  'Clash of Clans': { img: 'clash_of_clans' },
  'CS2': { img: 'cs2' },
  'PUBG Mobile': { img: 'pubg_mobile' },
  'PUBG PC': { img: 'pubg_pc' },
};

// Telegram Stars - это вывод EXC, он оформляется в боте.
function openStarsInBot() {
  const url = 'https://t.me/invitetogamebot?start=shopstars';
  const tg = window.Telegram?.WebApp;
  if (tg) tg.openTelegramLink(url); else window.open(url, '_blank', 'noopener');
}

const STATUS_LABELS = {
  PENDING: <><i className="ti ti-clock"></i> На проверке</>,
  IN_PROGRESS: <><i className="ti ti-clock"></i> В обработке</>,
  APPROVED: <><i className="ti ti-circle-check"></i> Выдано</>,
  REJECTED: <><i className="ti ti-circle-x"></i> Отклонено</>,
  CANCELLED: <><i className="ti ti-circle-x"></i> Отменено</>,
};
const STATUS_COLORS = {
  PENDING: '#ffa726',
  IN_PROGRESS: '#ffa726',
  APPROVED: '#66bb6a',
  REJECTED: '#ef5350',
  CANCELLED: '#888',
};

function ShopItemCard({ item, expanded, onToggle, onPurchased, ownedFrames, activeFrame, pending }) {
  const frameKey = item.avatarFrameImage;
  const isFrame = !!frameKey;
  const isOwned = isFrame && ownedFrames?.includes(frameKey);
  const isActive = isFrame && activeFrame === frameKey;
  const price = `${item.effectivePrice.toLocaleString('ru-RU')} EXC`;

  async function equip() {
    await equipFrame(frameKey);
    onPurchased();
    return { success: true, message: 'Рамка надета!' };
  }

  return (
    <div className={`shop-card ${item.locked ? 'shop-card-locked' : ''}`} onClick={() => onToggle(item.id)}>
      <div className="shop-top">
        <div className="shop-title">{item.title}</div>
        {isOwned
          ? <div className="shop-price" style={{ color: isActive ? '#22c55e' : '#a855f7' }}>{isActive ? '✓ Надета' : 'В коллекции'}</div>
          : <div className="shop-price">{price}</div>
        }
      </div>
      {!isOwned && item.sponsorPrice > 0 && (
        <div className="shop-status" style={{ color: '#c4b5fd' }}>💎 Или за EXCASH: {item.sponsorPrice.toLocaleString('ru-RU')}</div>
      )}
      {item.statusNote && <div className="shop-status">{item.statusNote}</div>}
      {expanded && (
        <PurchaseSheet
          title={item.title}
          subtitle={item.description}
          priceText={isOwned ? null : price}
          input={!isOwned && item.userDataPrompt ? { label: 'Данные для выдачи', hint: item.userDataPrompt } : null}
          sponsorPrice={isOwned ? 0 : item.sponsorPrice}
          pending={pending && !isOwned}
          buyLabel={isOwned ? 'Надеть' : `Купить за ${price}`}
          disabledLabel={isActive ? 'Уже надета' : !isOwned && item.locked ? 'Недоступно' : null}
          note={item.statusNote}
          onBuy={isOwned ? equip : async (userData, sponsor) => {
            const res = await purchaseItem(item.id, userData, sponsor);
            if (res.success) onPurchased();
            return res;
          }}
          onClose={() => onToggle(item.id)}
        />
      )}
    </div>
  );
}

// Предметы CS2 (кейсы и скины): одно поле и одно предупреждение
const tradeUrlInput = lastTradeUrl => ({
  label: 'Ссылка обмена Steam (Trade URL)',
  type: 'url',
  initial: lastTradeUrl || '',
  placeholder: 'https://steamcommunity.com/tradeoffer/new/?partner=…',
  emptyMessage: 'Вставь ссылку обмена Steam.',
  hint: 'Steam → Инвентарь → Предложения обмена. Нужны открытые профиль и инвентарь, мобильный аутентификатор, обмен без ограничений.',
});

const TRADE_WARNING = (
  <div className="cs2-warning">
    <b>⚠️ Прими обмен за 5 минут и не отменяй.</b><br />
    Иначе кейсы, скины и капсулы закроются на 30 дней, возможны ограничения Steam и маркетплейса.<br />
    Отменишь принятый: EXC не вернутся, Steam на 30 дней закроет обмены и отменит обмены за 7 дней.
  </div>
);

function Cs2PurchaseSheet({ image, title, subtitle, catalogPrice, shopItem, pending, lastTradeUrl, onClose, onPurchased, children }) {
  const price = `${(shopItem?.effectivePrice ?? catalogPrice).toLocaleString('ru-RU')} EXC`;
  return (
    <PurchaseSheet
      image={image}
      title={title}
      subtitle={subtitle}
      priceText={price}
      warning={TRADE_WARNING}
      input={tradeUrlInput(lastTradeUrl)}
      note={shopItem?.statusNote}
      sponsorPrice={shopItem?.sponsorPrice || 0}
      buyLabel={`Купить за ${price}`}
      pending={pending}
      disabledLabel={pending ? null : !shopItem ? '🔒 Скоро откроется' : shopItem.locked ? 'Недоступно' : null}
      onBuy={(url, sponsor) => purchaseItem(shopItem.id, url, sponsor)}
      onSuccess={onPurchased}
      onClose={onClose}
    >
      {children}
    </PurchaseSheet>
  );
}

// ── Каталог кейсов CS2: плитки с картинками, по нажатию - состав и цена. Виден всем; купить можно только когда обмен включён (itemId != null) ──
function Cs2CasesSection({ shopItems, itemsState, lastTradeUrl, onPurchased }) {
  const casesState = useSaved('cs2Cases', getCs2Cases);
  const { data: cases, failed, reload } = casesState;
  const [selected, setSelected] = useState(null);

  if (!cases) {
    return <div className="category-section">{failed ? <LoadFailed text="Кейсы не загрузились." onRetry={reload} /> : <Skeleton tiles />}</div>;
  }
  if (cases.length === 0) return null;
  const imageSrc = c => `${import.meta.env.BASE_URL}cases/${c.key}.jpg`;
  // цена и доступность - из списка товаров игрока: в каталоге кейсов цена общая и может отличаться от списываемой
  const itemFor = c => (c.itemId ? shopItems.find(i => i.id === c.itemId) : null);

  return (
    <div className="category-section">
      <div className="category-header">CS2 · Кейсы</div>
      <div className="cs2-grid">
        {cases.map(c => (
          <button key={c.key} type="button" className="cs2-tile" onClick={() => setSelected(c)}>
            <img className="cs2-tile-img" src={imageSrc(c)} alt={c.name} loading="lazy" />
            <div className="cs2-tile-name">{c.name}</div>
            <div className="cs2-tile-price">{(itemFor(c)?.effectivePrice ?? c.priceExc).toLocaleString('ru-RU')} EXC</div>
          </button>
        ))}
      </div>

      {selected && (
        <Cs2PurchaseSheet
          image={imageSrc(selected)}
          title={`Кейс «${selected.name}»`}
          subtitle={selected.withKey ? 'Кейс + ключ' : '🔑 Без ключа: ключ покупается в Steam'}
          catalogPrice={selected.priceExc}
          shopItem={itemFor(selected)}
          pending={pendingLabel(itemsState, casesState)}
          lastTradeUrl={lastTradeUrl}
          onClose={() => setSelected(null)}
          onPurchased={onPurchased}
        >
          {selected.skins.length > 0 && (
            <details className="sheet-contents">
              <summary>Что внутри ({selected.skins.length})</summary>
              <ul className="cs2-skins">
                {selected.skins.map(s => <li key={s}>{s}</li>)}
              </ul>
              Ножи и перчатки в список не входят.
            </details>
          )}
        </Cs2PurchaseSheet>
      )}
    </div>
  );
}

// ── Скины CS2: плитки с фильтром по типу оружия, покупка в окне. Раздел появляется, только когда сервер отдаёт каталог /cs2-skins ──
function Cs2SkinImage({ skinKey, className }) {
  return <img className={className} src={`${import.meta.env.BASE_URL}skins/${skinKey}.jpg`} alt="" loading="lazy" onError={(e) => { e.currentTarget.style.visibility = 'hidden'; }} />;
}

function Cs2SkinsSection({ catalog, shopItems, pending, lastTradeUrl, onPurchased }) {
  const [type, setType] = useState('all');
  const [selected, setSelected] = useState(null);

  const shown = type === 'all' ? catalog.skins : catalog.skins.filter(s => s.type === type);
  const itemFor = s => (s.itemId ? shopItems.find(i => i.id === s.itemId) : null);

  return (
    <div className="category-section">
      <div className="category-header">CS2 · Скины</div>
      <div className="cs2-types">
        {[['all', 'Все'], ...Object.entries(catalog.types)].map(([key, label]) => (
          <button key={key} type="button" className={`cs2-type ${type === key ? 'active' : ''}`} onClick={() => setType(key)}>{label}</button>
        ))}
      </div>
      <div className="cs2-grid">
        {shown.map(s => {
          const [weapon, finish] = s.name.split(' | ');
          return (
            <button key={s.key} type="button" className="cs2-tile" onClick={() => setSelected(s)}>
              <Cs2SkinImage skinKey={s.key} className="cs2-tile-img" />
              <div className="cs2-tile-name">{finish || s.name}</div>
              {finish && <div className="cs2-tile-weapon">{weapon}</div>}
              <div className="cs2-tile-price">{(itemFor(s)?.effectivePrice ?? s.priceExc).toLocaleString('ru-RU')} EXC</div>
            </button>
          );
        })}
      </div>

      {selected && (
        <Cs2PurchaseSheet
          image={`${import.meta.env.BASE_URL}skins/${selected.key}.jpg`}
          title={selected.name}
          subtitle={`Состояние: ${selected.wear}`}
          catalogPrice={selected.priceExc}
          shopItem={itemFor(selected)}
          pending={pending}
          lastTradeUrl={lastTradeUrl}
          onClose={() => setSelected(null)}
          onPurchased={onPurchased}
        />
      )}
    </div>
  );
}

// баланс сохраняем отдельным числом: остальной профиль в память телефона не пишем
const loadCoins = () => getProfile().then(p => save('shopCoins', p.coins));

function ShopItemsView({ expanded, onToggle }) {
  const itemsState = useSaved('shopItems', getShopItems);
  const { data: stats, reload: reloadStats } = useSaved('shopStats', getShopStats);
  const { data: coins, reload: reloadCoins } = useSaved('shopCoins', loadCoins);
  const skinState = useSaved('cs2Skins', getCs2Skins);
  const [showFundInfo, setShowFundInfo] = useState(false);
  const [donateGame, setDonateGame] = useState(null);
  const [activeGame, setActiveGame] = useState(null);
  const [cs2Tab, setCs2Tab] = useState('skins');
  const [usedTradeUrl, setUsedTradeUrl] = useState(null);

  function openGame(cat) {
    // игры с донатом открываются сразу списком товаров: все способы оплаты - в карточке товара
    if (DONATE_GAMES[cat]) {
      setDonateGame(DONATE_GAMES[cat]);
      window.scrollTo(0, 0);
      return;
    }
    setActiveGame(cat);
    setCs2Tab('skins');
    window.scrollTo(0, 0);
  }

  function closeGame() {
    setActiveGame(null);
    window.scrollTo(0, 0);
  }

  function reload() {
    itemsState.reload();
    reloadStats();
    reloadCoins();
  }

  // заранее подгружаем то, что игрок откроет следующим: кейсы и каталог доната
  useEffect(() => {
    getCs2Cases().catch(() => {});
    if (!peekSaved('donateCatalog')) getDonateCatalog().catch(() => {});
  }, []);

  const items = itemsState.data || [];
  const itemsReady = itemsState.data !== null;
  const skinCatalog = skinState.data;
  const hasSkins = skinCatalog?.skins?.length > 0;
  // прошлая ссылка обмена общая для кейсов и скинов
  const lastTradeUrl = usedTradeUrl ?? skinCatalog?.lastTradeUrl;
  const onCs2Purchased = url => { setUsedTradeUrl(url); reload(); };

  useTelegramBack(!!donateGame || activeGame !== null, () => { if (donateGame) setDonateGame(null); else closeGame(); });

  if (donateGame) {
    return <DonateView gameKey={donateGame} shopItems={items} shopFresh={itemsState.fresh} onPurchased={reload} onBack={() => setDonateGame(null)} />;
  }

  // Кастомизация (рамки аватара) объединена с титулами в разделе «Предметы» — здесь не дублируем;
  // кейсы CS2 показываем отдельными плитками (Cs2CasesSection), а не обычным списком.
  const groupedRaw = items.filter(item => item.category !== 'Кастомизация' && item.category !== 'CS2 кейсы' && item.category !== 'CS2 скины' && item.category !== 'CS2 капсулы').reduce((acc, item) => {
    const cat = item.category || 'Другое';
    (acc[cat] = acc[cat] || []).push(item);
    return acc;
  }, {});
  // Категория «CS2» в данных - это товары пополнения Steam: они идут отдельной карточкой, а в CS2 - скины и кейсы (кейсы есть всегда).
  const { CS2: steamItems = [], ...otherRaw } = groupedRaw;
  const allCards = { ...otherRaw, CS2: [], [STEAM_CARD]: steamItems };
  const grouped = {};
  // первый экран не ждёт сервер: пока списка товаров нет совсем, показываем все карточки
  CARD_ORDER.forEach(cat => { if (allCards[cat] || !itemsReady) grouped[cat] = allCards[cat] || []; });
  Object.keys(allCards).forEach(cat => { if (!grouped[cat]) grouped[cat] = allCards[cat]; });

  const header = (
    <div className="shop-header">
      {coins !== null && <div className="shop-balance"><i className="ti ti-coin"></i> {coins.toLocaleString('ru-RU')} EXC</div>}
      {stats && (
        <>
          <div className="shop-ratio" onClick={() => setShowFundInfo(true)} style={{ cursor: 'pointer', display: 'flex', alignItems: 'center', gap: '4px' }}>
            📊 Состояние фонда: {stats.healthRatioPercent}% <span style={{ fontSize: '11px', opacity: 0.6 }}>ⓘ</span>
          </div>
          {showFundInfo && (
            <div className="fund-modal-overlay" onClick={() => setShowFundInfo(false)}>
              <div className="fund-modal" onClick={e => e.stopPropagation()}>
                <div className="fund-modal-title">📊 Состояние фонда</div>
                <p className="fund-modal-text">
                  <b>Сейчас: {stats.healthRatioPercent}%</b><br />
                  Рубли фонда к сумме EXC у игроков. При 100% цены базовые, чем ниже — тем дороже.
                </p>
                <button className="fund-modal-close" onClick={() => setShowFundInfo(false)}>Понятно</button>
              </div>
            </div>
          )}
        </>
      )}
    </div>
  );

  const updateFailed = itemsState.failed && (
    <div style={{ padding: '0 16px' }}><LoadFailed text="Не удалось обновить цены." onRetry={reload} /></div>
  );

  // ── Первый экран: карточки игр ──
  if (activeGame === null || !grouped[activeGame]) {
    return (
      <>
        <div style={{ padding: '12px 16px 0' }}><BackButton label="Назад" /></div>
        {header}
        {updateFailed}

        <div className="category-section">
          <div className="sg-grid">
            <button type="button" className="sg-card" onClick={openStarsInBot}>
              <div className="sg-card-img sg-card-noimg" />
              <div className="sg-card-info">
                <div className="sg-card-name">Telegram Stars</div>
              </div>
            </button>
            {Object.keys(grouped).map(cat => {
              const meta = GAME_META[cat] || {};
              return (
                <button key={cat} type="button" className="sg-card" onClick={() => openGame(cat)}>
                  {meta.img
                    ? <img className="sg-card-img" src={`${import.meta.env.BASE_URL}games/${meta.img}.jpg`} alt={cat} decoding="async" />
                    : <div className="sg-card-img sg-card-noimg" />}
                  <div className="sg-card-info">
                    <div className="sg-card-name">{cat}</div>
                  </div>
                </button>
              );
            })}
          </div>
        </div>
      </>
    );
  }

  // ── Экран игры: внутри разделение на товары ──
  const gameItems = grouped[activeGame];
  const isCs2 = activeGame === 'CS2';
  const itemsList = gameItems.map(item => (
    <ShopItemCard key={item.id} item={item} expanded={expanded === item.id} onToggle={onToggle} onPurchased={reload} pending={pendingLabel(itemsState)} />
  ));

  return (
    <>
      <div style={{ padding: '12px 16px 0' }}><BackButton label="В магазин" onClick={closeGame} /></div>
      {header}
      {updateFailed}

      {isCs2 ? (
        <>
          <div className="view-toggle" style={{ margin: '12px 16px 0' }}>
            {(hasSkins || (!skinCatalog && !skinState.failed)) && <button className={`view-tab ${cs2Tab === 'skins' ? 'active' : ''}`} onClick={() => setCs2Tab('skins')}>Скины</button>}
            <button className={`view-tab ${cs2Tab === 'cases' || !hasSkins ? 'active' : ''}`} onClick={() => setCs2Tab('cases')}>Кейсы</button>
          </div>
          {cs2Tab === 'skins' && !skinCatalog && !skinState.failed ? (
            <div className="category-section"><Skeleton tiles /></div>
          ) : cs2Tab === 'skins' && hasSkins ? (
            <Cs2SkinsSection catalog={skinCatalog} shopItems={items} pending={pendingLabel(itemsState, skinState)}
              lastTradeUrl={lastTradeUrl} onPurchased={onCs2Purchased} />
          ) : (
            <Cs2CasesSection shopItems={items} itemsState={itemsState} lastTradeUrl={lastTradeUrl} onPurchased={onCs2Purchased} />
          )}
        </>
      ) : (
        <div className="category-section" style={{ marginTop: 12 }}>
          <div className="category-header">{activeGame}</div>
          {itemsList}
        </div>
      )}
    </>
  );
}

function PerkCard({ item, state, expanded, onToggle, onPurchased }) {
  const active = item.blockedBy && state[item.blockedBy];
  const untilText = active && item.activeUntilField ? state[item.activeUntilField] : null;
  const fromPass = item.key === 'extraslot' && state.extraSlotFromEgcPass;
  const price = item.price === 0 ? 'бесплатно' : `${item.price.toLocaleString('ru-RU')} EXC`;
  // Купленное, но так и не применённое снятие кулдауна можно отменить и вернуть EXC (жалоба игрока 05.10.2026).
  const refund = item.key === 'cooldown' && !!active;

  async function run(key) {
    const res = await purchasePerk(key);
    if (res.success) onPurchased();
    return res;
  }

  return (
    <div className={`shop-card ${active ? 'shop-card-locked' : ''}`} onClick={() => onToggle(item.key)}>
      <div className="shop-top">
        <div className="shop-title">{item.title}</div>
        <div className="shop-price">{price}</div>
      </div>
      {active && (
        <div className="shop-status"><i className="ti ti-circle-check"></i> {fromPass
          ? 'Включён в EGC Pass ⭐'
          : (item.activeLabel || ('Активен' + (untilText ? ` до ${untilText}` : '')))}</div>
      )}
      {expanded && (
        <PurchaseSheet
          title={item.title}
          subtitle={item.description}
          priceText={price}
          buyLabel={refund ? '↩️ Отменить и вернуть EXC' : item.price === 0 ? 'Получить бесплатно' : `Купить за ${price}`}
          disabledLabel={active && !refund ? (fromPass ? 'Включён в EGC Pass' : (item.activeLabel || 'Уже активен')) : null}
          onBuy={() => run(refund ? 'cooldownrefund' : item.key)}
          onClose={() => onToggle(item.key)}
          footer={result => <PassUpsell message={result?.message} hide={!!state.egcPass} />}
        />
      )}
    </div>
  );
}

function TransferCard({ expanded, onToggle }) {
  const [step, setStep] = useState(1);
  const [nickname, setNickname] = useState('');
  const [amount, setAmount] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);

  const MIN = 1000, MAX = 10000;
  const commission = amount ? Math.max(Math.round(Number(amount) * 0.10), 200) : 0;
  const total = amount ? Number(amount) + commission : 0;

  function reset() { setStep(1); setNickname(''); setAmount(''); setMessage(null); }

  async function handleConfirm() {
    setBusy(true);
    setMessage(null);
    try {
      const res = await sendExcTransfer(nickname.trim(), Number(amount));
      setMessage(res.message);
      if (res.success) reset();
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="shop-card" onClick={() => { if (!expanded) { reset(); onToggle('transfer'); } }}>
      <div className="shop-top">
        <div className="shop-title">🔄 Перевод EXC другу</div>
        <div className="shop-price">10% комиссия</div>
      </div>
      {expanded && (
        <div className="shop-detail" onClick={e => e.stopPropagation()}>
          <p className="shop-desc">Перевод от 1 000 до 10 000 EXC. Комиссия: 10% (мин. 200 EXC).</p>
          {step === 1 && (
            <>
              <input
                type="text"
                className="quest-text-input"
                value={nickname}
                onChange={e => setNickname(e.target.value)}
                placeholder="Ник получателя (как в профиле бота)"
              />
              <button className="quest-btn" disabled={!nickname.trim()} onClick={() => setStep(2)}>
                Далее
              </button>
            </>
          )}
          {step === 2 && (
            <>
              <input
                type="number"
                className="quest-text-input"
                value={amount}
                onChange={e => setAmount(e.target.value)}
                placeholder="Сумма (1 000 – 10 000 EXC)"
                min={MIN}
                max={MAX}
              />
              {amount && Number(amount) >= MIN && Number(amount) <= MAX && (
                <div className="quest-message" style={{ color: '#a0a4c0', marginBottom: 8 }}>
                  Получит: {Number(amount).toLocaleString()} EXC · Комиссия: {commission.toLocaleString()} EXC · Итого: {total.toLocaleString()} EXC
                </div>
              )}
              <div style={{ display: 'flex', gap: 8 }}>
                <button className="quest-btn" style={{ flex: 1, background: '#444' }} onClick={() => setStep(1)}>Назад</button>
                <button
                  className="quest-btn"
                  style={{ flex: 2 }}
                  disabled={busy || !amount || Number(amount) < MIN || Number(amount) > MAX}
                  onClick={handleConfirm}
                >
                  {busy ? 'Секунду...' : 'Перевести'}
                </button>
              </div>
            </>
          )}
          {message && <div className="quest-message" style={{ marginTop: 8 }}>{message}</div>}
        </div>
      )}
    </div>
  );
}

function GiftCard({ expanded, onToggle }) {
  const [nickname, setNickname] = useState('');
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);

  async function handleSend() {
    if (!nickname.trim()) {
      setMessage('Введите ник получателя.');
      return;
    }
    setBusy(true);
    setMessage(null);
    try {
      const res = await sendGiftBoost(nickname.trim());
      setMessage(res.message);
      if (res.success) setNickname('');
    } catch (err) {
      setMessage(errorText(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="shop-card" onClick={() => onToggle('gift')}>
      <div className="shop-top">
        <div className="shop-title">🎁 Подарок другу (буст)</div>
        <div className="shop-price">4 500 EXC</div>
      </div>
      {expanded && (
        <div className="shop-detail" onClick={e => e.stopPropagation()}>
          <p className="shop-desc">XP-буст на 24ч другу. 2 в сутки.</p>
          <input
            type="text"
            className="quest-text-input"
            value={nickname}
            onChange={e => setNickname(e.target.value)}
            placeholder="Ник получателя (как в профиле бота)"
          />
          <button className="quest-btn" disabled={busy} onClick={handleSend}>
            {busy ? 'Секунду...' : 'Отправить за 4 500 EXC'}
          </button>
          {message && <div className="quest-message" style={{ whiteSpace: 'pre-line' }}>{message}</div>}
        </div>
      )}
    </div>
  );
}


/** Общая карточка покупки за Telegram Stars (Telegram.WebApp.openInvoice) — переиспользуется для
 * товаров, у которых нет собственного EXC-аналога в PERK_CATEGORIES (титул, доп. слот навсегда).
 * Раньше жили на главной странице профиля — перенесены сюда по просьбе (2026-09-15): это покупка,
 * ей место в магазине, а не на главной. Стилизована как обычная shop-card (2026-09-15) — раньше
 * была отдельным фиолетовым блоком и визуально "выделялась" на фоне остальных EXC-товаров того же
 * раздела, хотя это просто ещё один товар с другим способом оплаты. */
function StarsShopCard({ itemType, icon, title, description, price, onPurchased, successMessage, expanded, onToggle }) {
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);

  async function handleBuy() {
    setBusy(true);
    setMessage(null);
    try {
      const invoice = await getStarsInvoiceLink(itemType);
      if (!invoice.success) {
        setMessage(invoice.message);
        return;
      }
      const status = await openStarsInvoice(invoice.url);
      if (status === 'paid') {
        setMessage(successMessage);
        await new Promise(r => setTimeout(r, 800));
        await onPurchased();
      } else if (status === 'failed') {
        setMessage('Платёж не прошёл. Попробуйте ещё раз.');
      }
    } catch (e) {
      setMessage(e.message || 'Не удалось открыть оплату.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="shop-card" onClick={() => onToggle(`stars-${itemType}`)}>
      <div className="shop-top">
        <div className="shop-title">{icon} {title}</div>
        <div className="shop-price">{price} ⭐</div>
      </div>
      {expanded && (
        <div className="shop-detail" onClick={e => e.stopPropagation()}>
          <p className="shop-desc">{description}</p>
          <button className="quest-btn" disabled={busy} onClick={handleBuy}>
            {busy ? 'Секунду...' : 'Купить'}
          </button>
          {message && <div className="quest-message" style={{ whiteSpace: 'pre-line' }}>{message}</div>}
        </div>
      )}
    </div>
  );
}

// Дефолты на случай, если /api/stars/prices ещё не успел загрузиться (или недоступен) — совпадают с
// ценами на момент написания, но являются только запасным вариантом: реальный источник правды —
// бэкенд (см. getStarsPrices), чтобы не разъезжаться с каталогом STARS_ITEMS при изменении цены там.
const STARS_PRICE_FALLBACK = { AVATAR_FRAME: 35, PATRON_TITLE: 60, PERMANENT_SLOT: 75, CHEST_REROLL: 15 };

// Метаданные для больших кнопок-разделов на главном экране "Предметы" (2026-09-19, по референсу
// игрока) — иконка/градиент/подпись для каждого раздела. Сами товары внутри разделов не изменились,
// просто раньше все показывались одним длинным списком, теперь сначала выбор раздела, затем список.
const SECTION_META = {
  'Мои предметы': { icon: '🎒', gradient: 'teal', subtitle: 'Рамки, титулы, бусты, билеты' },
  'Бусты': { icon: '⚡', gradient: 'gold', subtitle: 'Временные ускорители XP и EXC' },
  'Квесты': { icon: '🎯', gradient: 'purple', subtitle: 'Страховка, доп. слот, снятие кулдауна' },
  'Кастомизация': { icon: '🎭', gradient: 'fire', subtitle: 'Рамки и титулы профиля' },
  'Социальные': { icon: '🤝', gradient: 'teal', subtitle: 'Подарки друзьям' },
};

function SectionButton({ title, onClick }) {
  const meta = SECTION_META[title];
  return (
    <div className={`boost-card boost-card-wide section-button boost-${meta.gradient}`} onClick={onClick}>
      <div className="boost-icon">{meta.icon}</div>
      <div>
        <div className="boost-title">{title}</div>
        <div className="boost-duration">{meta.subtitle}</div>
      </div>
      <i className="ti ti-chevron-right section-button-arrow"></i>
    </div>
  );
}

const FRAME_NAMES = {
  fire: '🔥 Огненная',
  ice: '❄️ Ледяная',
  purple: '💜 Фиолетовая',
  gold: '👑 Золотая',
  egc: '💜 «EGC» (эксклюзивная)',
};

/** «🎒 Мои предметы» — то же, что экран в боте (GamePlatformBot.sendMyItems): рамки, титул, билеты
 *  колеса и активные усиления одним списком, без «нет/нет/нет» по каждому предмету отдельно. */
function MyItemsView({ state, profile, tickets }) {
  const frames = profile?.ownedFrames || [];
  const active = [];
  if (state.xpBoostActive) active.push(`⚡ XP-буст — до ${state.xpBoostUntil}`);
  if (state.excBoostActive) active.push(`⚡ EXC-буст — до ${state.excBoostUntil}`);
  if (profile?.hasPermanentExtraSlot) active.push('📂 Доп. слот квеста — навсегда');
  else if (state.extraSlotActive) active.push(`📂 Доп. слот квеста — до ${state.extraSlotUntil}`);
  if (state.insuranceActive) active.push('🛡️ Страховка провала — активна');
  if (profile?.hasEgcPass) active.push(`⭐ EGC Pass — до ${profile.egcPassActiveUntil}`);

  return (
    <>
      <div className="shop-card">
        <div className="shop-title">🖼️ Рамки аватара</div>
        <p className="shop-desc">
          {frames.length === 0
            ? 'Пока нет ни одной — загляните в «Кастомизацию».'
            : frames.map(k => (FRAME_NAMES[k] || k) + (k === profile?.avatarFrameImage ? ' (надета)' : '')).join(' · ')}
        </p>
      </div>
      <div className="shop-card">
        <div className="shop-title">🏅 Титул</div>
        <p className="shop-desc">
          {profile?.profileTitle || 'не выбран'}
          {profile?.hasPatronTitle ? ' (доступен эксклюзивный «Покровитель EGC»)' : ''}
        </p>
      </div>
      <div className="shop-card">
        <div className="shop-title">🎟️ Билеты колеса фортуны: {tickets ?? 0}</div>
      </div>
      <div className="shop-card">
        <div className="shop-title">Активные усиления</div>
        {active.length === 0
          ? <p className="shop-desc">Пока ничего.</p>
          : active.map(line => <p key={line} className="shop-desc">{line}</p>)}
      </div>
    </>
  );
}

function PerksView({ expanded, onToggle }) {
  const [state, setState] = useState(null);
  const [frames, setFrames] = useState(null);
  const [profile, setProfile] = useState(null);
  const [error, setError] = useState(null);
  const [prices, setPrices] = useState(STARS_PRICE_FALLBACK);
  const [tickets, setTickets] = useState(0);
  const [activeSection, setActiveSection] = useState(null);

  function reload() {
    setError(null);
    getPerksState().then(setState).catch(() => setError('Не удалось загрузить предметы. Попробуйте ещё раз.'));
    getShopItems().then(items => setFrames(items.filter(i => i.category === 'Кастомизация'))).catch(() => setFrames([]));
    getProfile().then(setProfile).catch(() => {});
    getStarsPrices().then(p => setPrices({ ...STARS_PRICE_FALLBACK, ...p })).catch(() => {});
    getWallet().then(w => setTickets(w.tickets)).catch(() => {});
  }

  useEffect(() => { reload(); }, []);
  useTelegramBack(activeSection !== null, () => setActiveSection(null));

  if (error && state === null) return <div className="page-center error-msg">{error}</div>;
  if (state === null) return <div className="category-section"><Skeleton /></div>;

  // Раздел скрывается из списка кнопок целиком, если внутри реально нечего показать — та же логика,
  // что раньше решала, рисовать ли весь блок category-section.
  const sectionHasContent = title => {
    if (title === 'Социальные' || title === 'Мои предметы') return true;
    const cat = PERK_CATEGORIES.find(c => c.title === title);
    const visible = cat.items.filter(item => !item.hideIf || !item.hideIf(state));
    const isCustomization = title === 'Кастомизация';
    const isQuests = title === 'Квесты';
    return visible.length > 0
      || (isCustomization && frames?.length)
      || (isCustomization && !profile?.hasPatronTitle)
      || (isQuests && !profile?.hasPermanentExtraSlot);
  };

  if (activeSection === null) {
    return (
      <>
        <div className="shop-header">
          <div className="shop-balance"><i className="ti ti-coin"></i> {state.coins.toLocaleString()} EXC</div>
          {state.profileTitle && <div className="shop-ratio">🏅 {state.profileTitle}</div>}
        </div>

        <div className="category-section">
          {Object.keys(SECTION_META).filter(sectionHasContent).map(title => (
            <SectionButton key={title} title={title} onClick={() => setActiveSection(title)} />
          ))}
        </div>
      </>
    );
  }

  const cat = PERK_CATEGORIES.find(c => c.title === activeSection);
  const visible = cat ? cat.items.filter(item => !item.hideIf || !item.hideIf(state) || expanded === item.key) : [];
  const isCustomization = activeSection === 'Кастомизация';
  const isQuests = activeSection === 'Квесты';
  const isSocial = activeSection === 'Социальные';
  const isMyItems = activeSection === 'Мои предметы';

  return (
    <>
      <div className="category-section">
        <div style={{ marginBottom: 14 }}><BackButton label="Назад" onClick={() => setActiveSection(null)} /></div>
        <div className="category-header">{SECTION_META[activeSection].icon} {activeSection}</div>

        {isMyItems ? (
          <MyItemsView state={state} profile={profile} tickets={tickets} />
        ) : isSocial ? (
          <GiftCard expanded={expanded === 'gift'} onToggle={onToggle} />
        ) : (
          <>
            {visible.map(item => (
              <PerkCard
                key={item.key}
                item={item}
                state={state}
                expanded={expanded === item.key}
                onToggle={onToggle}
                onPurchased={reload}
              />
            ))}
            {isCustomization && frames?.map(item => (
              <ShopItemCard
                key={`frame-${item.id}`}
                item={item}
                expanded={expanded === item.id}
                onToggle={onToggle}
                onPurchased={reload}
                ownedFrames={profile?.ownedFrames}
                activeFrame={profile?.avatarFrameImage}
              />
            ))}
            {isCustomization && !(profile?.ownedFrames || []).includes('egc') && (
              <StarsShopCard
                itemType="AVATAR_FRAME"
                icon="👑"
                title="Рамка «EGC»"
                description="Эксклюзивная рамка клуба, навсегда"
                price={prices.AVATAR_FRAME}
                successMessage="✅ Рамка куплена!"
                onPurchased={reload}
                expanded={expanded === 'stars-AVATAR_FRAME'}
                onToggle={onToggle}
              />
            )}
            {isCustomization && !profile?.hasPatronTitle && (
              <StarsShopCard
                itemType="PATRON_TITLE"
                icon="💎"
                title="Титул «Покровитель EGC»"
                description="Виден всем. За EXC не купить."
                price={prices.PATRON_TITLE}
                successMessage="✅ Титул куплен и надет!"
                onPurchased={reload}
                expanded={expanded === 'stars-PATRON_TITLE'}
                onToggle={onToggle}
              />
            )}
            {isQuests && !profile?.hasPermanentExtraSlot && (
              <StarsShopCard
                itemType="PERMANENT_SLOT"
                icon="📂"
                title="Доп. слот квеста — навсегда"
                description="+1 активный квест навсегда."
                price={prices.PERMANENT_SLOT}
                successMessage="✅ Слот куплен навсегда!"
                onPurchased={reload}
                expanded={expanded === 'stars-PERMANENT_SLOT'}
                onToggle={onToggle}
              />
            )}
          </>
        )}
      </div>
    </>
  );
}

function MyPurchasesView() {
  const [rewards, setRewards] = useState(null);
  const [error, setError] = useState(null);
  const [busyId, setBusyId] = useState(null);
  const [cancelError, setCancelError] = useState(null);

  function reload() {
    setError(null);
    getMyRewards().then(setRewards).catch(() => setError('Не удалось загрузить заявки. Попробуйте ещё раз.'));
  }

  useEffect(() => { reload(); }, []);

  async function handleCancel(id) {
    setBusyId(id);
    setCancelError(null);
    try {
      const res = await cancelReward(id);
      if (res && res.success === false) setCancelError({ id, text: res.message });
      reload();
    } catch (err) {
      setCancelError({ id, text: errorText(err) });
      reload();
    } finally {
      setBusyId(null);
    }
  }

  if (error) return <div className="page-center error-msg">{error}</div>;
  if (rewards === null) return <div className="category-section"><Skeleton /></div>;
  if (rewards.length === 0) {
    return <div className="page-center">📭 Заявок пока нет.</div>;
  }

  return (
    <div className="category-section" style={{ padding: '12px 16px', display: 'flex', flexDirection: 'column', gap: 12 }}>
      {rewards.map(r => (
        <div key={r.id} className="shop-card">
          <div className="shop-top">
            <div className="shop-title">{r.rewardTitle}</div>
            <div className="shop-price">{r.priceCoins.toLocaleString()} EXC</div>
          </div>
          <div className="shop-meta">
            <span style={{ color: STATUS_COLORS[r.status] }}>● {STATUS_LABELS[r.status] || r.status}</span>
            <span className="shop-date">{r.createdAt}</span>
          </div>
          {r.status === 'REJECTED' && r.adminComment && (
            <div className="quest-mod-comment"><p>{r.adminComment}</p></div>
          )}
          {cancelError?.id === r.id && <div className="quest-message shop-error">{cancelError.text}</div>}
          {r.status === 'PENDING' && (
            <button className="quest-btn quest-btn-secondary" disabled={busyId === r.id} onClick={() => handleCancel(r.id)}>
              {busyId === r.id ? 'Секунду...' : 'Отменить заявку'}
            </button>
          )}
        </div>
      ))}
    </div>
  );
}

export default function ShopPage() {
  const [view, setView] = useState('items');
  const [expanded, setExpanded] = useState(null);

  function switchView(v) {
    setView(v);
    setExpanded(null);
  }

  function toggleExpand(id) {
    setExpanded(prev => (prev === id ? null : id));
  }

  return (
    <div className="quests-page shop-page">
      <div className="view-toggle">
        <button className={`view-tab ${view === 'items' ? 'active' : ''}`} onClick={() => switchView('items')}>
          Товары
        </button>
        <button className={`view-tab ${view === 'perks' ? 'active' : ''}`} onClick={() => switchView('perks')}>
          Предметы
        </button>
        <button className={`view-tab ${view === 'mine' ? 'active' : ''}`} onClick={() => switchView('mine')}>
          Мои заявки
        </button>
      </div>

      {view === 'items' && <ShopItemsView expanded={expanded} onToggle={toggleExpand} />}
      {view === 'perks' && <PerksView expanded={expanded} onToggle={toggleExpand} />}
      {view === 'mine' && <MyPurchasesView />}
    </div>
  );
}
