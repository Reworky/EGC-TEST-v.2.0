-- Активные партнёрские офферы (внешние сети), по которым можно делать задания на биржах: сеть, оффер, награда игроку, сколько одобрено за 30 дней. Только чтение.
-- Запуск: cd /root/gamebot && git pull origin main && bash scripts/run-sql.sh scripts/analytics/partner_offers_for_taskpay.sql
SELECT q.id, q.title, q.game_name, q.external_network, q.external_offer_id, q.reward_coins,
       (SELECT COUNT(*) FROM quest_submissions s WHERE s.quest_id = q.id AND s.status = 'APPROVED'
          AND s.updated_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)) AS approved_30d,
       (SELECT COUNT(*) FROM quest_submissions s WHERE s.quest_id = q.id
          AND s.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)) AS taken_30d
FROM quests q
WHERE q.active = TRUE AND q.external_offer_id IS NOT NULL
ORDER BY approved_30d DESC;
