import { useRef, useState } from 'react';
import { lookupGameAccount, confirmGameAccount } from '../../api/client';
import { errorText } from '../../utils/errorText';

// Привязка игрового аккаунта прямо в квесте (03.12.2026): тот же путь, что в боте — ввести, «Это ты?», привязать.
export const GAME_LINK = {
  NEEDS_BRAWL_TAG: { game: 'brawl', title: 'Тег Brawl Stars', placeholder: '#ABC123', hint: '/quests/brawl_tag_hint.webp', hintText: 'Тег под аватаркой в профиле игры.' },
  NEEDS_CLASH_TAG: { game: 'coc', title: 'Тег Clash of Clans', placeholder: '#ABC123', hintText: 'Тег под ником в профиле игры.' },
  NEEDS_CLASH_ROYALE_TAG: { game: 'cr', title: 'Тег Clash Royale', placeholder: '#ABC123', hintText: 'Тег под ником в профиле игры.' },
  NEEDS_DOTA_LINK: { game: 'dota', title: 'Аккаунт Dota 2', placeholder: 'Friend ID или ссылка Steam', hintText: 'В Dota 2 включи «Expose Public Match Data» (Настройки → Социальное).' },
  NEEDS_CS2_LINK: { game: 'cs2', title: 'Аккаунт Steam', placeholder: 'Ссылка на профиль Steam', hintText: 'В Steam «Игровая статистика» должна быть открыта всем.' },
  NEEDS_PUBG_LINK: { game: 'pubg', title: 'Аккаунт PUBG PC', placeholder: 'Ник в PUBG (Steam)' },
};

const NO_ANSWER = 'Нет ответа от сервера. Проверь интернет и попробуй ещё раз.';

export default function GameLinkForm({ link, onLinked }) {
  const [value, setValue] = useState('');
  const [found, setFound] = useState(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const sending = useRef(false);

  async function run(fn) {
    if (sending.current) return;
    sending.current = true;
    setBusy(true);
    setError(null);
    try {
      await fn();
    } catch (e) {
      setError(errorText(e, NO_ANSWER));
    } finally {
      sending.current = false;
      setBusy(false);
    }
  }

  const search = () => {
    if (!value.trim()) return;
    run(async () => {
      const res = await lookupGameAccount(link.game, value.trim());
      if (res.success) setFound(res); else setError(res.message);
    });
  };

  const confirm = () => run(async () => {
    const res = await confirmGameAccount(link.game, value.trim());
    if (res.success) onLinked(); else { setFound(null); setError(res.message); }
  });

  return (
    <div className="glink">
      <div className="glink-title">{link.title}</div>
      {found ? (
        <>
          <div className="glink-found">
            <div className="glink-found-name">{found.name}</div>
            <div className="glink-found-detail">{found.detail}</div>
          </div>
          <div className="glink-ask">Это ты?</div>
          <button className="quest-btn" disabled={busy} onClick={confirm}>{busy ? 'Секунду...' : 'Да, это я'}</button>
          <button className="quest-btn glink-alt" disabled={busy} onClick={() => { setFound(null); setError(null); }}>Ввести другой</button>
        </>
      ) : (
        <>
          {link.hint && <img className="glink-hint-img" src={link.hint} alt="" onError={e => { e.currentTarget.style.display = 'none'; }} />}
          {link.hintText && <div className="glink-hint">{link.hintText}</div>}
          <input
            type="text"
            className="quest-text-input"
            placeholder={link.placeholder}
            value={value}
            autoCapitalize={link.placeholder.startsWith('#') ? 'characters' : 'off'}
            autoCorrect="off"
            spellCheck={false}
            onChange={e => setValue(e.target.value)}
            onKeyDown={e => { if (e.key === 'Enter') search(); }}
          />
          <button className="quest-btn" disabled={busy || !value.trim()} onClick={search}>{busy ? 'Ищем...' : 'Найти'}</button>
        </>
      )}
      {error && <div className="quest-message glink-error">{error}</div>}
    </div>
  );
}
