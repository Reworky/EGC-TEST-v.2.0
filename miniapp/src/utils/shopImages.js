import cs2Images from '../data/cs2Images.json';

const base = import.meta.env.BASE_URL;
export const asset = path => `${base}${path}`;

const GAME_COVERS = [
  ['Brawl Stars', 'brawl_stars'], ['Clash Royale', 'clash_royale'], ['Clash of Clans', 'clash_of_clans'],
  ['PUBG Mobile', 'pubg_mobile'], ['PUBG PC', 'pubg_pc'], ['Steam', 'steam'], ['Telegram', 'stars'], ['⭐', 'stars'],
];

/** Картинка предмета по названию товара или заявки; null - подходящей картинки нет. */
export function itemImage(title = '') {
  if (cs2Images[title]) return asset(cs2Images[title]);
  const game = GAME_COVERS.find(([prefix]) => title.startsWith(prefix));
  return game ? asset(`games/${game[1]}.jpg`) : null;
}

/** «CS2 скин - AK-47 | Wintergreen (Field-Tested)» -> «AK-47 | Wintergreen». */
export const shortTitle = (title = '') => title.replace(/^CS2 (скин|кейс|капсула) - /, '').replace(/ \((Factory New|Minimal Wear|Field-Tested|Well-Worn|Battle-Scarred)\)$/, '');
