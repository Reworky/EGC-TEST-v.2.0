import { useNavigate } from 'react-router-dom';

/** Не хватает EXC: сколько накоплено и кнопка перехода к квестам. */
export default function Shortfall({ balance, cost }) {
  const navigate = useNavigate();
  return (
    <div className="shortfall">
      <div className="shortfall-text">Не хватает <b>{(cost - balance).toLocaleString('ru-RU')} EXC</b></div>
      <div className="tile-progress"><span style={{ width: `${Math.max(3, Math.round(100 * balance / cost))}%` }} /></div>
      <button type="button" className="quest-btn" onClick={() => navigate('/quests')}>Заработать EXC</button>
    </div>
  );
}
