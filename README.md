# WhisperRig

Панель управления сервером `whisperrig-server` и его сервисами: backend на Python 3.14 + FastAPI,
веб-интерфейс React + Vite + TypeScript и Android-приложение Kotlin + Compose (`minSdk 30`,
`compileSdk 37`).

## Структура

- `server/` — FastAPI-приложение, SQLite (WAL, миграции), CLI `whisperrig`, тесты и ruff.
- `web/` — React + TypeScript + Vite, ESLint, сборка в `web/dist`.
- `android/` — Gradle-проект Kotlin + Jetpack Compose.
- `deploy/` — `whisperrig.service`, пример конфига, `install.sh`, инструкция OpenTunnel.

## Разработка и проверки

Backend (Python 3.14, `uv`):

```bash
cd server
uv sync
uv run ruff check .
uv run ruff format --check .
uv run pytest
```

Web (Node 24):

```bash
cd web
npm ci
npm run lint
npm run build
```

Android (JDK 17+, Android SDK с `platforms/android-37.*`):

```bash
cd android
JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 \
ANDROID_HOME=/home/user/Android/Sdk \
bash ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`. Приложение: вход по
логину/паролю (`client: android`, токен устройства в Android Keystore — AES-GCM, ключ
в Keystore), дашборд по `GET /api/v1/dashboard` и `WS /api/v1/ws` с переподключением
и состояниями загрузки/ошибки/офлайна, выход. Адрес сервера по умолчанию —
внешний OpenTunnel `https://whisperrig.example.com`; его можно
изменить на экране входа или при сборке:
`./gradlew :app:assembleDebug -Pwhisperrig.serverUrl=http://127.0.0.1:8787`.
Debug-сборка разрешает `http` для локального стенда, release — только `https`.

Уведомления в Android: foreground-сервис (`specialUse`) держит постоянный WebSocket
`/api/v1/ws` с `Authorization: Bearer`, переподключением с экспоненциальной задержкой,
heartbeat и повторной доставкой по `last_event_id` без дублей; события показываются в
каналах по категориям сервера, нажатие открывает дашборд с выделением нужного раздела.
Сервис запускается после входа, при возврате в приложение и после перезагрузки устройства
(если вход сохранён), а действие «Отключить» в постоянном уведомлении выключает
отслеживание. Экран «Уведомления» (иконка колокольчика на дашборде) запрашивает
`POST_NOTIFICATIONS` на Android 13+, показывает инструкции по автозапуску и снятию
ограничений батареи для MIUI/HarmonyOS/Lenovo и отправляет тестовое уведомление.

## Установка и эксплуатация

Сервис работает как пользовательский юнит `whisperrig.service` (systemd --user, enabled,
`Restart=always`) на `127.0.0.1:8787`, раздаёт собранный веб и публикуется через OpenTunnel
(см. `deploy/OPENTUNNEL.md`).

```bash
bash deploy/install.sh
systemctl --user status whisperrig.service
journalctl --user -u whisperrig.service -f
```

Скрипт идемпотентно создаёт `~/.config/whisperrig/config.toml` (права 600), собирает веб в
`~/.local/share/whisperrig/web`, ставит окружение по `server/uv.lock` в
`~/.local/share/whisperrig/venv`, перезапускает сервис и регистрирует маршрут OpenTunnel.

Данные: `~/.local/share/whisperrig/whisperrig.db` (пользователи, устройства/сессии, аудит,
настройки уведомлений, подписки на сессии). Пароли хранятся как Argon2-хеши, токены устройств
и CSRF — как SHA-256-хеши; в логах и аудите секретов нет.

### Пользователи и пароли (CLI на сервере)

```bash
~/.local/share/whisperrig/venv/bin/whisperrig create-user alice
~/.local/share/whisperrig/venv/bin/whisperrig set-password alice
```

Пароль запрашивается без эха. Для автоматизации есть `--password-stdin` (пароль читается
одной строкой из stdin и не попадает в аргументы процесса). Смена пароля отзывает все
активные устройства пользователя.

## API

- `GET /api/v1/health` — проверка сервиса (без авторизации).
- `POST /api/v1/auth/login` — `{username, password, client?: "web"|"android", device_name?}`.
  Для `web` выставляет httpOnly-cookie `whisperrig_session` и читаемую `whisperrig_csrf`;
  для `android` возвращает одноразово `token` устройства.
- `POST /api/v1/auth/logout` — выход и отзыв текущей сессии/устройства.
- `GET /api/v1/me` — текущий пользователь и устройство.
- `GET /api/v1/devices` — активные устройства пользователя.
- `DELETE /api/v1/devices/{id}` — отзыв устройства.
- `GET /api/v1/dashboard` — сводка дашборда: метрики сервера (CPU, load average, частота,
  RAM/swap, диск `/`, температуры k10temp/amdgpu/nvme, сеть `enp2s0`/`wlp3s0`, uptime),
  статусы пользовательских сервисов, ключевые проверки (приложение :5222, Prometheus, Grafana,
  PostgreSQL, YouTrack, Docker-контейнеры), Docker-контейнеры, бэкап PostgreSQL и лимит подписки
  OpenCode Go (только чтение), плитки разделов и список проблем. Недоступный источник отдаёт
  `error` и `null` вместо выдуманных значений.
- `GET /api/v1/ws` — WebSocket обновлений дашборда (аутентификация cookie или
  `Authorization: Bearer <token>`; токен в URL не принимается). Сервер присылает
  `{"type": "dashboard", "data": ...}` с интервалом `dashboard_interval_seconds`, heartbeat
  `{"type": "ping", "ts": ...}` (клиент отвечает `{"type": "pong"}`; можно слать
  `{"type": "ping"}` для ответа `pong`) и закрывает соединение кодом `4408` при отсутствии
  ответа дольше `ws_client_timeout_seconds`; без аутентификации — код `4401`.

Авторизация: cookie для веба или `Authorization: Bearer <token>` для Android. Для
cookie-запросов, меняющих состояние (`logout`, `DELETE`), обязателен заголовок
`X-CSRF-Token` со значением cookie `whisperrig_csrf`. После `login_max_attempts` неудачных
попыток входа пользователь временно блокируется (`Retry-After`). Ошибки возвращаются в
едином формате `{"error": {"code": "...", "message": "..."}}`.
