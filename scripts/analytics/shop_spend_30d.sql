-- Куда уходят EXC в магазине за 30 дней (заявки, не отклонённые и не отменённые). Только чтение.
-- Запуск: cd /root/gamebot && git pull origin main && bash scripts/run-sql.sh scripts/analytics/shop_spend_30d.sql

-- 1. По категориям товаров: сколько заявок, игроков и EXC списано
SELECT COALESCE(i.category, 'без категории') AS category,
       COUNT(*) AS requests,
       COUNT(DISTINCT r.user_id) AS users,
       COALESCE(SUM(COALESCE(r.paid_price_coins, i.price_coins)), 0) AS exc_spent,
       SUM(CASE WHEN r.status = 'APPROVED' THEN 1 ELSE 0 END) AS approved
FROM reward_requests r
JOIN reward_items i ON i.id = r.reward_item_id
WHERE r.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
  AND r.status NOT IN ('REJECTED', 'CANCELLED')
GROUP BY COALESCE(i.category, 'без категории')
ORDER BY exc_spent DESC;

-- 2. Самые затратные товары
SELECT i.title,
       COUNT(*) AS requests,
       COALESCE(SUM(COALESCE(r.paid_price_coins, i.price_coins)), 0) AS exc_spent
FROM reward_requests r
JOIN reward_items i ON i.id = r.reward_item_id
WHERE r.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
  AND r.status NOT IN ('REJECTED', 'CANCELLED')
GROUP BY i.title
ORDER BY exc_spent DESC
LIMIT 15;

-- 3. Заявки на выплату рублями и звёздами за 30 дней (по статусам)
SELECT r.status, COUNT(*) AS requests, COALESCE(SUM(r.fixed_rub_value), 0) AS rub_fixed
FROM reward_requests r
WHERE r.created_at >= DATEADD('DAY', -30, CURRENT_TIMESTAMP)
  AND r.fixed_rub_value IS NOT NULL
GROUP BY r.status
ORDER BY r.status;
