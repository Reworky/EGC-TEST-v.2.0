import { useCallback, useEffect, useState } from 'react';
import { peekSaved } from '../utils/savedData';

/** data - сразу сохранённое (или null), fresh - пришёл ответ сервера в этой открытой странице, failed - обновить не удалось. */
export function useSaved(name, load) {
  const [state, setState] = useState(() => ({ data: peekSaved(name), fresh: false, failed: false }));
  const reload = useCallback(() => {
    setState(s => ({ ...s, failed: false }));
    return load()
      .then(data => setState({ data, fresh: true, failed: false }))
      .catch(() => setState(s => ({ ...s, fresh: false, failed: true })));
  }, [load]);
  useEffect(() => { reload(); }, [reload]);
  return { ...state, reload };
}

/** Почему покупка пока выключена: false - цена свежая, true - обновляется, строка - обновить не удалось. */
export const pendingLabel = (...states) => {
  if (states.some(s => s.failed)) return 'Цена не обновилась';
  return states.some(s => !s.fresh);
};
