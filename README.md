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

OpenCode: экземпляры пользователей задаются в `config.toml` в секции
`[opencode.instances.<username>]` (`service_file` и `port`, см. `deploy/config.example.toml`);
по умолчанию `alice` → `~/.config/opencode/service.json` на `49374`, `bob` →
`~/.config/opencode-bob/service.json` на `49375`. Пароль читается из `service.json`
своего экземпляра и в логи не попадает.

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
- `GET /api/v1/opencode/...` — раздел OpenCode через HTTP API экземпляра пользователя (Basic
  auth `opencode:<пароль из service.json>`): проекты с каноническими путями и порт экземпляра
  (`GET /projects`), сессии проекта с признаком занятости (`GET /sessions?project_id=...`),
  создание сессии в выбранном проекте с агентом и моделью (`POST /sessions`), история
  сообщений (`GET /sessions/{id}/messages`), отправка сообщения с вложениями
  (`POST /sessions/{id}/prompt`, вложения — base64 в JSON, до 5 файлов, 10 МБ на файл и 20 МБ
  всего; разрешены PNG/JPEG/WebP/GIF, PDF, TXT/MD/CSV/JSON), прерывание ответа
  (`POST /sessions/{id}/interrupt`), смена агента/модели (`POST /sessions/{id}/settings`),
  список ожидающих разрешений (`GET /sessions/{id}/permissions`) и ответ «Разрешить/Отклонить»
  (`POST /sessions/{id}/permissions/{requestID}/reply`, `decision: allow|reject`), списки агентов
  и моделей (`GET /agents`, `GET /models`) и поток событий SSE (`GET /events`, включая
  `permission.asked` и `permission.replied`). Веб-раздел показывает проекты и сессии, создаёт
  сессию, ведёт чат с потоковым ответом, выбором агента/модели и индикацией занятости,
  прикрепляет файлы и фото, показывает вложения в переписке и подтверждает запросы разрешений
  в чате; при обрыве SSE переподключается и догружает историю; чужой экземпляр недоступен,
  пароль не логируется.

Авторизация: cookie для веба или `Authorization: Bearer <token>` для Android. Для
cookie-запросов, меняющих состояние (`logout`, `POST`-действия, `DELETE`), обязателен заголовок
`X-CSRF-Token` со значением cookie `whisperrig_csrf`. После `login_max_attempts` неудачных
попыток входа пользователь временно блокируется (`Retry-After`). Ошибки возвращаются в
едином формате `{"error": {"code": "...", "message": "..."}}`.
