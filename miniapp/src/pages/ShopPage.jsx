import { rub } from '../utils/rub';
import { useEffect, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { getDonateCatalog, getCs2Skins, getCs2Cases, getWallet, getShopItems, getShopStats, purchaseItem, getMyRewards, getProfile, getPerksState, purchasePerk, sendGiftBoost, sendExcTransfer, cancelReward, equipFrame, getStarsInvoiceLink, getStarsPrices, getStarsWithdrawItems, getStarsWithdrawInfo } from '../api/client';
import PhoneGate from '../components/PhoneGate';
import { openStarsInvoice } from '../utils/stars';
import BackButton from '../components/BackButton';
import Tile from '../components/shop/Tile';
import { Cs2Skins, Cs2Cases, Cs2Capsules } from '../components/shop/Cs2';
import { asset, itemImage, shortTitle } from '../utils/shopImages';
import fireFrame from '../assets/frames/fire.png';
import iceFrame from '../assets/frames/ice.png';
import purpleFrame from '../assets/frames/purple.png';
import goldFrame from '../assets/frames/gold.png';
import egcFrame from '../assets/frames/egc.png';
import PurchaseSheet from '../components/PurchaseSheet';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import { useSaved, pendingLabel } from '../hooks/useSaved';
import { peekSaved, save } from '../utils/savedData';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { errorText } from '../utils/errorText';
import DonateView from './DonateView';
import { openSiteShop } from '../utils/siteShop';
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
  'Пополнение Steam': { img: 'steam' },
  'Brawl Stars': { img: 'brawl_stars' },
  'Clash Royale': { img: 'clash_royale' },
  'Clash of Clans': { img: 'clash_of_clans' },
  'CS2': { img: 'cs2' },
  'PUBG Mobile': { img: 'pubg_mobile' },
  'PUBG PC': { img: 'pubg_pc' },
};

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
  CANCELLED: '#888888',
};

const FRAME_IMAGES = { fire: fireFrame, ice: iceFrame, purple: purpleFrame, gold: goldFrame, egc: egcFrame };

function ShopItemCard({ item, expanded, onToggle, onPurchased, ownedFrames, activeFrame, pending, balance, rubBalance = null }) {
  const frameKey = item.avatarFrameImage;
  const isFrame = !!frameKey;
  const isOwned = isFrame && ownedFrames?.includes(frameKey);
  const isActive = isFrame && activeFrame === frameKey;
  // магазин в рублях (17.12.2026): у обычных товаров цена и баланс в рублях, оплата с рублёвого баланса; звёзды и рамки остаются в EXC
  const rubleMode = !!item.rubleShop && item.sponsorPrice > 0;
  const shownCost = rubleMode ? item.sponsorPrice : item.effectivePrice;
  const shownBalance = rubleMode ? rubBalance : balance;
  const price = rubleMode ? rub(item.sponsorPrice) : `${item.effectivePrice.toLocaleString('ru-RU')} EXC`;

  async function equip() {
    await equipFrame(frameKey);
    onPurchased();
    return { success: true, message: 'Рамка надета!' };
  }

  return (
    <>
      <Tile
        image={isFrame ? FRAME_IMAGES[frameKey] : itemImage(item.title)}
        emoji="🎁"
        title={isFrame ? item.title.replace(/^\S+\s/, '').replace(/ рамка аватара$/, '') : item.tileTitle || item.title}
        price={isOwned ? (isActive ? '✓ Надета' : 'В коллекции') : isFrame ? item.effectivePrice : undefined}
        dim={item.locked && !isOwned}
        progress={isFrame && !isOwned && shownBalance != null && shownCost > shownBalance ? shownBalance / shownCost : null}
        onClick={() => (isFrame ? onToggle(item.id) : openSiteShop(item.category))}
      />
      {expanded && (
        <PurchaseSheet
          image={isFrame ? FRAME_IMAGES[frameKey] : null}
          balance={isOwned ? null : shownBalance}
          cost={isOwned ? 0 : shownCost}
          rubleMode={rubleMode}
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
            const res = await purchaseItem(item.id, userData, rubleMode || sponsor);
            if (res.success) onPurchased();
            return res;
          }}
          onClose={() => onToggle(item.id)}
        />
      )}
    </>
  );
}

// «Telegram Stars» - вывод EXC звёздами прямо в магазине (07.12.2026): те же позиции, цены и проверки, что в боте.
function StarsWithdrawView({ balance, expanded, onToggle, onPurchased, onBack, header }) {
  const navigate = useNavigate();
  const [info, setInfo] = useState(null);
  const [infoFailed, setInfoFailed] = useState(false);
  const itemsState = useSaved('starsItems', getStarsWithdrawItems);

  const loadInfo = () => {
    setInfoFailed(false);
    getStarsWithdrawInfo().then(setInfo).catch(() => setInfoFailed(true));
  };
  useEffect(loadInfo, []);

  const bought = () => { itemsState.reload(); onPurchased(); };

  let body;
  if (infoFailed) {
    body = <div className="category-section"><LoadFailed text="Звёзды не загрузились." onRetry={loadInfo} /></div>;
  } else if (!info) {
    body = <div className="category-section"><Skeleton tiles /></div>;
  } else if (!info.open) {
    body = <div className="category-section"><p className="shop-desc">Вывод звёздами временно недоступен. Жди новостей.</p></div>;
  } else if (!info.phoneConfirmed) {
    body = <PhoneGate onConfirmed={loadInfo} />;
  } else {
    body = (
      <div className="category-section">
        <div className="category-header">Telegram Stars</div>
        <p className="sheet-hint">Звёзды придут на указанный юзернейм, обычно до 24 часов.</p>
        {itemsState.failed && <LoadFailed text="Не удалось обновить цены." onRetry={itemsState.reload} />}
        <div className="tile-grid">
          {(itemsState.data || []).map(item => (
            <ShopItemCard key={item.id} item={{ ...item, tileTitle: item.title.replace(/^.*- /, ''), userDataPrompt: 'Юзернейм Telegram без @, на него придут звёзды.' }}
              balance={balance} expanded={expanded === item.id} onToggle={onToggle} onPurchased={bought} pending={pendingLabel(itemsState)} />
          ))}
        </div>
        {info.passCheaper && (
          <button className="quest-btn shop-btn-alt" onClick={() => navigate('/egcpass')}>С EGC Pass звёзды дешевле</button>
        )}
      </div>
    );
  }

  return (
    <>
      <div style={{ padding: '12px 16px 0' }}><BackButton label="В магазин" onClick={onBack} /></div>
      {header}
      {body}
    </>
  );
}

// баланс сохраняем отдельным числом: остальной профиль в память телефона не пишем
// Рубли на телефон не сохраняем: держим в памяти до закрытия мини-аппа (null - рублёвый баланс выключен)
let lastShopRub = null;
const loadCoins = () => getProfile().then(p => {
  lastShopRub = p.sponsorBalanceEnabled === true ? (p.sponsorCoins || 0) : null;
  return save('shopCoins', p.coins);
});

function ShopItemsView({ expanded, onToggle }) {
  const navigate = useNavigate();
  const itemsState = useSaved('shopItems', getShopItems);
  const { data: stats, reload: reloadStats } = useSaved('shopStats', getShopStats);
  const coinsState = useSaved('shopCoins', loadCoins);
  const { data: coins, reload: reloadCoins } = coinsState;
  // «не хватает» и «хватает EXC» считаем только по свежему балансу
  const balance = coinsState.fresh ? coins : null;
  const rubBalance = coinsState.fresh ? lastShopRub : null; // рубли с баланса, в единицах сервера (null - выключатель или данные устарели)
  const skinState = useSaved('cs2Skins', getCs2Skins);
  const [donateGame, setDonateGame] = useState(null);
  const [starsOpen, setStarsOpen] = useState(false);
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

  useTelegramBack(starsOpen || !!donateGame || activeGame !== null, () => { if (starsOpen) setStarsOpen(false); else if (donateGame) setDonateGame(null); else closeGame(); });

  if (starsOpen) {
    return (
      <StarsWithdrawView balance={balance} expanded={expanded} onToggle={onToggle} onPurchased={reload}
        onBack={() => setStarsOpen(false)} header={<BalanceHeader coins={coins} rubles={coinsState.fresh ? lastShopRub : null} />} />
    );
  }

  if (donateGame) {
    return (
      <DonateView gameKey={donateGame} shopItems={items} shopFresh={itemsState.fresh} balance={rubBalance} onPurchased={reload}
        onBack={() => setDonateGame(null)} header={<BalanceHeader coins={coins} rubles={coinsState.fresh ? lastShopRub : null} />} />
    );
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
    <>
      <BalanceHeader coins={coins} rubles={coinsState.fresh ? lastShopRub : null} />
    </>
  );

  const updateFailed = itemsState.failed && (
    <div style={{ padding: '0 16px' }}><LoadFailed text="Не удалось обновить цены." onRetry={reload} /></div>
  );

  // ── Первый экран: карточки игр ──
  if (activeGame === null || !grouped[activeGame]) {
    const cover = img => asset(`games/${img}.jpg`);
    const others = Object.keys(grouped).filter(cat => cat !== 'CS2');
    return (
      <>
        {header}
        {updateFailed}

        <div className="category-section">
          <div className="tile-grid">
            {grouped.CS2 && <Tile cover image={cover('cs2')} title="CS2" onClick={() => openGame('CS2')} />}
            <Tile cover image={cover('stars')} title="Telegram Stars" onClick={() => openSiteShop('stars')} />
            {others.map(cat => {
              const img = GAME_META[cat]?.img;
              return <Tile key={cat} cover image={img ? cover(img) : null} emoji="🎁" title={cat} onClick={() => openGame(cat)} />;
            })}
          </div>
        </div>
      </>
    );
  }

  // ── Экран игры: внутри разделение на товары ──
  const gameItems = grouped[activeGame];
  const isCs2 = activeGame === 'CS2';
  const shownTab = cs2Tab === 'skins' && !hasSkins && (skinCatalog || skinState.failed) ? 'cases' : cs2Tab;
  const itemsList = gameItems.map(item => (
    <ShopItemCard key={item.id} item={item} balance={balance} rubBalance={rubBalance} expanded={expanded === item.id} onToggle={onToggle} onPurchased={reload} pending={pendingLabel(itemsState)} />
  ));

  return (
    <>
      <div style={{ padding: '12px 16px 0' }}><BackButton label="В магазин" onClick={closeGame} /></div>
      {header}
      {updateFailed}

      {isCs2 ? (
        <>
          <div className="view-toggle" style={{ margin: '12px 16px 0' }}>
            {[...(hasSkins || (!skinCatalog && !skinState.failed) ? [['skins', 'Скины']] : []), ['cases', 'Кейсы'], ['capsules', 'Капсулы']].map(([key, label]) => (
              <button key={key} className={`view-tab ${shownTab === key ? 'active' : ''}`} onClick={() => setCs2Tab(key)}>{label}</button>
            ))}
          </div>
          {shownTab === 'capsules' ? (
            <Cs2Capsules shopItems={items} itemsState={itemsState} balance={balance} rubBalance={rubBalance} lastTradeUrl={lastTradeUrl} onPurchased={onCs2Purchased} />
          ) : shownTab === 'cases' ? (
            <Cs2Cases shopItems={items} itemsState={itemsState} balance={balance} rubBalance={rubBalance} lastTradeUrl={lastTradeUrl} onPurchased={onCs2Purchased} />
          ) : !skinCatalog ? (
            <div className="category-section"><Skeleton tiles /></div>
          ) : (
            <Cs2Skins catalog={skinCatalog} shopItems={items} pending={pendingLabel(itemsState, skinState)} balance={balance} rubBalance={rubBalance}
              lastTradeUrl={lastTradeUrl} onPurchased={onCs2Purchased} />
          )}
        </>
      ) : (
        <div className="category-section" style={{ marginTop: 12 }}>
          <div className="category-header">{activeGame}</div>
          <div className="tile-grid">{itemsList}</div>
        </div>
      )}
    </>
  );
}

/** Два баланса, как в кошельке (03.12.2026): EXC и рубли. rubles - в копейках-единицах, null - рублёвого баланса нет. Только показ, не нажимаются (11.12.2026). */
function BalanceHeader({ coins, rubles = null }) {
  return (
    <div className={`wallet-duo${rubles != null ? '' : ' wallet-duo-one'}`}>
      <div className="wallet-pocket wallet-pocket-exc">
        <span className="wallet-coin">E</span>
        <span className="wallet-pocket-text"><small>EXC</small><b>{coins != null ? coins.toLocaleString('ru-RU') : '…'}</b></span>
      </div>
      {rubles != null && (
        <div className="wallet-pocket wallet-pocket-rub">
          <span className="wallet-coin wallet-coin-rub">₽</span>
          <span className="wallet-pocket-text"><small>Рубли</small><b>{rub(rubles)}</b></span>
        </div>
      )}
    </div>
  );
}

// Значок в начале названия идёт на плитку крупно
const splitIcon = title => { const [icon, ...rest] = title.split(' '); return { icon, name: rest.join(' ') }; };

function PerkCard({ item, state, expanded, onToggle, onPurchased }) {
  const active = item.blockedBy && state[item.blockedBy];
  const untilText = active && item.activeUntilField ? state[item.activeUntilField] : null;
  const fromPass = item.key === 'extraslot' && state.extraSlotFromEgcPass;
  const price = item.price === 0 ? 'бесплатно' : `${item.price.toLocaleString('ru-RU')} EXC`;
  // Купленное, но так и не применённое снятие кулдауна можно отменить и вернуть EXC (жалоба игрока 05.10.2026).
  const refund = item.key === 'cooldown' && !!active;
  const activeText = fromPass ? 'Включён в EGC Pass ⭐' : (item.activeLabel || ('Активен' + (untilText ? ` до ${untilText}` : '')));
  const { icon, name } = splitIcon(item.title);

  async function run(key) {
    const res = await purchasePerk(key);
    if (res.success) onPurchased();
    return res;
  }

  return (
    <>
      <Tile emoji={icon} title={name} price={price} badge={active ? '✓' : null} sub={active ? activeText : null} onClick={() => onToggle(item.key)} />
      {expanded && (
        <PurchaseSheet
          title={item.title}
          subtitle={item.description}
          priceText={price}
          balance={refund ? null : state.coins}
          cost={item.price}
          buyLabel={refund ? '↩️ Отменить и вернуть EXC' : item.price === 0 ? 'Получить бесплатно' : `Купить за ${price}`}
          disabledLabel={active && !refund ? activeText : null}
          onBuy={() => run(refund ? 'cooldownrefund' : item.key)}
          onClose={() => onToggle(item.key)}
          footer={result => <PassUpsell message={result?.message} hide={!!state.egcPass} />}
        />
      )}
    </>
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

function GiftCard({ expanded, onToggle, balance, onPurchased }) {
  return (
    <>
      <Tile emoji="🎁" title="Буст другу" price="4 500 EXC" onClick={() => onToggle('gift')} />
      {expanded && (
        <PurchaseSheet
          title="🎁 Подарок другу (буст)"
          subtitle="XP-буст на 24ч другу. 2 в сутки."
          priceText="4 500 EXC"
          balance={balance}
          cost={4500}
          input={{ label: 'Ник получателя', placeholder: 'Как в профиле бота', emptyMessage: 'Введите ник получателя.' }}
          buyLabel="Отправить за 4 500 EXC"
          onBuy={nickname => sendGiftBoost(nickname)}
          onSuccess={onPurchased}
          onClose={() => onToggle('gift')}
        />
      )}
    </>
  );
}


/** Общая карточка покупки за Telegram Stars (Telegram.WebApp.openInvoice) — переиспользуется для
 * товаров, у которых нет собственного EXC-аналога в PERK_CATEGORIES (титул, доп. слот навсегда).
 * Раньше жили на главной странице профиля — перенесены сюда по просьбе (2026-09-15): это покупка,
 * ей место в магазине, а не на главной. Стилизована как обычная shop-card (2026-09-15) — раньше
 * была отдельным фиолетовым блоком и визуально "выделялась" на фоне остальных EXC-товаров того же
 * раздела, хотя это просто ещё один товар с другим способом оплаты. */
function StarsShopCard({ itemType, icon, image, title, description, price, onPurchased, successMessage, expanded, onToggle }) {
  async function pay() {
    try {
      const invoice = await getStarsInvoiceLink(itemType);
      if (!invoice.success) return invoice;
      const status = await openStarsInvoice(invoice.url);
      if (status === 'paid') {
        await new Promise(r => setTimeout(r, 800));
        await onPurchased();
        return { success: true, message: successMessage };
      }
      return { success: false, message: status === 'failed' ? 'Платёж не прошёл. Попробуйте ещё раз.' : 'Оплата не завершена.' };
    } catch (e) {
      return { success: false, message: e.response || e.request ? errorText(e) : e.message || 'Не удалось открыть оплату.' };
    }
  }

  return (
    <>
      <Tile image={image} emoji={icon} title={title} price={`${price} ⭐`} onClick={() => onToggle(`stars-${itemType}`)} />
      {expanded && (
        <PurchaseSheet
          image={image}
          title={title}
          subtitle={description}
          priceText={`${price} ⭐`}
          buyLabel={`Купить за ${price} ⭐`}
          onBuy={pay}
          onClose={() => onToggle(`stars-${itemType}`)}
        />
      )}
    </>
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
  'Мои предметы': { icon: '🎒' },
  'Бусты': { icon: '⚡' },
  'Квесты': { icon: '🎯' },
  'Кастомизация': { icon: '🎭' },
  'Социальные': { icon: '🤝' },
};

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
        <div className="wallet-card">
          <div>
            <div className="wallet-sum">{state.coins.toLocaleString('ru-RU')}<small>EXC</small></div>
            {state.profileTitle && <div className="wallet-fund">🏅 {state.profileTitle}</div>}
          </div>
        </div>

        <div className="category-section">
          <div className="tile-grid">
            {Object.keys(SECTION_META).filter(sectionHasContent).map((title, i) => (
              <Tile key={title} wide={i === 0} cover emoji={SECTION_META[title].icon} title={title} onClick={() => setActiveSection(title)} />
            ))}
          </div>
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
        {!isMyItems && <div className="section-balance"><BalanceHeader coins={state.coins} rubles={profile?.sponsorBalanceEnabled === true ? (profile.sponsorCoins || 0) : null} /></div>}

        {isMyItems ? (
          <MyItemsView state={state} profile={profile} tickets={tickets} />
        ) : isSocial ? (
          <div className="tile-grid"><GiftCard expanded={expanded === 'gift'} onToggle={onToggle} balance={state.coins} onPurchased={reload} /></div>
        ) : (
          <div className="tile-grid">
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
                balance={state.coins}
                ownedFrames={profile?.ownedFrames}
                activeFrame={profile?.avatarFrameImage}
              />
            ))}
            {isCustomization && !(profile?.ownedFrames || []).includes('egc') && (
              <StarsShopCard
                itemType="AVATAR_FRAME"
                image={egcFrame}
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
          </div>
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
    return <div className="shop-empty"><div className="tile-emoji">📭</div>Заявок пока нет.</div>;
  }

  return (
    <div className="category-section" style={{ padding: '12px 16px', display: 'flex', flexDirection: 'column', gap: 12 }}>
      {rewards.map(r => (
        <div key={r.id}>
          <div className="order-card">
            <div className="order-art">
              {itemImage(r.rewardTitle) ? <img src={itemImage(r.rewardTitle)} alt="" loading="lazy" /> : '🎁'}
            </div>
            <div className="order-body">
              <div className="order-title">{shortTitle(r.rewardTitle)}</div>
              <div className="order-meta">
                <span className="order-status" style={{ color: STATUS_COLORS[r.status], background: `${STATUS_COLORS[r.status] || '#888888'}22` }}>{STATUS_LABELS[r.status] || r.status}</span>
                <span>{r.priceCoins.toLocaleString('ru-RU')} EXC</span>
                <span>{r.createdAt}</span>
              </div>
            </div>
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
