#!/bin/bash
# Тестовый бот (пилот разделов в личке, 03.12.2026): отдельный контейнер gamebot-test со своей ПУСТОЙ базой и своим .env.test.
# Основной контейнер gamebot, его база /root/gamebot/data и .env не трогаются.
# Запуск на сервере: cd /root/gamebot && git pull && bash scripts/deploy-test-bot.sh
# Остановить тестовый бот: docker stop gamebot-test
set -e

cd /root/gamebot
ENV_FILE=/root/gamebot/.env.test
DATA_DIR=/root/gamebot-test-data

if [ ! -f "$ENV_FILE" ]; then
  echo "Первый запуск: создаю $ENV_FILE"
  read -r -p "Username тестового бота (без @): " TEST_USERNAME
  read -r -s -p "Токен тестового бота (ввод скрыт): " TEST_TOKEN
  echo
  ADMIN_LINE=$(grep '^APP_ADMIN_IDS=' /root/gamebot/.env || true)
  INITIAL_LINE=$(grep '^INITIAL_ADMIN_ID=' /root/gamebot/.env || true)
  umask 077
  {
    echo "TELEGRAM_BOT_TOKEN=$TEST_TOKEN"
    echo "TELEGRAM_BOT_USERNAME=$TEST_USERNAME"
    [ -n "$ADMIN_LINE" ] && echo "$ADMIN_LINE"
    [ -n "$INITIAL_LINE" ] && echo "$INITIAL_LINE"
    echo "BOT_TOPICS_ALLOWED=true"
    echo "PAYOUT_CHANNEL_USERNAME="
    echo "JWT_SECRET=$(head -c 32 /dev/urandom | od -An -tx1 | tr -d ' \n')"
    echo "JAVA_TOOL_OPTIONS=-Xmx768m -Djava.net.preferIPv4Stack=true -Djava.net.preferIPv6Addresses=false"
  } > "$ENV_FILE"
  echo "Готово. Админы скопированы из основного .env."
fi

mkdir -p "$DATA_DIR"
docker build -t gamebot-test .
docker stop gamebot-test 2>/dev/null || true
docker rm gamebot-test 2>/dev/null || true
docker run -d \
  --name gamebot-test \
  --restart unless-stopped \
  -v "$DATA_DIR":/data \
  --env-file "$ENV_FILE" \
  gamebot-test
sleep 20
docker logs gamebot-test --tail 20
