import { useCallback, useEffect, useRef, useState } from 'react';
import { peekSaved, save } from '../utils/savedData';

const initial = name => ({ name, data: name ? peekSaved(name) : null, fresh: false, failed: false });

/**
 * data - сразу сохранённое (или null), fresh - пришёл ответ сервера в этой открытой странице, failed - обновить не удалось.
 * name может меняться (например, список квестов другой игры): запоздавший ответ прошлого имени отбрасывается.
 * enabled = false - пока не запрашиваем (вкладка не открыта). load должен быть стабильной функцией.
 */
export function useSaved(name, load, enabled = true) {
  const [state, setState] = useState(() => initial(name));
  const current = state.name === name ? state : initial(name);
  const latest = useRef(0);

  const reload = useCallback(() => {
    const id = ++latest.current;
    const base = s => (s.name === name ? s : initial(name));
    setState(s => ({ ...base(s), failed: false }));
    return load()
      .then(data => {
        if (id !== latest.current) return;
        save(name, data);
        setState({ name, data, fresh: true, failed: false });
      })
      .catch(() => { if (id === latest.current) setState(s => ({ ...base(s), fresh: false, failed: true })); });
  }, [name, load]);

  useEffect(() => { if (enabled && name) reload(); }, [enabled, name, reload]);
  return { ...current, reload };
}

/** Почему покупка пока выключена: false - цена свежая, true - обновляется, строка - обновить не удалось. */
export const pendingLabel = (...states) => {
  if (states.some(s => s.failed)) return 'Цена не обновилась';
  return states.some(s => !s.fresh);
};
