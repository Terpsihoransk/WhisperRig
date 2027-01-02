# WhisperRig

Панель управления сервером и агентской системой OpenCode: веб-интерфейс, Android-приложение
и REST API поверх systemd, Docker, YouTrack, OpenCode, Jarvis и мини-CRM заявок «Лиды».

**Версия**: 0.1.0

![Экран «Агенты»](docs/screenshots/agents.jpg)

## О проекте

**WhisperRig** собирает в одном окне состояние сервера, служб, контейнеров, задач YouTrack,
сессий OpenCode, диспетчера и агентов. Каждый пользователь видит свой экземпляр OpenCode и
свои доски YouTrack; сервер, Docker, диспетчер и Джарвис — общие. Действия с сервисами и
контейнерами идут только по белому списку, с подтверждением и записью в журнал аудита.

- **Backend** (`server/`) — Python 3.14 + FastAPI, SQLite (WAL, миграции), WebSocket, CLI `whisperrig`.
- **Web** (`web/`) — React 19 + TypeScript + Vite, дизайн-система «Нейроконтур смены» со светлой и тёмной темой.
- **Android** (`android/`) — Kotlin + Jetpack Compose, `minSdk 30`, `compileSdk 37`.
- **Deploy** (`deploy/`) — user-юнит systemd, `install.sh`, пример конфига, OpenTunnel.

## Возможности

| Раздел | Что умеет |
|--------|-----------|
| Дашборд | Метрики сервера, статусы служб и контейнеров, смена диспетчера, активные сессии OpenCode, проблемы, лимиты подписки OpenCode Go по всем настроенным аккаунтам (5 часов, неделя, месяц) |
| Сервер | CPU, память, диск, температуры, сеть, uptime; службы systemd, `journalctl`, действия с подтверждением, аудит |
| ПК | Тестовый ПК по SSH: метрики и температуры, GPU, сеть, контейнеры Docker, стенды, службы и Conky PC Widget; перезагрузка и выключение ПК с подтверждением |
| Docker | Контейнеры, состояние и health, порты, логи, запуск/остановка/перезапуск |
| Диспетчер | Активные и последние 6 job, ошибки и сетевые сбои (6 последних событий), логи запусков, управление службой |
| YouTrack | Доски и канбан, карточка задачи, смена статуса и исполнителя, комментарии, создание, «Мои задачи», поиск |
| OpenCode | Проекты и сессии, чат с потоковым ответом (SSE), выбор агента и модели, вложения, запросы разрешений, «Следить за сессией» |
| Агенты | Карта «Два контура, один диспетчер», роли, скиллы, права, промпты и `SKILL.md`; только чтение |
| Лиды | Заявки с лендинга `studio.chernyshova.tech` (только пользователь `kate`): канбан и список, фильтры, период, поиск по подстроке/префиксу, карточка в Drawer, смена статуса, заметки, история, полное удаление с подтверждением, повтор отправки карточки в Telegram |
| Проекты | «Следы мышления»: ветви задач, цветки запусков по шагам, токены, переходы к логу, сессии и задаче |
| Джарвис | Служба `jarvis-voice`, состояние единого воркера (посты, комментарии, напоминания, мониторинг), будильник, напоминания и таймеры, локальные и голосовые команды, журнал действий, соцсети (черновики, одобрение, правки, три колонки: «Хочет опубликовать», «Одобрено», «Опубликовано»; VK, X; Reddit на паузе) |
| Уведомления | WebSocket-события о сервере, Docker, диспетчере, агентах, бэкапах, подписке и Джарвисе; категории, тихие часы, foreground-сервис в Android |
| Вызовы | Голосовые вызовы Катя↔Стёпа через Джарвиса: только голосовая команда, выбора адресата в UI нет; фраза на колонке и телефоне адресата, «Иду»/«Сбросить», TTL 90 с (`call_ttl_seconds`) |

## Архитектура

```mermaid
graph TD
    Web[Web<br/>React + TypeScript] -->|REST + WebSocket| Backend[Backend<br/>Python 3.14 + FastAPI]
    Android[Android<br/>Kotlin + Compose] -->|REST + WebSocket| Backend
    Backend --> SQLite[(SQLite)]
    Backend --> Systemd[systemd / journalctl]
    Backend --> Docker[Docker]
    Backend --> Host[/proc, /sys/]
    Backend --> YouTrack[YouTrack REST API]
    Backend --> OpenCode[OpenCode HTTP / SSE]
    Backend --> Jarvis[Jarvis control API]
    Backend --> LeadsAdmin[leads-api admin<br/>127.0.0.1:18084]
    LeadsAdmin --> PG[(PostgreSQL kate_work)]
```

## Структура репозитория

```text
WhisperRig/
├── server/                 # Python 3.14 + FastAPI
│   ├── src/whisperrig/     # API, авторизация, дашборд, агенты, проекты, Jarvis
│   └── tests/              # pytest
├── web/                    # React 19 + TypeScript + Vite
│   ├── src/                # экраны, стили, дизайн-система
│   ├── public/             # шрифты и иконки
│   └── tests/              # node --test
├── android/                # Kotlin + Jetpack Compose
├── deploy/                 # whisperrig.service, install.sh, config.example.toml, OPENTUNNEL.md
├── docs/                   # API, экраны, скриншоты
├── .github/                # CI и dependabot
└── LICENSE
```

## Запуск

### Backend

Нужны Python 3.14 и `uv`. Конфиг по умолчанию — `~/.config/whisperrig/config.toml`
(пример — `deploy/config.example.toml`).

```bash
cd server
uv sync
uv run whisperrig serve
```

### Web

Нужен Node 24. Vite слушает `127.0.0.1:5180` и проксирует `/api` на backend `127.0.0.1:8787`.

```bash
cd web
npm ci
npm run dev
```

### Android

Нужны JDK 17+ и Android SDK с `platforms/android-37.*`:

```bash
cd android
JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 \
ANDROID_HOME=$HOME/Android/Sdk \
bash ./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`. Адрес сервера можно переопределить
при сборке: `-Pwhisperrig.serverUrl=http://127.0.0.1:8787`. Debug-сборка разрешает
`http://` для локального стенда, release — только `https://`: адрес с `http://`
отклоняется на экране входа до сетевого запроса
(`usesCleartextTraffic=false` в основном манифесте, `true` только в `src/debug`).

### Проверки

```bash
# Backend
cd server && uv run ruff check . && uv run ruff format --check . && uv run pytest

# Web
cd web && npm test && npm run lint && npm run build
```

CI (`.github/workflows/ci.yml`) запускает эти проверки на каждый pull request и push в `main`.

### Установка на сервер

```bash
bash deploy/install.sh
systemctl --user status whisperrig.service
journalctl --user -u whisperrig.service -f
```

Сервис слушает `127.0.0.1:8787`, раздаёт собранный веб и публикуется через OpenTunnel
([deploy/OPENTUNNEL.md](deploy/OPENTUNNEL.md)). Скрипт идемпотентно создаёт
`~/.config/whisperrig/config.toml` (права 600), собирает веб, ставит окружение по
`server/uv.lock` и перезапускает службу. Данные — `~/.local/share/whisperrig/whisperrig.db`;
пароли хранятся как Argon2-хеши, токены — как SHA-256-хеши.

```bash
~/.local/share/whisperrig/venv/bin/whisperrig create-user <логин>
~/.local/share/whisperrig/venv/bin/whisperrig set-password <логин>
```

Подробнее — в [docs/deployment.md](docs/deployment.md).

## Технологии

| Компонент | Версия / примечание |
|-----------|---------------------|
| Python | 3.14 |
| FastAPI / uvicorn | 0.168 / 0.58 |
| SQLite | WAL, встроенные миграции, `sqlite3` |
| httpx | 0.29 |
| Argon2 | argon2-cffi 25.1 |
| Node.js | 24 |
| React / TypeScript | 19.3 / 6.0 |
| Vite | 8.4 |
| Kotlin / Jetpack Compose | `minSdk 30`, `compileSdk 37` |

## API

Полное описание эндпоинтов, WebSocket и форматов ответов — в [docs/api.md](docs/api.md).

| Группа | Эндпоинты |
|--------|-----------|
| Здоровье и авторизация | `GET /api/v1/health`, `/api/v1/auth/*`, `/api/v1/me`, `/api/v1/devices` |
| Дашборд | `GET /api/v1/dashboard`, `WS /api/v1/ws` |
| Сервер | `/api/v1/server/actions`, `/api/v1/server/logs`, `/api/v1/server/audit` |
| ПК | `GET /api/v1/pc/overview` |
| Docker | `/api/v1/docker/containers`, `/api/v1/docker/logs` |
| Диспетчер | `/api/v1/dispatcher/status`, `/api/v1/dispatcher/logs`, `/api/v1/dispatcher/log`, `POST /api/v1/dispatcher/projects/activity` |
| Агенты | `/api/v1/agents/overview`, `/api/v1/agents/{environment}/agents/{name}`, `/api/v1/agents/{environment}/skills/{name}` |
| Проекты | `/api/v1/projects` (API для клиентов), `/api/v1/projects/{project}`, `/api/v1/projects/{project}/summary` |
| YouTrack | `/api/v1/youtrack/...` |
| OpenCode | `/api/v1/opencode/...` |
| Джарвис | `/api/v1/jarvis/...` |
| Лиды | `/api/v1/leads`, `/api/v1/leads/board`, `/api/v1/leads/{id}`, `/api/v1/leads/{id}/notes/...`, `/api/v1/leads/{id}/telegram-sync` |
| Уведомления | `/api/v1/settings/notifications`, `/api/v1/notifications` |
| Вызовы | `/api/v1/internal/calls` (loopback + токен Джарвиса), `/api/v1/calls/{id}/audio.wav`, `/api/v1/calls/{id}/ack` |

Сервер ограничивает [срок сессий и попытки входа](docs/api.md). При сетевой ошибке выхода
повторите попытку. Установщик закрывает доступ других пользователей к каталогу данных
(0700) и SQLite (0600). Сервер хранит до 10 000 последних отказов входа и до 5 000
уведомлений на пользователя. Старые записи удаляются при добавлении новых.

Авторизация: cookie для веба или `Authorization: Bearer <token>` для Android; для изменяющих
cookie-запросов нужен `X-CSRF-Token`. Ошибки возвращаются в формате
`{"error": {"code": "...", "message": "..."}}`.

## Разработка

Ветки — от `main` с ID задачи в имени (`WR-12-...`), коммиты — Conventional Commits на
английском. Изменения попадают в `main` только через pull request с зелёными проверками
`server` и `web`.

## Документация

| Документ | Описание |
|----------|----------|
| [`docs/api.md`](docs/api.md) | REST API, WebSocket, уведомления, авторизация |
| [`docs/screens.md`](docs/screens.md) | Экраны веб- и Android-приложения |
| [`docs/deployment.md`](docs/deployment.md) | Установка, конфигурация и эксплуатация |
| [`deploy/OPENTUNNEL.md`](deploy/OPENTUNNEL.md) | Публикация через OpenTunnel |
| [`deploy/config.example.toml`](deploy/config.example.toml) | Пример конфигурации |

## Лицензия

MIT, текст — в [LICENSE](LICENSE).
