-- Вернуть отменённую («❌ Не отправлять») рассылку о новых квестах: снимаем отметки «skipped», ближайшая проверка (раз в 5 минут) заново пришлёт карточку админам.
DELETE FROM app_settings WHERE setting_key LIKE 'qannounce.q.%' AND setting_value = 'skipped';
DELETE FROM app_settings WHERE setting_key LIKE 'qannounce.pending.%';
SELECT setting_key, setting_value FROM app_settings WHERE setting_key LIKE 'qannounce.%';
