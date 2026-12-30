-- Сколько квестов CS2 в день выполняют игроки за последние 14 дней и сколько на этом зарабатывают. Только чтение.
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/stats-cs2-farm.sql
-- Рубли = EXC / 100. День считается по дате одобрения.

-- 1) Итого: сколько игроков, сколько квестов на игрока в его активный день, средняя награда за квест
WITH d AS (
  SELECT s.user_id AS uid, CAST(s.updated_at AS DATE) AS dt, COUNT(*) AS quests, SUM(s.awarded_coins) AS coins
  FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
  WHERE q.game_name = 'CS2' AND s.status = 'APPROVED' AND s.updated_at >= DATEADD('DAY', -14, CURRENT_DATE)
  GROUP BY s.user_id, CAST(s.updated_at AS DATE)
)
SELECT COUNT(DISTINCT uid) AS players,
       SUM(quests) AS quests_total,
       ROUND(AVG(CAST(quests AS DOUBLE)), 1) AS quests_per_active_day_avg,
       MAX(quests) AS quests_per_day_max,
       ROUND(SUM(coins) / 100.0 / NULLIF(SUM(quests), 0), 2) AS rub_per_quest
FROM d;

-- 2) Топ-15 игроков
WITH d AS (
  SELECT s.user_id AS uid, CAST(s.updated_at AS DATE) AS dt, COUNT(*) AS quests, SUM(s.awarded_coins) AS coins
  FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
  WHERE q.game_name = 'CS2' AND s.status = 'APPROVED' AND s.updated_at >= DATEADD('DAY', -14, CURRENT_DATE)
  GROUP BY s.user_id, CAST(s.updated_at AS DATE)
)
SELECT u.telegram_id, u.nickname,
       COUNT(*) AS active_days,
       SUM(d.quests) AS quests,
       ROUND(AVG(CAST(d.quests AS DOUBLE)), 1) AS per_day_avg,
       MAX(d.quests) AS per_day_max,
       SUM(d.coins) / 100.0 AS rub_14_days
FROM d JOIN app_users u ON u.id = d.uid
GROUP BY u.telegram_id, u.nickname
ORDER BY quests DESC
LIMIT 15;
