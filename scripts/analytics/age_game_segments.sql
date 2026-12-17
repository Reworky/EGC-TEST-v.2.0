-- Разрез аудитории по возрасту и играм (H2). Только чтение, ничего не меняет.
-- Запуск на сервере: cd /root/gamebot && bash scripts/run-sql.sh scripts/analytics/age_game_segments.sql
-- Если какая-то колонка не найдена, пришли текст ошибки - поправлю под реальную схему.

-- 1. Сколько игроков указали возраст и как они делятся
SELECT age_group, COUNT(*) AS users, SUM(took) AS took_quest
FROM (SELECT CASE WHEN age IS NULL THEN 'не указан'
                  WHEN age < 14 THEN 'до 14'
                  WHEN age < 18 THEN '14-17'
                  WHEN age < 25 THEN '18-24'
                  ELSE '25+' END AS age_group,
             CASE WHEN completed_quests > 0 THEN 1 ELSE 0 END AS took
      FROM app_users) t
GROUP BY age_group
ORDER BY age_group;

-- 2. По возрасту: активность, выплаченные заявки, покупки за звёзды
SELECT age_group, COUNT(*) AS users, SUM(took) AS took_quest, AVG(completed_quests) AS avg_quests,
       SUM(payout_rub) AS approved_payout_rub, SUM(stars) AS stars_bought
FROM (SELECT CASE WHEN u.age IS NULL THEN 'не указан'
                  WHEN u.age < 14 THEN 'до 14'
                  WHEN u.age < 18 THEN '14-17'
                  WHEN u.age < 25 THEN '18-24'
                  ELSE '25+' END AS age_group,
             CASE WHEN u.completed_quests > 0 THEN 1 ELSE 0 END AS took,
             u.completed_quests,
             COALESCE((SELECT SUM(r.fixed_rub_value) FROM reward_requests r
                       WHERE r.user_id = u.id AND r.status = 'APPROVED'), 0) AS payout_rub,
             COALESCE((SELECT SUM(s.stars_amount) FROM stars_purchases s
                       WHERE s.telegram_id = u.telegram_id), 0) AS stars
      FROM app_users u) t
GROUP BY age_group
ORDER BY age_group;

-- 3. По играм: сколько человек брали квесты этой игры, сколько одобрено
SELECT q.game_name,
       COUNT(DISTINCT qs.user_id) AS users_took,
       SUM(CASE WHEN qs.status = 'APPROVED' THEN 1 ELSE 0 END) AS approved,
       COALESCE(SUM(qs.awarded_coins), 0) AS exc_awarded
FROM quest_submissions qs
JOIN quests q ON q.id = qs.quest_id
WHERE qs.status <> 'DRAFT'
GROUP BY q.game_name
ORDER BY users_took DESC;

-- 4. Партнёрские и банковские квесты по возрасту: кто берёт и доходит до конца
SELECT age_group, COUNT(DISTINCT user_id) AS users_took,
       SUM(CASE WHEN status = 'APPROVED' THEN 1 ELSE 0 END) AS approved,
       SUM(CASE WHEN status IN ('REJECTED', 'CANCELLED') THEN 1 ELSE 0 END) AS rejected_or_cancelled
FROM (SELECT qs.user_id, qs.status,
             CASE WHEN u.age IS NULL THEN 'не указан'
                  WHEN u.age < 18 THEN 'до 18'
                  ELSE '18+' END AS age_group
      FROM quest_submissions qs
      JOIN quests q ON q.id = qs.quest_id
      JOIN app_users u ON u.id = qs.user_id
      WHERE (q.sponsored = TRUE OR q.external_offer_id IS NOT NULL)
        AND qs.status <> 'DRAFT') t
GROUP BY age_group
ORDER BY age_group;

-- 5. «Взрослые» игры против остальных: какая доля берёт партнёрские квесты
SELECT game_group, COUNT(DISTINCT user_id) AS users,
       COUNT(DISTINCT CASE WHEN has_partner = 1 THEN user_id END) AS users_with_partner_quest
FROM (SELECT qs.user_id,
             CASE WHEN q.game_name IN ('CS2', 'Dota 2', 'PUBG', 'PUBG Mobile') THEN 'взрослые игры'
                  ELSE 'остальные игры' END AS game_group,
             CASE WHEN EXISTS (SELECT 1 FROM quest_submissions pq
                               JOIN quests pqq ON pqq.id = pq.quest_id
                               WHERE pq.user_id = qs.user_id AND pq.status <> 'DRAFT'
                                 AND (pqq.sponsored = TRUE OR pqq.external_offer_id IS NOT NULL))
                  THEN 1 ELSE 0 END AS has_partner
      FROM quest_submissions qs
      JOIN quests q ON q.id = qs.quest_id
      WHERE qs.status <> 'DRAFT') t
GROUP BY game_group;
