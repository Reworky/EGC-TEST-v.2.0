import { useEffect, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { getMySquad, createSquad, joinSquad, leaveSquad, disbandSquad, kickSquadMember, getSquadLeaderboard, getSquadOverallLeaderboard, getSquadCatalog, joinOpenSquad, setSquadRecruitment, getSquadFlagUrl, getSquadView, requestJoinSquad, getSquadRequests, decideSquadRequest } from '../api/client';
import BackButton from '../components/BackButton';
import PurchaseSheet from '../components/PurchaseSheet';
import PlayerSheet from '../components/PlayerSheet';
import Skeleton, { LoadFailed } from '../components/Skeleton';
import { useTelegramBack } from '../hooks/useTelegramBack';
import { errorText } from '../utils/errorText';
import './QuestsPage.css';
import './ShopPage.css';
import './SquadsPage.css';

const MEDALS = ['🥇', '🥈', '🥉'];
const AVATAR_COLORS = ['#7c3aed', '#0e8f7e', '#b4552d', '#2f6fd0', '#a23a6e', '#5a7d2a', '#8a5bd0', '#9a7818'];
const NO_ANSWER = 'Не получили ответ. Обнови экран, прежде чем повторять.';
const TOP_PRIZE_TEXT = '10 000 EXC';
const MEMBERS_SHOWN = 4;
const DEFAULT_COVER = `${import.meta.env.BASE_URL}squads/cover.jpg`;

const fmt = n => Number(n || 0).toLocaleString('ru-RU');
function plural(n, one, few, many) {
  const m100 = n % 100, m10 = n % 10;
  if (m100 >= 11 && m100 <= 14) return many;
  if (m10 === 1) return one;
  if (m10 >= 2 && m10 <= 4) return few;
  return many;
}
const days = n => `${n} ${plural(n, 'день', 'дня', 'дней')}`;

// Прошлые ответы держим в памяти, пока открыт мини-апп: раздел и вкладки показываются сразу, свежие данные подменяют их в фоне.
// На телефон не пишем: здесь чужие ники и идентификаторы участников.
const memory = { squad: undefined, catalog: null, boards: {}, views: {}, flags: new Map() };
const FLAG_TTL = 5 * 60_000;
// Состав изменился: каталог, рейтинг и карточки отрядов устарели
function forgetLists() { memory.catalog = null; memory.boards = {}; memory.views = {}; }

/** Ссылка на картинку флага отряда (null - флага нет или ещё не загружен). */
function useSquadFlag(squadId, hasFlag) {
  const [loaded, setLoaded] = useState(() => ({ id: squadId, url: memory.flags.get(squadId)?.url || null }));

  useEffect(() => {
    if (!hasFlag) return undefined;
    const cached = memory.flags.get(squadId);
    if (cached && Date.now() - cached.at < FLAG_TTL) return undefined;
    let alive = true;
    getSquadFlagUrl(squadId).then(fresh => {
      const old = memory.flags.get(squadId)?.url;
      memory.flags.set(squadId, { url: fresh, at: Date.now() });
      if (alive) setLoaded({ id: squadId, url: fresh });
      // прежнюю ссылку освобождаем, когда картинка уже заменена
      if (old) setTimeout(() => URL.revokeObjectURL(old), 1000);
    }).catch(() => {});
    return () => { alive = false; };
  }, [squadId, hasFlag]);

  if (!hasFlag) return null;
  return loaded.id === squadId ? loaded.url : memory.flags.get(squadId)?.url || null;
}

/** Обложка: флаг отряда, а если его нет - картинка гонки отрядов. */
function Cover({ squadId, hasFlag, title, note, chips, tall }) {
  const flag = useSquadFlag(squadId, hasFlag);
  return (
    <div className={`sq-cover${tall ? ' sq-cover-tall' : ''}`}>
      <img src={flag || DEFAULT_COVER} alt="" />
      <div className="sq-cover-text">
        <h1>{title}</h1>
        {note && <p>{note}</p>}
        {chips && <div className="sq-chips">{chips.filter(Boolean).map(chip => <span key={chip}>{chip}</span>)}</div>}
      </div>
    </div>
  );
}

function Avatar({ name }) {
  const code = [...(name || '?')].reduce((sum, ch) => sum + ch.codePointAt(0), 0);
  return <span className="sq-avatar" style={{ background: AVATAR_COLORS[code % AVATAR_COLORS.length] }}>{[...(name || '?')][0]?.toUpperCase()}</span>;
}

/** Нижнее окно: те же стили, что у окна покупки в магазине. */
function SquadSheet({ label, busy = false, onClose, children }) {
  const close = () => { if (!busy) onClose(); };
  useTelegramBack(true, close);
  return createPortal(
    <div className="sheet-overlay" onClick={close}>
      <div className="sheet" role="dialog" aria-label={label} onClick={e => e.stopPropagation()}>
        {children}
        <button type="button" className="sq-btn sq-btn-ghost" disabled={busy} onClick={close}>Закрыть</button>
      </div>
    </div>,
    document.body,
  );
}

function openInvite(squad) {
  const url = `https://t.me/share/url?url=${encodeURIComponent(squad.inviteLink)}&text=${encodeURIComponent(`Вступай в мой отряд «${squad.name}» в EGC`)}`;
  const tg = window.Telegram?.WebApp;
  if (tg?.openTelegramLink) tg.openTelegramLink(url); else window.open(url, '_blank', 'noopener');
}

function Goal({ squad }) {
  // Старый бэкенд (до деплоя цели недели) полей цели не присылает — тогда блок не показываем.
  if (squad.goalTarget === undefined) return null;
  const need = squad.goalMinMembers || 3;
  const done = squad.goalEligible ? squad.goalDone : squad.members.length;
  const target = squad.goalEligible ? squad.goalTarget : need;
  const pct = target > 0 ? Math.min(100, Math.round((done / target) * 100)) : 0;
  const left = Math.max(target - done, 0);
  return (
    <div className="sq-card sq-row">
      <div className="sq-ring" style={{ background: `conic-gradient(${squad.goalReached ? '#22c55e' : '#a855f7'} 0 ${pct}%, rgba(255,255,255,0.1) 0)` }}>
        <span>{done}/{target}</span>
      </div>
      <div className="sq-grow">
        <b>Цель недели</b>
        {squad.goalEligible ? (
          <>
            <div className="sq-muted">{squad.goalReached ? '✅ Готово! Начислим в понедельник' : `Ещё ${left} ${plural(left, 'квест', 'квеста', 'квестов')}`}</div>
            <div className="sq-muted"><span className="sq-prize">+{squad.goalBonus} EXC</span> каждому с квестом</div>
          </>
        ) : (
          <div className="sq-muted">Откроется при {need} участниках — ещё {Math.max(left, 1)}</div>
        )}
      </div>
    </div>
  );
}

function SquadRequests({ onChanged }) {
  const [requests, setRequests] = useState(null);
  const [busyId, setBusyId] = useState(null);
  const [error, setError] = useState(null);

  useEffect(() => { getSquadRequests().then(setRequests).catch(() => setRequests([])); }, []);

  async function decide(id, accept) {
    setBusyId(id); setError(null);
    try {
      await decideSquadRequest(id, accept);
      setRequests(prev => prev.filter(r => r.id !== id));
      if (accept) { forgetLists(); await onChanged(); }
    } catch (err) {
      setError(errorText(err, NO_ANSWER));
    } finally { setBusyId(null); }
  }

  if (!requests || requests.length === 0) return null;
  return (
    <>
      <div className="sq-head">Заявки<span>{requests.length}</span></div>
      <div className="sq-list">
        {requests.map(r => (
          <div key={r.id} className="sq-item">
            <Avatar name={r.nickname} />
            <div className="sq-grow">
              <div className="sq-name">{r.nickname}</div>
              <div className="sq-muted">{r.levelName} · {fmt(r.xp)} XP</div>
            </div>
            <button type="button" className="sq-square" aria-label={`Принять ${r.nickname}`} disabled={busyId !== null} onClick={() => decide(r.id, true)}>✓</button>
            <button type="button" className="sq-square sq-square-ghost" aria-label={`Отклонить ${r.nickname}`} disabled={busyId !== null} onClick={() => decide(r.id, false)}>✕</button>
          </div>
        ))}
      </div>
      {error && <div className="sq-error" role="alert">{error}</div>}
    </>
  );
}

function SquadCard({ squad, onChanged, onGone }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [sheet, setSheet] = useState(null); // { type: 'manage' } | { type: 'member', id }
  const [asking, setAsking] = useState(null); // 'leave' | 'disband' - окно подтверждения
  const [copied, setCopied] = useState(false);
  const [showAll, setShowAll] = useState(false);
  const left = useRef(false);

  const members = [...squad.members].sort((a, b) => b.weeklyXp - a.weeklyXp);
  const shown = showAll ? members : members.slice(0, MEMBERS_SHOWN);
  const best = Math.max(1, members[0]?.weeklyXp || 0);
  const selected = sheet?.type === 'member' ? squad.members.find(m => m.telegramId === sheet.id) : null;
  const streak = squad.streakDays || 0;

  // Сбой действия показываем там, где нажали: в окне или под кодом отряда
  async function run(action) {
    setBusy(true);
    setError(null);
    try {
      await action();
      forgetLists();
      // кнопки остаются выключенными, пока не придут свежие данные
      await onChanged();
      return true;
    } catch (e) {
      setError(errorText(e, NO_ANSWER));
      return false;
    } finally {
      setBusy(false);
    }
  }

  async function handleKick(memberTelegramId) {
    if (await run(() => kickSquadMember(memberTelegramId))) setSheet(null);
  }

  function openSheet(next) {
    setError(null);
    setSheet(next);
  }

  // Выход и расформирование: подтверждаем в своём окне (системные окна в Telegram работают не везде), экран обновляем после его закрытия
  function ask(type) {
    setSheet(null);
    setAsking(type);
  }

  async function confirmLeave() {
    await (asking === 'disband' ? disbandSquad() : leaveSquad());
    left.current = true;
    return { success: true, message: asking === 'disband' ? 'Отряд расформирован.' : 'Ты больше не в отряде.' };
  }

  function closeConfirm() {
    setAsking(null);
    if (left.current) onGone();
  }

  function copyCode() {
    const failed = () => setError('Не удалось скопировать. Выдели код и скопируй вручную.');
    if (!navigator.clipboard) { failed(); return; }
    navigator.clipboard.writeText(squad.inviteCode)
      .then(() => { setCopied(true); setError(null); setTimeout(() => setCopied(false), 2000); })
      .catch(failed);
  }

  return (
    <div className="sq-screen">
      <Cover squadId={squad.id} hasFlag={squad.hasFlag} title={squad.name}
        chips={[`👥 ${squad.members.length}`, streak > 0 && `🔥 ${days(streak)}`, `⚡ ${fmt(squad.weeklyXp)} XP`]} />
      <Goal squad={squad} />
      {squad.weeklyBonusPoints > 0 && <div className="sq-note">🎉 В рейтинге +{fmt(squad.weeklyBonusPoints)} за приглашённых</div>}

      <button type="button" className="sq-btn sq-btn-gold" onClick={() => openInvite(squad)}>Пригласить в отряд</button>
      <div className="sq-code">
        Код <b>{squad.inviteCode}</b> · <button type="button" className="sq-link" onClick={copyCode}>{copied ? '✓ скопирован' : 'копировать'}</button>
      </div>
      {error && !sheet && <div className="sq-error" role="alert">{error}</div>}

      {squad.isCaptain && squad.pendingRequests > 0 && <SquadRequests onChanged={onChanged} />}

      <div className="sq-head">
        Участники
        <button type="button" onClick={() => openSheet({ type: 'manage' })}>{squad.isCaptain ? 'Управление ⚙️' : 'Ещё ⚙️'}</button>
      </div>
      <div className="sq-list">
        {shown.map((m, i) => {
          // профиль открывается у всех участников; у капитана в окне ещё «Исключить» (старый сервер без playerId - только капитану)
          const canOpen = m.playerId != null || (squad.isCaptain && !m.isCaptain);
          const Row = canOpen ? 'button' : 'div';
          return (
            <Row key={m.telegramId} className="sq-item" {...(canOpen ? { type: 'button', onClick: () => openSheet({ type: 'member', id: m.telegramId }) } : {})}>
              <span className="sq-place">{i + 1}</span>
              <Avatar name={m.nickname} />
              <span className="sq-grow">
                <span className="sq-name">{m.nickname}{m.isCaptain ? ' 👑' : ''}</span>
                <span className="sq-bar"><i style={{ width: `${Math.round((m.weeklyXp / best) * 100)}%` }} /></span>
              </span>
              <span className="sq-xp">{fmt(m.weeklyXp)}<small>XP за неделю</small></span>
            </Row>
          );
        })}
        {members.length > MEMBERS_SHOWN && (
          <button type="button" className="sq-more" onClick={() => setShowAll(v => !v)}>
            {showAll ? 'Свернуть' : `Все участники · ${members.length}`}
          </button>
        )}
      </div>

      {sheet?.type === 'manage' && (
        <SquadSheet label="Управление отрядом" busy={busy} onClose={() => setSheet(null)}>
          <div className="sheet-title">{squad.isCaptain ? 'Управление отрядом' : squad.name}</div>
          {squad.isCaptain ? (
            <>
              <button type="button" className="sq-card sq-row sq-switch-row" role="switch" aria-checked={!!squad.openRecruitment} disabled={busy}
                onClick={() => run(() => setSquadRecruitment(!squad.openRecruitment))}>
                <span className="sq-grow">
                  <b>Открытый набор</b>
                  <span className="sq-muted">{squad.openRecruitment ? 'Можно вступить без заявки' : 'Вступление по заявке'}</span>
                </span>
                <span className={`sq-switch${squad.openRecruitment ? ' on' : ''}`} />
              </button>
              <button type="button" className="sq-btn sq-btn-ghost sq-btn-danger" disabled={busy} onClick={() => ask('disband')}>Расформировать отряд</button>
            </>
          ) : (
            <button type="button" className="sq-btn sq-btn-ghost sq-btn-danger" disabled={busy} onClick={() => ask('leave')}>Покинуть отряд</button>
          )}
          {error && <div className="sq-error" role="alert">{error}</div>}
        </SquadSheet>
      )}

      {selected && selected.playerId != null && (
        <PlayerSheet playerId={selected.playerId} preview={selected} busy={busy} onClose={() => setSheet(null)}>
          {squad.isCaptain && !selected.isCaptain && (
            <button type="button" className="sq-btn sq-btn-ghost sq-btn-danger" disabled={busy} onClick={() => handleKick(selected.telegramId)}>
              {busy ? 'Секунду...' : 'Исключить из отряда'}
            </button>
          )}
          {error && <div className="sq-error" role="alert">{error}</div>}
        </PlayerSheet>
      )}
      {selected && selected.playerId == null && (
        <SquadSheet label={selected.nickname} busy={busy} onClose={() => setSheet(null)}>
          <div className="sq-row">
            <Avatar name={selected.nickname} />
            <div className="sq-grow">
              <div className="sheet-title">{selected.nickname}</div>
              <div className="sq-muted">{selected.levelName} · {fmt(selected.weeklyXp)} XP за неделю</div>
            </div>
          </div>
          <button type="button" className="sq-btn sq-btn-ghost sq-btn-danger" disabled={busy} onClick={() => handleKick(selected.telegramId)}>
            {busy ? 'Секунду...' : 'Исключить из отряда'}
          </button>
          {error && <div className="sq-error" role="alert">{error}</div>}
        </SquadSheet>
      )}

      {asking && (
        <PurchaseSheet
          title={asking === 'disband' ? 'Расформировать отряд?' : 'Покинуть отряд?'}
          subtitle={squad.name}
          buyLabel={asking === 'disband' ? 'Да, расформировать' : 'Да, покинуть'}
          noAnswerText={NO_ANSWER}
          onBuy={confirmLeave}
          onClose={closeConfirm}
        >
          <p className="sheet-hint">
            {asking === 'disband' ? 'Все участники будут исключены. Вернуть отряд нельзя.' : 'Вклад в цель недели этого отряда перестанет считаться.'}
          </p>
        </PurchaseSheet>
      )}
    </div>
  );
}

function SquadCatalog({ onChanged, hasSquad, onOpen }) {
  const [entries, setEntries] = useState(memory.catalog);
  const [query, setQuery] = useState('');
  const [busyId, setBusyId] = useState(null);
  const [error, setError] = useState(null);
  const [failed, setFailed] = useState(false);
  const latest = useRef(0);

  // latest: ответ на прежний запрос поиска не должен заменить более новый
  function load(q) {
    const id = ++latest.current;
    setFailed(false);
    getSquadCatalog(q)
      .then(list => {
        if (id !== latest.current) return;
        if (!q) memory.catalog = list;
        setEntries(list);
      })
      .catch(() => { if (id === latest.current) setFailed(true); });
  }

  // Поиск по названию: небольшая задержка, чтобы не слать запрос на каждую букву; без поиска грузим сразу.
  useEffect(() => {
    const q = query.trim() || undefined;
    const t = setTimeout(() => load(q), q ? 300 : 0);
    return () => { clearTimeout(t); latest.current += 1; };
  }, [query]);

  async function handleJoin(e) {
    setBusyId(e.id); setError(null);
    try {
      if (e.open !== false) {
        await joinOpenSquad(e.id);
        onChanged();
      } else {
        await requestJoinSquad(e.id);
        forgetLists();
        setEntries(prev => prev.map(x => x.id === e.id ? { ...x, requested: true } : x));
        setBusyId(null);
      }
    } catch (err) {
      setError(errorText(err, NO_ANSWER));
      setBusyId(null);
    }
  }

  return (
    <>
      <div className="sq-head">{hasSquad ? 'Отряды' : 'Куда вступить'}</div>
      <input className="sq-input" placeholder="Поиск по названию" aria-label="Поиск отряда"
        value={query} onChange={e => setQuery(e.target.value)} maxLength={30} />
      {error && <div className="sq-error" role="alert">{error}</div>}
      {failed && <LoadFailed text="Список отрядов не загрузился." onRetry={() => load(query.trim() || undefined)} />}
      {entries === null ? (failed ? null : <Skeleton count={3} />)
        : entries.length === 0 ? (
          <p className="sq-empty">{query.trim() ? 'Не найдено.' : 'Отрядов пока нет. Создай свой.'}</p>
        ) : (
          <div className="sq-list">
            {entries.map(e => (
              <div key={e.id} className="sq-item">
                <button type="button" className="sq-open" disabled={!onOpen} onClick={() => onOpen?.(e.id)}>
                  <Avatar name={e.name} />
                  <span className="sq-grow">
                    <span className="sq-name">{e.name}</span>
                    <span className="sq-muted">👥 {e.memberCount} · {fmt(e.weeklyXp)} XP</span>
                  </span>
                  {hasSquad && <span className="sq-chevron">›</span>}
                </button>
                {!hasSquad && (
                  <button type="button" className={`sq-small${e.open !== false ? '' : ' sq-small-ghost'}`}
                    disabled={busyId !== null || e.requested} onClick={() => handleJoin(e)}>
                    {busyId === e.id ? '...' : e.requested ? 'Отправлена' : e.open !== false ? 'Вступить' : 'Заявка'}
                  </button>
                )}
              </div>
            ))}
          </div>
        )}
    </>
  );
}

function NoSquadView({ onChanged }) {
  const [mode, setMode] = useState(null); // 'create' | 'join'
  const [value, setValue] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const creating = mode === 'create';
  useTelegramBack(mode !== null, () => open(null));

  function open(next) {
    setMode(next);
    setValue('');
    setError(null);
  }

  async function submit(event) {
    event.preventDefault();
    if (busy) return;
    if (!value.trim()) { setError(creating ? 'Введите название отряда.' : 'Введите код отряда.'); return; }
    setBusy(true); setError(null);
    try {
      await (creating ? createSquad : joinSquad)(value.trim());
      onChanged();
    } catch (e) {
      setError(errorText(e, creating ? 'Не удалось создать отряд.' : 'Не удалось вступить по коду.'));
    } finally { setBusy(false); }
  }

  if (mode) return (
    <div className="sq-screen">
      <form className="sq-card" onSubmit={submit}>
        <b className="sq-form-title">{creating ? 'Новый отряд' : 'Вступить по коду'}</b>
        <input className="sq-input" autoFocus placeholder={creating ? 'Название, до 30 символов' : 'Код приглашения'}
          aria-label={creating ? 'Название отряда' : 'Код приглашения'} autoCapitalize={creating ? 'sentences' : 'characters'}
          value={value} onChange={e => { setValue(e.target.value); setError(null); }} maxLength={creating ? 30 : 20} />
        {error && <div className="sq-error" role="alert">{error}</div>}
        <button type="submit" className="sq-btn sq-btn-gold" disabled={busy}>{busy ? 'Секунду...' : creating ? 'Создать' : 'Вступить'}</button>
        <button type="button" className="sq-btn sq-btn-ghost" disabled={busy} onClick={() => open(null)}>Назад</button>
      </form>
    </div>
  );

  return (
    <div className="sq-screen">
      <Cover tall title="Играй отрядом" note="От 3 человек — цель недели с наградой" />
      <div className="sq-pair">
        <button type="button" className="sq-btn sq-btn-gold" onClick={() => open('create')}>Создать</button>
        <button type="button" className="sq-btn sq-btn-ghost" onClick={() => open('join')}>Войти по коду</button>
      </div>
      <SquadCatalog onChanged={onChanged} />
    </div>
  );
}

function MemberList({ members }) {
  const [opened, setOpened] = useState(null);
  return (
    <div className="sq-list">
      {members.map((m, i) => {
        const Row = m.playerId != null ? 'button' : 'div';
        return (
        <Row key={i} className="sq-item" {...(m.playerId != null ? { type: 'button', onClick: () => setOpened(m) } : {})}>
          <span className="sq-place">{i + 1}</span>
          <Avatar name={m.nickname} />
          <div className="sq-grow">
            <div className="sq-name">{m.nickname}{m.isCaptain ? ' 👑' : ''}</div>
            <div className="sq-muted">{m.levelName}</div>
          </div>
          <span className="sq-xp">{fmt(m.weeklyXp)}<small>XP за неделю</small></span>
        </Row>
        );
      })}
      {opened && <PlayerSheet playerId={opened.playerId} preview={opened} onClose={() => setOpened(null)} />}
    </div>
  );
}

function SquadPublic({ squadId, onBack, onJoined }) {
  const [data, setData] = useState(memory.views[squadId]); // undefined=загрузка, null=не найден
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState(null);
  const [failed, setFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);
  useTelegramBack(true, onBack);

  useEffect(() => {
    let alive = true;
    getSquadView(squadId)
      .then(view => { memory.views[squadId] = view; if (alive) { setData(view); setFailed(false); } })
      // «не найден» говорим только на 404: при сбое сети отряд никуда не делся
      .catch(e => { if (alive) { if (e?.response?.status === 404) setData(null); else setFailed(true); } });
    return () => { alive = false; };
  }, [squadId, attempt]);

  async function handleJoin() {
    setBusy(true); setError(null);
    try {
      if (data.open) { await joinOpenSquad(squadId); onJoined(); return; }
      await requestJoinSquad(squadId);
      forgetLists();
      setData({ ...data, requested: true });
    } catch (e) {
      setError(errorText(e, NO_ANSWER));
    } finally { setBusy(false); }
  }

  return (
    <div className="sq-screen">
      <div className="sq-back sq-back-inner"><BackButton label="К списку" onClick={onBack} /></div>
      {failed && <LoadFailed text="Не удалось загрузить отряд." onRetry={() => { setFailed(false); setAttempt(n => n + 1); }} />}
      {data === undefined ? (failed ? null : <Skeleton count={3} />)
        : data === null ? <p className="sq-empty">Отряд не найден или уже расформирован.</p>
        : (
          <>
            <Cover squadId={data.id} hasFlag={data.hasFlag} title={data.name}
              chips={[`👥 ${data.memberCount}`, data.streakDays > 0 && `🔥 ${days(data.streakDays)}`, `⚡ ${fmt(data.weeklyXp)} XP`]} />
            {data.mine ? <div className="sq-note">Это твой отряд</div>
              : !data.viewerHasSquad ? (
                <button type="button" className="sq-btn sq-btn-gold" disabled={busy || data.requested} onClick={handleJoin}>
                  {busy ? 'Секунду...' : data.requested ? '⏳ Заявка отправлена' : data.open ? 'Вступить в отряд' : 'Подать заявку'}
                </button>
              ) : <div className="sq-note">{data.open ? '🔓 Набор открыт' : '🔒 Вступление по заявке'}</div>}
            {error && <div className="sq-error" role="alert">{error}</div>}
            <div className="sq-head">Лучшие за неделю</div>
            <MemberList members={data.topMembers} />
          </>
        )}
    </div>
  );
}

// Вкладка «Найти»: каталог и поиск для всех; игрок в отряде может смотреть карточки других отрядов (вступить нельзя, пока не покинет свой).
function FindTab({ hasSquad, onChanged }) {
  const [selected, setSelected] = useState(null);
  if (selected) {
    return <SquadPublic squadId={selected} onBack={() => setSelected(null)} onJoined={onChanged} />;
  }
  return <div className="sq-screen"><SquadCatalog onChanged={onChanged} hasSquad={hasSquad} onOpen={setSelected} /></div>;
}

function LeaderboardView({ mySquadId, onJoined }) {
  const [period, setPeriod] = useState('week'); // 'week' | 'overall'
  const [boards, setBoards] = useState(memory.boards);
  const [failedPeriod, setFailedPeriod] = useState(null);
  const [attempt, setAttempt] = useState(0);
  const [selected, setSelected] = useState(null);
  const entries = boards[period];
  const failed = failedPeriod === period;

  useEffect(() => {
    let alive = true;
    const fetcher = period === 'week' ? getSquadLeaderboard : getSquadOverallLeaderboard;
    fetcher()
      .then(list => {
        memory.boards = { ...memory.boards, [period]: list };
        if (alive) { setBoards(prev => ({ ...prev, [period]: list })); setFailedPeriod(null); }
      })
      .catch(() => { if (alive) setFailedPeriod(period); });
    return () => { alive = false; };
  }, [period, attempt]);

  if (selected) {
    return <SquadPublic squadId={selected} onBack={() => setSelected(null)} onJoined={onJoined} />;
  }

  const open = e => { if (e.squadId) setSelected(e.squadId); };
  const mine = e => mySquadId != null && e.squadId === mySquadId;
  // на пьедестале второе место слева, первое по центру
  const podium = entries ? [entries[1], entries[0], entries[2]] : [];

  return (
    <div className="sq-screen">
      <div className="sq-tabs sq-tabs-two">
        <button type="button" className={period === 'week' ? 'active' : ''} onClick={() => setPeriod('week')}>Неделя</button>
        <button type="button" className={period === 'overall' ? 'active' : ''} onClick={() => setPeriod('overall')}>Всё время</button>
      </div>
      {period === 'week' && <div className="sq-note">Топ-отряд недели делит <span className="sq-prize">{TOP_PRIZE_TEXT}</span></div>}

      {failed && <LoadFailed text="Не удалось загрузить рейтинг." onRetry={() => { setFailedPeriod(null); setAttempt(n => n + 1); }} />}
      {!entries ? (failed ? null : <Skeleton count={5} />)
        : entries.length === 0 ? <p className="sq-empty">Рейтинг отрядов пуст.</p>
        : (
          <>
            <div className="sq-podium">
              {podium.map((e, i) => (e ? (
                <button type="button" key={e.rank} className={`sq-step${e.rank === 1 ? ' first' : ''}${mine(e) ? ' mine' : ''}`} onClick={() => open(e)}>
                  <span className="sq-medal">{MEDALS[e.rank - 1]}</span>
                  <Avatar name={e.name} />
                  <span className="sq-name">{e.name}</span>
                  <span className="sq-prize">{fmt(e.xp)}</span>
                </button>
              ) : <span key={`empty-${i}`} />))}
            </div>
            {entries.length > 3 && (
              <div className="sq-list">
                {entries.slice(3).map(e => (
                  <button type="button" key={e.rank} className={`sq-item${mine(e) ? ' mine' : ''}`} onClick={() => open(e)}>
                    <span className="sq-place">{e.rank}</span>
                    <Avatar name={e.name} />
                    <span className="sq-grow">
                      <span className="sq-name">{e.name}{mine(e) ? ' · твой' : ''}</span>
                      <span className="sq-muted">👥 {e.memberCount}</span>
                    </span>
                    <span className="sq-xp">{fmt(e.xp)}<small>XP</small></span>
                  </button>
                ))}
              </div>
            )}
          </>
        )}
    </div>
  );
}

export default function SquadsPage() {
  const [tab, setTab] = useState('squad');
  const [squad, setSquad] = useState(memory.squad); // undefined=loading, null=no squad
  const [error, setError] = useState(null);
  const latest = useRef(0);

  // Обновление в фоне: прежняя карточка остаётся на экране
  function reload() {
    const id = ++latest.current;
    setError(null);
    return getMySquad()
      .then(data => {
        if (id !== latest.current) return;
        memory.squad = data || null;
        setSquad(memory.squad);
      })
      .catch(() => {
        if (id === latest.current) setError(memory.squad === undefined ? 'Не удалось загрузить данные отряда.' : 'Отряд не обновился.');
      });
  }

  // Вступил или создал: прежнее «ты не в отряде» уже неверно, показываем заготовки. Вышел: это известно сразу.
  function changeSquad(next) {
    forgetLists();
    memory.squad = next;
    setSquad(next);
    reload();
  }

  const joined = () => { setTab('squad'); changeSquad(undefined); };

  useEffect(() => { reload(); }, []);

  return (
    <div className="quests-page shop-page sq-page">
      <div className="sq-back"><BackButton label="Назад" /></div>

      <div className="sq-tabs">
        <button type="button" className={tab === 'squad' ? 'active' : ''} onClick={() => setTab('squad')}>Мой отряд</button>
        <button type="button" className={tab === 'find' ? 'active' : ''} onClick={() => setTab('find')}>Найти</button>
        <button type="button" className={tab === 'lb' ? 'active' : ''} onClick={() => setTab('lb')}>Рейтинг</button>
      </div>

      {tab === 'squad' && (
        <>
          {error && <div className="sq-screen"><LoadFailed text={error} onRetry={reload} /></div>}
          {squad === undefined ? (error ? null : <div className="sq-screen"><Skeleton count={4} /></div>)
            : squad ? <SquadCard squad={squad} onChanged={reload} onGone={() => changeSquad(null)} />
            : <NoSquadView onChanged={() => changeSquad(undefined)} />}
        </>
      )}

      {tab === 'find' && <FindTab hasSquad={!!squad} onChanged={joined} />}

      {tab === 'lb' && <LeaderboardView mySquadId={squad?.id} onJoined={joined} />}
    </div>
  );
}
