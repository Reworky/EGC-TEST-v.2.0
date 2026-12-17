-- Расчёт «было и станет» при урезании игровых наград в 7 раз и закрытии обмена EXC без партнёрского квеста. Только чтение.
-- Запуск: cd /root/gamebot && git pull origin main && bash scripts/run-sql.sh scripts/analytics/game_reward_cut7.sql

-- 1. Сколько EXC выдано за игровые квесты за 30 дней (одобренные) и сколько было бы при урезании в 7 раз
SELECT COUNT(*) AS approved_quests,
       COUNT(DISTINCT qs.user_id) AS users,
       COALESCE(SUM(qs.awarded_coins), 0) AS exc_now,
       COALESCE(ROUND(SUM(qs.awarded_coins) / 7), 0) AS exc_after_cut7
FROM quest_submissions qs
JOIN quests q ON q.id = qs.quest_id
WHERE qs.status = 'APPROVED'
  AND qs.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
  AND q.sponsored = FALSE AND q.external_offer_id IS NULL
  AND q.game_name IN ('Brawl Stars', 'Clash Royale', 'Clash of Clans', 'CS2', 'Dota 2', 'PUBG PC', 'PUBG Mobile');

-- 2. Накопленные токены на руках: сколько игроков и EXC, отдельно с партнёрским квестом и без
SELECT has_partner, COUNT(*) AS users, SUM(coins) AS total_exc,
       SUM(CASE WHEN coins >= 5000 THEN 1 ELSE 0 END) AS users_5k_plus,
       SUM(CASE WHEN coins >= 5000 THEN coins ELSE 0 END) AS exc_5k_plus
FROM (SELECT u.id, u.coins,
             CASE WHEN EXISTS (SELECT 1 FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
                               WHERE qs.user_id = u.id AND qs.status = 'APPROVED'
                                 AND (q.sponsored = TRUE OR q.external_offer_id IS NOT NULL))
                  THEN 'есть партнёрский квест' ELSE 'нет партнёрского квеста' END AS has_partner
      FROM app_users u
      WHERE u.coins > 0) t
GROUP BY has_partner;

-- 3. Сколько обменяно EXC на рубли за 30 дней (то, что закрывается без партнёрского квеста)
SELECT COUNT(*) AS operations, COUNT(DISTINCT user_id) AS users, COALESCE(SUM(ABS(amount)), 0) AS exc_converted
FROM exc_transactions
WHERE type = 'CONVERT' AND created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP);
