import { useState } from 'react';
import { rub } from '../../utils/rub';
import { getCs2Cases, purchaseItem } from '../../api/client';
import { useSaved, pendingLabel } from '../../hooks/useSaved';
import { asset, itemImage, shortTitle } from '../../utils/shopImages';
import PurchaseSheet from '../PurchaseSheet';
import Skeleton, { LoadFailed } from '../Skeleton';
import Tile from './Tile';

const fmt = n => n.toLocaleString('ru-RU');

// Магазин в рублях (17.12.2026): у предмета с ценой в рублях сервер присылает rubleShop и sponsorPrice
const isRub = item => !!(item && item.rubleShop && item.sponsorPrice > 0);
const priceOf = (item, fallback) => (item ? (isRub(item) ? item.sponsorPrice : item.effectivePrice) : fallback);

// Предметы CS2 (скины, кейсы, капсулы): одно поле и одно предупреждение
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
    Отменишь принятый: рубли не вернутся, Steam на 30 дней закроет обмены и отменит обмены за 7 дней.
  </div>
);

/**
 * Сетка предметов CS2: сортировка по цене, фильтр «Хватает EXC» и окно покупки.
 * entries: {key, title, sheetTitle, sub, subtitle, image, price, shopItem, details}
 */
function Cs2Grid({ entries, balance: excBalance, rubBalance = null, pending, lastTradeUrl, onPurchased, filters }) {
  const [expensiveFirst, setExpensiveFirst] = useState(false);
  const [onlyAffordable, setOnlyAffordable] = useState(false);
  const [selectedKey, setSelectedKey] = useState(null);

  const rubleMode = entries.some(e => isRub(e.shopItem));
  const balance = rubleMode ? rubBalance : excBalance;
  const showPrice = p => (rubleMode ? rub(p) : `${fmt(p)} EXC`);
  const affordable = e => balance != null && e.price <= balance;
  const shown = entries
    .filter(e => !onlyAffordable || affordable(e))
    .sort((a, b) => (expensiveFirst ? b.price - a.price : a.price - b.price));
  const selected = entries.find(e => e.key === selectedKey);
  const item = selected?.shopItem;
  const price = selected ? showPrice(selected.price) : '';

  return (
    <div className="category-section">
      {filters}
      <div className="shop-tools">
        <button type="button" className={`cs2-type ${onlyAffordable ? 'active' : ''}`} disabled={balance == null}
          onClick={() => setOnlyAffordable(v => !v)}>{rubleMode ? '✓ Хватает рублей' : '✓ Хватает EXC'}</button>
        <button type="button" className="cs2-type" onClick={() => setExpensiveFirst(v => !v)}>
          {expensiveFirst ? 'Цена ↓' : 'Цена ↑'}
        </button>
      </div>

      {shown.length === 0 && <div className="shop-empty">Пока ни на что не хватает.</div>}
      <div className="cs2-grid">
        {shown.map(e => (
          <Tile key={e.key} image={e.image} title={e.title} sub={e.sub} price={rubleMode ? rub(e.price) : e.price}
            progress={balance != null && !affordable(e) ? balance / e.price : null} onClick={() => setSelectedKey(e.key)} />
        ))}
      </div>

      {selected && (
        <PurchaseSheet
          image={selected.image}
          title={selected.sheetTitle || selected.title}
          subtitle={selected.subtitle}
          priceText={selected.buyWhat ? null : price}
          balance={balance}
          cost={selected.price}
          warning={TRADE_WARNING}
          input={tradeUrlInput(lastTradeUrl)}
          note={item?.statusNote}
          sponsorPrice={item?.sponsorPrice || 0}
          rubleMode={isRub(item)}
          buyLabel={selected.buyWhat ? `Купить ${selected.buyWhat} за ${price}` : `Купить за ${price}`}
          pending={pending}
          disabledLabel={pending || (item && !item.locked) ? null
            : `${!item ? '🔒 Скоро откроется' : 'Недоступно'}${selected.buyWhat ? ` · ${price}` : ''}`}
          onBuy={(url, sponsor) => purchaseItem(item.id, url, isRub(item) || sponsor)}
          onSuccess={onPurchased}
          onClose={() => setSelectedKey(null)}
        >
          {selected.details}
        </PurchaseSheet>
      )}
    </div>
  );
}

/** Скины: фильтр по типу оружия. */
export function Cs2Skins({ catalog, shopItems, ...rest }) {
  const [type, setType] = useState('all');
  const entries = catalog.skins
    .filter(s => type === 'all' || s.type === type)
    .map(s => {
      const [weapon, finish] = s.name.split(' | ');
      const shopItem = s.itemId ? shopItems.find(i => i.id === s.itemId) : null;
      return {
        key: s.key, title: finish || s.name, sub: finish ? weapon : null, sheetTitle: s.name,
        subtitle: `Состояние: ${s.wear}`, image: asset(`skins/${s.key}.jpg`), shopItem,
        price: priceOf(shopItem, s.priceExc),
      };
    });
  const filters = (
    <div className="cs2-types">
      {[['all', 'Все'], ...Object.entries(catalog.types)].map(([key, label]) => (
        <button key={key} type="button" className={`cs2-type ${type === key ? 'active' : ''}`} onClick={() => setType(key)}>{label}</button>
      ))}
    </div>
  );
  return <Cs2Grid entries={entries} filters={filters} {...rest} />;
}

/** Кейсы: цена и доступность из списка товаров игрока (в каталоге кейсов цена общая и может отличаться от списываемой). */
export function Cs2Cases({ shopItems, itemsState, ...rest }) {
  const casesState = useSaved('cs2Cases', getCs2Cases);
  const { data: cases, failed, reload } = casesState;
  if (!cases) {
    return <div className="category-section">{failed ? <LoadFailed text="Кейсы не загрузились." onRetry={reload} /> : <Skeleton tiles />}</div>;
  }
  const entries = cases.map(c => {
    const shopItem = c.itemId ? shopItems.find(i => i.id === c.itemId) : null;
    return {
      key: c.key, title: c.name, sheetTitle: `Кейс «${c.name}»`, image: asset(`cases/${c.key}.jpg`), shopItem,
      subtitle: c.withKey ? 'Кейс + ключ' : '🔑 Без ключа: ключ покупается в Steam',
      price: priceOf(shopItem, c.priceExc),
      // игроки принимали список за товары без цен: цену кейса показываем в самой кнопке «Купить кейс за ...»
      buyWhat: 'кейс',
      details: c.skins.length > 0 && (
        <details className="sheet-contents">
          <summary>Что может выпасть ({c.skins.length})</summary>
          <ul className="cs2-skins">{c.skins.map(s => <li key={s}>{s}</li>)}</ul>
          Ножи и перчатки в список не входят.
        </details>
      ),
    };
  });
  return <Cs2Grid entries={entries} pending={pendingLabel(itemsState, casesState)} {...rest} />;
}

/** Капсулы берутся из списка товаров (отдельного каталога на сервере нет). */
export function Cs2Capsules({ shopItems, itemsState, ...rest }) {
  if (!itemsState.data) {
    return <div className="category-section">{itemsState.failed ? <LoadFailed text="Капсулы не загрузились." onRetry={itemsState.reload} /> : <Skeleton tiles />}</div>;
  }
  const entries = shopItems.filter(i => i.category === 'CS2 капсулы').map(i => {
    const name = shortTitle(i.title);
    const title = name.replace(/^Капсула с наклейками /, '');
    return {
      key: String(i.id), title: title.charAt(0).toUpperCase() + title.slice(1), sheetTitle: name,
      subtitle: 'Открывается без ключа', image: itemImage(i.title), shopItem: i, price: priceOf(i, i.effectivePrice),
    };
  });
  if (entries.length === 0) return <div className="shop-empty">Капсулы скоро появятся.</div>;
  return <Cs2Grid entries={entries} pending={pendingLabel(itemsState)} {...rest} />;
}
