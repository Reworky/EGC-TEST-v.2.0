import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { getPlayer, getPlayerAvatarUrl } from '../api/client';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { RANK_STYLES, DEFAULT_RANK, FRAME_IMAGES } from '../data/playerLook';
import './PlayerSheet.css';

// Профиль другого игрока (03.12.2026): открывается из «Топа» и отряда. Без денег, лимитов и привязок.
// Пока открыт мини-апп, профили и аватары держим в памяти: повторное открытие мгновенное.
const players = new Map();
const avatars = new Map();

function plural(n, one, few, many) {
  const m10 = n % 10, m100 = n % 100;
  if (m100 >= 11 && m100 <= 14) return many;
  if (m10 === 1) return one;
  if (m10 >= 2 && m10 <= 4) return few;
  return many;
}

const fmt = n => (n ?? 0).toLocaleString('ru-RU');
const date = iso => (iso ? iso.split('-').reverse().join('.') : null);

/** preview — то, что уже известно из списка (ник, ранг): показываем сразу, пока грузится остальное. children — доп. кнопки (например, «Исключить»). */
export default function PlayerSheet({ playerId, preview, busy, onClose, children }) {
  const [player, setPlayer] = useState(() => players.get(playerId) || null);
  const [failed, setFailed] = useState(false);
  const [avatar, setAvatar] = useState(() => avatars.get(playerId) || null);
  const close = () => { if (!busy) onClose(); };
  useTelegramBack(true, close);

  useEffect(() => {
    let cancelled = false;
    setFailed(false);
    getPlayer(playerId)
      .then(p => {
        players.set(playerId, p);
        if (cancelled) return;
        setPlayer(p);
        if (p.hasAvatar && !avatars.has(playerId)) {
          getPlayerAvatarUrl(playerId).then(url => {
            avatars.set(playerId, url);
            if (!cancelled) setAvatar(url);
          }).catch(() => {});
        }
      })
      .catch(() => { if (!cancelled) setFailed(true); });
    return () => { cancelled = true; };
  }, [playerId]);

  const p = player || preview || {};
  const rank = RANK_STYLES[p.levelName] || DEFAULT_RANK;
  const frame = player && FRAME_IMAGES[player.avatarFrameImage];
  const ring = player?.avatarFrameColor || rank.primary;

  return createPortal(
    <div className="pl-overlay" onClick={e => { e.stopPropagation(); close(); }}>
      <div className="pl-sheet" onClick={e => e.stopPropagation()}>
        <div className={`pl-avatar-wrap${frame ? '' : ' pl-no-frame'}`}>
          <div className="pl-avatar" style={{ borderColor: frame ? 'transparent' : ring, color: ring, background: avatar ? 'transparent' : `${ring}22` }}>
            {avatar ? <img src={avatar} alt="" /> : (p.nickname?.[0]?.toUpperCase() || '?')}
          </div>
          {frame && <img className="pl-frame" src={frame} alt="" />}
        </div>
        <div className="pl-name">{p.nickname}{player?.egcPass ? ' ⭐' : ''}</div>
        {(player?.profileTitle || player?.friendBadgeName) && (
          <div className="pl-badges">
            {player.profileTitle && <span>🏅 {player.profileTitle}</span>}
            {player.friendBadgeName && <span>{player.friendBadgeName}</span>}
          </div>
        )}
        {p.levelName && (
          <div className="pl-rank" style={{ color: rank.primary }}>
            {rank.icon} {player ? `Ур. ${player.level} · ` : ''}{p.levelName}
            {player && <span> · {fmt(player.xp)} XP</span>}
          </div>
        )}

        {player ? (
          <>
            <div className="pl-stats">
              <div><b>#{fmt(player.overallRank)}</b><small>в топе</small></div>
              <div><b>{fmt(player.completedQuests)}</b><small>{plural(player.completedQuests, 'квест', 'квеста', 'квестов')}</small></div>
              <div><b>{fmt(player.streakDays)}</b><small>{plural(player.streakDays, 'день', 'дня', 'дней')} подряд</small></div>
            </div>
            {(player.squadName || player.joinedAt) && (
              <div className="pl-rows">
                {player.squadName && <div><span>Отряд</span><b>{player.squadName}</b></div>}
                {player.joinedAt && <div><span>В клубе с</span><b>{date(player.joinedAt)}</b></div>}
              </div>
            )}
          </>
        ) : failed ? (
          <div className="pl-error">Не удалось загрузить профиль.</div>
        ) : (
          <div className="pl-stats pl-loading"><div /><div /><div /></div>
        )}

        {children}
        <button type="button" className="pl-close" disabled={busy} onClick={close}>Закрыть</button>
      </div>
    </div>,
    document.body,
  );
}
