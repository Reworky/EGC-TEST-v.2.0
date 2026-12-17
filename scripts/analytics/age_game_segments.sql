-- Разрез аудитории по возрасту и играм (H2). Только чтение, ничего не меняет.
-- Запускать в H2-консоли на копии базы или через /h2-console. Если какая-то колонка
-- не найдена, пришли текст ошибки - поправлю под реальную схему.

-- 1. Сколько игроков указали возраст и как они делятся
SELECT CASE WHEN age IS NULL THEN 'не указан'
            WHEN age < 14 THEN 'до 14'
            WHEN age < 18 THEN '14-17'
            WHEN age < 25 THEN '18-24'
            ELSE '25+' END AS age_group,
       COUNT(*) AS users,
       SUM(CASE WHEN completed_quests > 0 THEN 1 ELSE 0 END) AS took_quest
FROM app_users
GROUP BY 1
ORDER BY 1;

-- 2. По возрасту: активность, выплаченные заявки, покупки за звёзды
SELECT CASE WHEN u.age IS NULL THEN 'не указан'
            WHEN u.age < 14 THEN 'до 14'
            WHEN u.age < 18 THEN '14-17'
            WHEN u.age < 25 THEN '18-24'
            ELSE '25+' END AS age_group,
       COUNT(DISTINCT u.id) AS users,
       SUM(CASE WHEN u.completed_quests > 0 THEN 1 ELSE 0 END) AS took_quest,
       AVG(u.completed_quests) AS avg_quests,
       COALESCE(SUM((SELECT SUM(r.fixed_rub_value) FROM reward_requests r
                     WHERE r.user_id = u.id AND r.status = 'APPROVED')), 0) AS approved_payout_rub,
       COALESCE(SUM((SELECT SUM(s.stars_amount) FROM stars_purchases s
                     WHERE s.telegram_id = u.telegram_id)), 0) AS stars_bought
FROM app_users u
GROUP BY 1
ORDER BY 1;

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
SELECT CASE WHEN u.age IS NULL THEN 'не указан'
            WHEN u.age < 18 THEN 'до 18'
            ELSE '18+' END AS age_group,
       COUNT(DISTINCT qs.user_id) AS users_took,
       SUM(CASE WHEN qs.status = 'APPROVED' THEN 1 ELSE 0 END) AS approved,
       SUM(CASE WHEN qs.status IN ('REJECTED', 'CANCELLED') THEN 1 ELSE 0 END) AS rejected_or_cancelled
FROM quest_submissions qs
JOIN quests q ON q.id = qs.quest_id
JOIN app_users u ON u.id = qs.user_id
WHERE (q.sponsored = TRUE OR q.external_offer_id IS NOT NULL)
  AND qs.status <> 'DRAFT'
GROUP BY 1
ORDER BY 1;

-- 5. Взрослая и детская игровая аудитория (по играм из квестов) против партнёрских квестов
SELECT CASE WHEN q.game_name IN ('CS2', 'Dota 2', 'PUBG', 'PUBG Mobile') THEN 'взрослые игры'
            ELSE 'остальные игры' END AS game_group,
       COUNT(DISTINCT qs.user_id) AS users,
       COUNT(DISTINCT CASE WHEN pq.id IS NOT NULL THEN qs.user_id END) AS users_with_partner_quest
FROM quest_submissions qs
JOIN quests q ON q.id = qs.quest_id
LEFT JOIN quest_submissions pq ON pq.user_id = qs.user_id
     AND pq.status <> 'DRAFT'
     AND pq.quest_id IN (SELECT id FROM quests WHERE sponsored = TRUE OR external_offer_id IS NOT NULL)
WHERE qs.status <> 'DRAFT'
GROUP BY 1;
