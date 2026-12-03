// Внешний вид игрока: цвет и значок ранга, рамки аватара. Общие для своего профиля и профиля другого игрока.
import fireFrame from '../assets/frames/fire.png';
import iceFrame from '../assets/frames/ice.png';
import purpleFrame from '../assets/frames/purple.png';
import goldFrame from '../assets/frames/gold.png';
import egcFrame from '../assets/frames/egc.png';

export const RANK_STYLES = {
  'Новичок':              { primary: '#9CA3AF', icon: '🥚' },
  'Игрок':               { primary: '#60A5FA', icon: '🎮' },
  'Ветеран':             { primary: '#34D399', icon: '⚔️' },
  'Элита':               { primary: '#A78BFA', icon: '💎' },
  'Легенда':             { primary: '#FB923C', icon: '⭐' },
  'Герой EXPERIENCE':    { primary: '#FBBF24', icon: '🌟' },
  'Чемпион EXPERIENCE':  { primary: '#818CF8', icon: '🏆' },
  'Амбассадор EXPERIENCE':{ primary: '#E2E8F0', icon: '🚀' },
};
export const DEFAULT_RANK = { primary: '#9CA3AF', icon: '🥚' };

export const FRAME_IMAGES = { fire: fireFrame, ice: iceFrame, purple: purpleFrame, gold: goldFrame, egc: egcFrame };
// Все рамки нормализованы к одному холсту (642×642, кольцо ~585×572 по центру) по образцу
// fire.png — единый размер теперь корректен для всех, без индивидуальных компенсаций (2026-09-14).
export const FRAME_SIZES = { fire: 130, ice: 130, purple: 130, gold: 130, egc: 130 };
