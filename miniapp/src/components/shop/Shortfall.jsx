import { useNavigate } from 'react-router-dom';
import { rub } from '../../utils/rub';

/** Не хватает EXC (или рублей, если rubles): сколько накоплено и кнопка - к квестам или к обмену EXC на рубли. */
export default function Shortfall({ balance, cost, rubles = false }) {
  const navigate = useNavigate();
  return (
    <div className="shortfall">
      <div className="shortfall-text">Не хватает <b>{rubles ? rub(cost - balance) : `${(cost - balance).toLocaleString('ru-RU')} EXC`}</b></div>
      <div className="tile-progress"><span style={{ width: `${Math.max(3, Math.round(100 * balance / cost))}%` }} /></div>
      <button type="button" className="quest-btn" onClick={() => navigate(rubles ? '/wallet' : '/quests')}>{rubles ? 'Обменять EXC на рубли' : 'Заработать EXC'}</button>
    </div>
  );
}
