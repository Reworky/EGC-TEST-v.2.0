-- У кого оплаченный ключ нашего VPN. Только читает базу.
-- Запуск на сервере: cd /root/gamebot && git pull && bash scripts/run-sql.sh scripts/check-vpn-paid-keys.sql

-- 1) Ключи VPN-бота: платный план или есть невозвращённая оплата
SELECT a.telegram_id, u.telegram_username, u.nickname, a.plan_type, a.status, a.expires_at,
  CASE WHEN a.expires_at > LOCALTIMESTAMP THEN 'ДЕЙСТВУЕТ' ELSE 'истёк' END AS srok,
  (SELECT COUNT(*) FROM vpn2_payments p WHERE p.telegram_id = a.telegram_id AND p.refunded_at IS NULL) AS oplat
FROM vpn2_accounts a
LEFT JOIN app_users u ON u.telegram_id = a.telegram_id
WHERE UPPER(a.plan_type) = 'PAID'
  OR EXISTS (SELECT 1 FROM vpn2_payments p WHERE p.telegram_id = a.telegram_id AND p.refunded_at IS NULL)
ORDER BY a.expires_at DESC;

-- 2) Все невозвращённые оплаты VPN-бота
SELECT p.created_at, p.telegram_id, u.telegram_username, p.tariff, p.method, p.stars_amount, p.rub_amount, p.exc_spent
FROM vpn2_payments p
LEFT JOIN app_users u ON u.telegram_id = p.telegram_id
WHERE p.refunded_at IS NULL
ORDER BY p.created_at DESC;

-- 3) Старый VPN внутри игрового бота
SELECT a.telegram_id, u.telegram_username, u.nickname, a.plan_type, a.status, a.expires_at,
  CASE WHEN a.expires_at > LOCALTIMESTAMP THEN 'ДЕЙСТВУЕТ' ELSE 'истёк' END AS srok
FROM vpn_accounts a
LEFT JOIN app_users u ON u.telegram_id = a.telegram_id
WHERE UPPER(a.plan_type) = 'PAID'
ORDER BY a.expires_at DESC;
