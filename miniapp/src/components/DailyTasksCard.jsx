import { useEffect, useState } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { getDailyTasks, claimDailyTasks } from '../api/client';
import RewardAdButton from './RewardAdButton';
import DayRewardSheet from './DayRewardSheet';

/** «Задания дня»: бонус, квест, сундук дня → «Сундук заданий» (те же правила и сервис, что в боте). */
export default function DailyTasksCard({ refreshKey, onClaimed }) {
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  // Окно бонуса или сундука дня: null | 'bonus' | 'chest' (ссылка ?section=chest открывает сундук сразу)
  const [sheet, setSheet] = useState(() => searchParams.get('section') === 'chest' ? 'chest' : null);
  const [localKey, setLocalKey] = useState(0);
  const [data, setData] = useState(null);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState(null);
  const [messageOk, setMessageOk] = useState(false);

  function load() {
    return getDailyTasks().then(setData).catch(() => {});
  }

  // refreshKey меняется, когда игрок забрал бонус/сундук прямо на странице — отметки обновляются сразу.
  useEffect(() => { load(); }, [refreshKey, localKey]);

  // Пока грузится, функция выключена или сервер недоступен — карточки просто нет.
  if (!data || !data.enabled) return null;

  async function handleClaim() {
    setBusy(true);
    setMessage(null);
    try {
      const res = await claimDailyTasks();
      setMessage(res.message);
      setMessageOk(!!res.success);
      await load();
      if (res.success) onClaimed?.();
    } catch {
      setMessage('Не получилось, попробуйте чуть позже.');
      setMessageOk(false);
    } finally {
      setBusy(false);
    }
  }

  const questText = data.firstQuest ? 'Выполни первый квест' : 'Выполни 1 квест';
  // Бонус и сундук открываются окном и когда уже получены: там реклама за награду и призы
  const rows = [
    { done: data.bonusDone, text: 'Забери ежедневный бонус', action: !data.claimed ? () => setSheet('bonus') : null, actionText: data.bonusDone ? 'Открыть →' : 'Забрать →' },
    { done: data.questDone, text: questText, action: !data.questDone && !data.claimed ? () => navigate('/quests') : null },
    { done: data.chestDone, text: 'Открой сундук дня', action: !data.claimed ? () => setSheet('chest') : null, actionText: 'Открыть →' },
  ];

  return (
    <div className="ref-progress-card dt-card">
      <div className="dt-head">
        <span className="dt-title">📋 Задания дня</span>
        <span className="dt-count">{data.doneCount}/3</span>
      </div>
      <div className="dt-list">
        {rows.map(r => (
          <div key={r.text} className={`dt-row ${r.done ? 'done' : ''}`}>
            <span className="dt-mark">{r.done ? '✅' : '⚪'}</span>
            <span className="dt-text">{r.text}</span>
            {r.action && <button type="button" className="dt-go" onClick={r.action}>{r.actionText || 'К квестам →'}</button>}
          </div>
        ))}
      </div>
      <div className="dt-reward">
        🎁 За все три — Награда дня: +{data.rewardExc} EXC и 🎟️ {data.rewardTickets} билет колеса
      </div>
      {data.ready && (
        <button className="quest-btn" disabled={busy} onClick={handleClaim}>
          {busy ? 'Секунду...' : '🎁 Забрать награду дня'}
        </button>
      )}
      {data.claimed && !message && <div className="dt-claimed">✅ Получено. Новые — завтра.</div>}
      {message && <div className={`dt-message ${messageOk ? 'ok' : ''}`}>{message}</div>}
      {messageOk && <RewardAdButton placement="dtasks" onRewarded={onClaimed} />}
      {sheet && <DayRewardSheet kind={sheet} onClose={() => setSheet(null)} onChanged={() => { setLocalKey(k => k + 1); onClaimed?.(); }} />}
    </div>
  );
}
