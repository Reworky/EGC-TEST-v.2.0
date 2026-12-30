-- Кто получил лимит на вывод за игровых партнёров (с 22.12, когда награды партнёров стали давать лимит) и какой лимит сейчас. Только чтение.
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/stats-game-partner-limit.sql
-- limit_now_rub - весь текущий лимит игрока (в базе он один: туда входят и банки, VPN, ручные выдачи; выведенное уже вычтено).

-- 1) Итого
WITH games AS (
  SELECT s.user_id AS uid, COUNT(*) AS quests, SUM(s.awarded_coins) AS units, 0 AS steps
  FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
  WHERE q.external_network = 'landing' AND q.external_offer_id <> 'yandexplus'
    AND s.status = 'APPROVED' AND s.updated_at >= TIMESTAMP '2026-12-22 00:00:00'
  GROUP BY s.user_id
  UNION ALL
  SELECT CAST(REGEXP_SUBSTR(setting_key, '[0-9]+$') AS BIGINT), 0, 0, COUNT(*)
  FROM app_settings
  WHERE setting_key LIKE 'gamestage.%' AND setting_key NOT LIKE '%.id.%' AND setting_value >= '2026-12-22'
  GROUP BY CAST(REGEXP_SUBSTR(setting_key, '[0-9]+$') AS BIGINT)
), p AS (
  SELECT uid, SUM(quests) AS quests, SUM(units) AS units, SUM(steps) AS steps FROM games GROUP BY uid
)
SELECT COUNT(*) AS players,
       SUM(CASE WHEN u.withdraw_budget_units > 0 THEN 1 ELSE 0 END) AS with_limit_now,
       SUM(u.withdraw_budget_units) / 100.0 AS limit_now_rub_total
FROM p JOIN app_users u ON u.id = p.uid;

-- 2) По игрокам: game_reward_rub - награда за закрытые игровые квесты, game_steps - оплаченные этапы игр
WITH games AS (
  SELECT s.user_id AS uid, COUNT(*) AS quests, SUM(s.awarded_coins) AS units, 0 AS steps
  FROM quest_submissions s JOIN quests q ON q.id = s.quest_id
  WHERE q.external_network = 'landing' AND q.external_offer_id <> 'yandexplus'
    AND s.status = 'APPROVED' AND s.updated_at >= TIMESTAMP '2026-12-22 00:00:00'
  GROUP BY s.user_id
  UNION ALL
  SELECT CAST(REGEXP_SUBSTR(setting_key, '[0-9]+$') AS BIGINT), 0, 0, COUNT(*)
  FROM app_settings
  WHERE setting_key LIKE 'gamestage.%' AND setting_key NOT LIKE '%.id.%' AND setting_value >= '2026-12-22'
  GROUP BY CAST(REGEXP_SUBSTR(setting_key, '[0-9]+$') AS BIGINT)
), p AS (
  SELECT uid, SUM(quests) AS quests, SUM(units) AS units, SUM(steps) AS steps FROM games GROUP BY uid
)
SELECT u.telegram_id, u.nickname, p.quests AS game_quests, p.steps AS game_steps,
       p.units / 100.0 AS game_reward_rub, u.withdraw_budget_units / 100.0 AS limit_now_rub
FROM p JOIN app_users u ON u.id = p.uid
ORDER BY u.withdraw_budget_units DESC;
