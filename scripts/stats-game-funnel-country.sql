-- Воронка партнёрских игр по странам игроков (с 01.12): открыли карточку -> взяли квест -> получили награду. Только чтение.
-- Страна: по номеру телефона, без номера - из анкеты.
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/stats-game-funnel-country.sql
WITH people AS (
  SELECT u.id, u.telegram_id,
    CASE
      WHEN u.phone_number IS NOT NULL AND u.phone_number <> '' THEN
        CASE WHEN REGEXP_LIKE(u.phone_number, '^\+?7[0-589]') THEN 'Россия' ELSE 'другие' END
      WHEN LOWER(TRIM(COALESCE(u.country, ''))) IN ('россия', 'russia', 'рф', 'ru') THEN 'Россия'
      WHEN TRIM(COALESCE(u.country, '')) = '' THEN 'неизвестно'
      ELSE 'другие'
    END AS country
  FROM app_users u
), viewed AS (
  SELECT DISTINCT e.telegram_id FROM partner_quest_events e JOIN quests q ON q.id = e.quest_id
  WHERE e.type = 'SPONSOR_VIEWED' AND q.external_network = 'landing' AND e.created_at >= TIMESTAMP '2026-12-01 00:00:00'
), took AS (
  SELECT DISTINCT s.user_id FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
  WHERE q.external_network = 'landing' AND s.created_at >= TIMESTAMP '2026-12-01 00:00:00'
), rewarded AS (
  SELECT DISTINCT s.user_id FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
  WHERE q.external_network = 'landing' AND s.status = 'APPROVED' AND s.created_at >= TIMESTAMP '2026-12-01 00:00:00'
)
SELECT p.country,
  SUM(CASE WHEN p.telegram_id IN (SELECT telegram_id FROM viewed) THEN 1 ELSE 0 END) AS viewed,
  SUM(CASE WHEN p.id IN (SELECT user_id FROM took) THEN 1 ELSE 0 END) AS took,
  SUM(CASE WHEN p.id IN (SELECT user_id FROM rewarded) THEN 1 ELSE 0 END) AS rewarded
FROM people p GROUP BY p.country ORDER BY took DESC;
