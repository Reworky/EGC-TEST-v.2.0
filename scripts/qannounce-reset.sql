-- Вернуть отменённую рассылку о новых квестах: снимаем отметки «skipped» и «proposed» (черновик предлагали, но он потерян), ближайшая проверка (раз в 5 минут) заново пришлёт карточку админам. Отметки «sent» не трогаем.
DELETE FROM app_settings WHERE setting_key LIKE 'qannounce.q.%' AND setting_value IN ('skipped', 'proposed');
DELETE FROM app_settings WHERE setting_key LIKE 'qannounce.pending.%';
SELECT setting_key, setting_value FROM app_settings WHERE setting_key LIKE 'qannounce.%';
