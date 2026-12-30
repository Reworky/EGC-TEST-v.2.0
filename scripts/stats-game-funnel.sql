-- Где игроки останавливаются в партнёрских играх внутри бота (с 01.12): открыли карточку -> взяли квест -> получили награду. Только чтение.
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/stats-game-funnel.sql

-- 1) Итого по игрокам
SELECT '1 открыли карточку игры' AS step, COUNT(DISTINCT e.telegram_id) AS players
FROM partner_quest_events e JOIN quests q ON q.id = e.quest_id
WHERE e.type = 'SPONSOR_VIEWED' AND q.external_network = 'landing' AND e.created_at >= TIMESTAMP '2026-12-01 00:00:00'
UNION ALL
SELECT '2 взяли квест', COUNT(DISTINCT s.user_id)
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
WHERE q.external_network = 'landing' AND s.created_at >= TIMESTAMP '2026-12-01 00:00:00'
UNION ALL
SELECT '3 получили награду', COUNT(DISTINCT s.user_id)
FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
WHERE q.external_network = 'landing' AND s.status = 'APPROVED' AND s.created_at >= TIMESTAMP '2026-12-01 00:00:00';

-- 2) По играм
SELECT q.game_name, q.active,
  (SELECT COUNT(DISTINCT e.telegram_id) FROM partner_quest_events e
     WHERE e.quest_id = q.id AND e.type = 'SPONSOR_VIEWED' AND e.created_at >= TIMESTAMP '2026-12-01 00:00:00') AS viewed,
  (SELECT COUNT(DISTINCT s.user_id) FROM quest_submissions s
     WHERE s.quest_id = q.id AND s.created_at >= TIMESTAMP '2026-12-01 00:00:00') AS took,
  (SELECT COUNT(DISTINCT s.user_id) FROM quest_submissions s
     WHERE s.quest_id = q.id AND s.status = 'APPROVED' AND s.created_at >= TIMESTAMP '2026-12-01 00:00:00') AS rewarded
FROM quests q WHERE q.external_network = 'landing'
ORDER BY took DESC, viewed DESC;
