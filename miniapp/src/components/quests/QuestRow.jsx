/** Компактная карточка квеста: картинка или значок, название, награда и короткая строка под ними. */
export default function QuestRow({ image, emoji, wideArt, photoArt, title, reward, meta, note, status, progress, highlight, onClick, children }) {
  return (
    <div className={`q3-row ${highlight ? 'q3-row-new' : ''}`} onClick={onClick}>
      <div className={`q3-art ${wideArt ? 'q3-art-wide' : ''} ${photoArt ? 'q3-art-photo' : ''}`}>
        {image
          ? <img src={image} alt="" loading="lazy" decoding="async" onError={e => { e.currentTarget.style.visibility = 'hidden'; }} />
          : <span>{emoji}</span>}
      </div>
      <div className="q3-body">
        <div className="q3-title">{title}</div>
        {reward}
        {note && <div className="q3-note">{note}</div>}
        {(status || meta) && (
          <div className="q3-meta">
            {status && <span className="q3-status" style={{ color: status.color, background: `${status.color}22` }}>{status.label}</span>}
            {meta}
          </div>
        )}
        {progress && (
          <div className="q3-progress-line">
            <div className="q3-progress"><span style={{ width: `${Math.min(100, Math.round(100 * progress.value / progress.max))}%` }} /></div>
            <b>{progress.value}/{progress.max}</b>
          </div>
        )}
      </div>
      {children}
    </div>
  );
}

const ICONS = [
  [/голов|хедшот/i, '🎯'], [/убей|убийств|фраг|урон/i, '💥'], [/выигр|побед/i, '🏆'], [/трофе|кубк/i, '🥇'],
  [/раунд|сразись|бо(й|я|ёв|ев)|матч|сыграй/i, '⚔️'], [/ранг|уров|ратуш|достигни|подними/i, '📈'],
  [/собери|добудь|золот|ресурс|пожертв|подари|кристал/i, '💎'], [/выживи|проживи|защит/i, '🛡️'],
];

/** Значок задания по словам в названии (картинок под каждый квест в проекте нет). */
export const questIcon = (title = '') => ICONS.find(([re]) => re.test(title))?.[1] || '🎮';

/** «осталось N дн» из expiresAt; часы не показываем: пояс сервера в ответе не передаётся (считаем как UTC). */
export function timeLeft(expiresAt) {
  if (!expiresAt) return null;
  const ms = new Date(/[zZ+]/.test(expiresAt) ? expiresAt : `${expiresAt}Z`).getTime() - Date.now();
  if (Number.isNaN(ms)) return null;
  if (ms <= 0) return 'срок вышел';
  const days = Math.floor(ms / 86_400_000);
  return days >= 2 ? `осталось ${days} дн` : 'меньше 2 дней';
}
