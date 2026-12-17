-- Сколько игроков открыли бы вывод EXC по правилу «3 разных квеста от партнёров» (без подписок на каналы). Только чтение.
-- Запуск: cd /root/gamebot && git pull origin main && bash scripts/run-sql.sh scripts/analytics/unlock_partner_quests.sql
SELECT CASE WHEN done >= 3 THEN '3 и больше' ELSE CAST(done AS VARCHAR) END AS done_quests,
       COUNT(*) AS users,
       SUM(coins) AS exc_on_hands
FROM (SELECT u.id, u.coins,
             (SELECT COUNT(DISTINCT qs.quest_id) FROM quest_submissions qs JOIN quests q ON q.id = qs.quest_id
              WHERE qs.user_id = u.id AND qs.status = 'APPROVED' AND q.channel_check_chat_id IS NULL
                AND (q.sponsored = TRUE OR q.external_offer_id IS NOT NULL)) AS done
      FROM app_users u WHERE u.coins > 0) t
GROUP BY CASE WHEN done >= 3 THEN '3 и больше' ELSE CAST(done AS VARCHAR) END
ORDER BY 1;
