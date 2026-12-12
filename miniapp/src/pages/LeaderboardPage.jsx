import { useEffect, useState } from 'react';
import { getLeaderboard } from '../api/client';
import VantaBackground from '../components/VantaBackground';
import BackButton from '../components/BackButton';
import PlayerSheet from '../components/PlayerSheet';
import './QuestsPage.css';
import './LeaderboardPage.css';
import Skeleton from '../components/Skeleton';

const MEDALS = ['🥇', '🥈', '🥉'];

function EntryRow({ entry, isMe, onOpen }) {
  // нажатие открывает профиль игрока (старая версия сервера не отдаёт playerId - тогда строка как раньше)
  const Row = entry.playerId ? 'button' : 'div';
  return (
    <Row type={entry.playerId ? 'button' : undefined} className={`lb-row ${isMe ? 'lb-row-me' : ''}`}
      onClick={entry.playerId ? () => onOpen(entry) : undefined}>
      <div className="lb-rank">{entry.rank <= 3 ? MEDALS[entry.rank - 1] : entry.rank}</div>
      <div className="lb-info">
        <div className="lb-nickname">{entry.nickname}{entry.egcPass ? ' ⭐' : ''}</div>
        <div className="lb-sub">{entry.levelName}{entry.profileTitle ? ` · ${entry.profileTitle}` : ''}</div>
      </div>
      <div className="lb-xp">{entry.xp.toLocaleString()} XP</div>
    </Row>
  );
}

export default function LeaderboardPage() {
  const [type, setType] = useState('overall');
  const [data, setData] = useState(null);
  const [error, setError] = useState(null);
  const [opened, setOpened] = useState(null);

  useEffect(() => {
    setData(null);
    setError(null);
    getLeaderboard(type).then(setData).catch(() => setError('Не удалось загрузить рейтинг. Попробуйте ещё раз.'));
  }, [type]);

  return (
    <div className="lb-page">
      <VantaBackground
        effect="NET"
        config={{
          color: 0x7B68EE,
          backgroundColor: 0x0d0d1a,
          points: 12,
          maxDistance: 18,
          spacing: 16,
          showDots: true,
          mouseControls: true,
          touchControls: true,
          gyroControls: false,
          scale: 1.0,
          scaleMobile: 0.8,
        }}
      />
      <div className="lb-content">
      <div style={{ padding: '4px 0 8px' }}><BackButton label="Назад" /></div>
      <div className="view-toggle">
        <button className={`view-tab ${type === 'overall' ? 'active' : ''}`} onClick={() => setType('overall')}>
          🌍 Общий
        </button>
        <button className={`view-tab ${type === 'weekly' ? 'active' : ''}`} onClick={() => setType('weekly')}>
          📆 Неделя
        </button>
      </div>

      {type === 'weekly' && (
        <div className="lb-hint">Сбрасывается каждый понедельник</div>
      )}

      {error && <div className="page-center error-msg">{error}</div>}
      {!error && data === null && <div style={{ padding: 16 }}><Skeleton /></div>}

      {!error && data && (
        <>
          <div className="lb-list">
            {data.entries.map(entry => (
              <EntryRow key={entry.playerId ?? entry.telegramId ?? entry.rank} entry={entry} onOpen={setOpened}
                isMe={!!data.me && (entry.playerId != null ? entry.playerId === data.me.playerId : entry.telegramId === data.me.telegramId)} />
            ))}
            {data.entries.length === 0 && (
              <div className="page-center">Рейтинг пока пуст.</div>
            )}
          </div>

          {data.me && (
            <div className="lb-me-card">
              <div className="lb-me-title">▶ Ты</div>
              <div className="lb-me-row">
                <span>{data.me.rank} место</span>
                <span>{data.me.xp.toLocaleString()} XP</span>
              </div>
              {data.me.leagueName && (
                <div className="lb-me-league">
                  🏅 Лига: <b>{data.me.leagueName}</b>
                  {data.me.leagueExcPrize > 0 && <> · приз +{data.me.leagueExcPrize} EXC</>}
                </div>
              )}
            </div>
          )}
        </>
      )}
      </div>
      {opened && <PlayerSheet playerId={opened.playerId} preview={opened} onClose={() => setOpened(null)} />}
    </div>
  );
}
