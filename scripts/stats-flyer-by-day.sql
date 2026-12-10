-- Flyer: что мы записали по дням (сверка со статистикой «Продажа трафика» в кабинете Flyer, 10.12.2026).
-- price_rub - цена задания по данным Flyer API, reward_units / 100 - сколько выплачено игрокам в рублях.
SELECT CAST(created_at AS DATE) AS day_,
       COUNT(*)                 AS tasks,
       COUNT(DISTINCT telegram_id) AS players,
       ROUND(SUM(price_rub), 2) AS flyer_price_rub,
       ROUND(SUM(reward_units) / 100.0, 2) AS paid_to_players_rub,
       SUM(reward_exc)          AS paid_exc
FROM flyer_task_rewards
GROUP BY CAST(created_at AS DATE)
ORDER BY day_;
-- Прогресс сплошной проверки: сколько игроков уже опрошено в текущем круге (после конца круга счётчик начинается заново; 100 игроков за 10 минут).
SELECT (SELECT COUNT(*) FROM app_users WHERE blocked = FALSE AND id <= CAST(s.setting_value AS BIGINT)) AS checked_players,
       (SELECT COUNT(*) FROM app_users WHERE blocked = FALSE) AS all_players
FROM app_settings s
WHERE s.setting_key = 'flyer.scan.cursor';
