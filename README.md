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
и состояниями загрузки/ошибки/офлайна, выход. Нижняя навигация на телефоне (Дашборд,
Сервер, Диспетчер, Ещё) и рельс на планшете (ширина от 840dp). Разделы «Сервер»
(метрики, службы, логи `journalctl`, действия с подтверждением и журнал аудита),
«Docker» (контейнеры, логи, действия), «Диспетчер» (активные и последний job, ошибки,
логи запусков, управление службой), «YouTrack» (доски, канбан с горизонтальной
прокруткой и компактным видом, карточка задачи с описанием и комментариями, смена
статуса/исполнителя, создание задачи, «Мои задачи» и поиск) и «Настройки» (устройства
с отзывом, категории уведомлений, тихие часы, выход) работают через общие API
`/api/v1/server/*`, `/api/v1/docker/*`, `/api/v1/dispatcher/*`, `/api/v1/youtrack/*`,
`/api/v1/devices` и `/api/v1/settings/notifications`. Адрес сервера по умолчанию —
внешний OpenTunnel `https://whisperrig.example.com`; его можно
изменить на экране входа или при сборке:
`./gradlew :app:assembleDebug -Pwhisperrig.serverUrl=http://127.0.0.1:8787`.
Debug-сборка разрешает `http` для локального стенда, release — только `https`.

Уведомления в Android: foreground-сервис (`specialUse`) держит постоянный WebSocket
`/api/v1/ws` с `Authorization: Bearer`, переподключением с экспоненциальной задержкой,
heartbeat и повторной доставкой по `last_event_id` без дублей; события показываются в
каналах по категориям сервера, нажатие открывает нужный раздел (Сервер, Docker,
Диспетчер, YouTrack) или дашборд с выделением раздела.
Сервис запускается после входа, при возврате в приложение и после перезагрузки устройства
(если вход сохранён), а действие «Отключить» в постоянном уведомлении выключает
отслеживание. Экран «Уведомления» (иконка колокольчика на дашборде и пункт в «Ещё»)
запрашивает `POST_NOTIFICATIONS` на Android 13+, показывает инструкции по автозапуску и снятию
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

YouTrack: URL и токены пользователей задаются в `config.toml` в секции `[youtrack]`
(см. `deploy/config.example.toml`); по умолчанию `alice` → `~/.config/youtrack-token-alice`,
`bob` → `~/.config/youtrack-token`.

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
- `GET /api/v1/youtrack/...` — раздел YouTrack через REST API с токеном пользователя
  (`[youtrack]` в конфиге: URL и файлы токенов для `alice` и `bob`): доски и колонки
  (`GET /boards`), задачи доски (`GET /boards/{id}/issues`), задача с описанием и
  комментариями (`GET /issues/{id}`), изменение `summary`/`description`/`state`/`assignee_id`
  (`PATCH /issues/{id}`), комментарий (`POST /issues/{id}/comments`), создание задачи в
  проекте из доступных досок (`POST /issues`), «Мои задачи» (`GET /my`), поиск
  (`GET /search?q=...`), пользователи (`GET /users`) и текущая учётная запись (`GET /me`).
  Локальной копии задач нет: источник правды — YouTrack. Веб-раздел показывает список досок,
  канбан с переносом карточек, карточку задачи с комментариями, создание, «Мои задачи» и
  поиск, опрашивая YouTrack каждые 12 секунд; ошибки API показываются без потери введённых
  данных, токены не логируются.
- `GET /api/v1/dashboard` — сводка дашборда: метрики сервера (CPU, load average, частота,
  RAM/swap, диск `/`, температуры k10temp/amdgpu/nvme, сеть `enp2s0`/`wlp3s0`, uptime),
  статусы пользовательских сервисов, ключевые проверки (приложение :5222, Prometheus, Grafana,
  PostgreSQL, YouTrack, Docker-контейнеры), Docker-контейнеры, бэкап PostgreSQL и лимит подписки
  OpenCode Go (только чтение), плитки разделов и список проблем. Недоступный источник отдаёт
  `error` и `null` вместо выдуманных значений.
- `GET /api/v1/settings/notifications` — категории уведомлений и тихие часы для текущего
  устройства (эффективные значения и источник `device`/`user`/`default`). Категории:
  `opencode_reply` (ответ в отслеживаемой сессии OpenCode), `service` (падение/перезапуск
  сервиса или контейнера), `dispatcher` (ошибка/сетевой обрыв диспетчера), `agent_job`
  (упавший запуск агента), `backup` (пропущенный бэкап PostgreSQL), `subscription` (порог
  лимита подписки OpenCode Go), `jarvis` (проблемы Джарвиса). Категории по умолчанию
  включены, тихие часы по умолчанию выключены (интервал 23:00–08:00).
- `PUT /api/v1/settings/notifications` — `{scope: "user"|"device", categories?: {ключ: bool},
  quiet_hours?: {enabled, start: "ЧЧ:ММ", end: "ЧЧ:ММ"}}`; настройки пользователя
  действуют на все его устройства, настройки устройства их переопределяют. Для cookie-сессии
  нужен `X-CSRF-Token`; изменение пишется в аудит событием `notification_settings_changed`.
- `GET /api/v1/notifications?limit=<1..200>` — журнал событий устройства: `id`, `category`,
  `kind` (`alert`/`recovery`), `title`, `body`, `data`, `created_at`, `status`
  (`pending`/`delivered`/`suppressed`), `reason` (`category_disabled`/`quiet_hours`) и
  `delivered`; `last_event_id` — максимальный id события устройства.
- `GET /api/v1/server/actions` — каталог разрешённых действий: юниты `youtrack-dispatcher`,
  `jarvis-voice`, `opencode-server`, `opencode-server-bob`, `opentunnel-default` (без
  `whisperrig`), старт/стоп/рестарт, старт/стоп/рестарт существующих Docker-контейнеров
  (`docker.start`/`docker.stop`/`docker.restart`), уборка мусора по белому списку
  `cleanup.py`, отложенная перезагрузка (слово `ПЕРЕЗАГРУЗИТЬ`), TTL подтверждения.
- `POST /api/v1/server/actions/request` — `{action, unit?, container?}`: проверка белого
  списка (для Docker-действий контейнер должен существовать в `docker ps -a`) и выдача
  одноразового `confirmation_id` с TTL (`action_confirm_ttl_seconds`, по умолчанию 120 с).
  Действие ещё не выполняется; запрос пишется в аудит.
- `POST /api/v1/server/actions/confirm` — `{confirmation_id, word?}`: одноразовое выполнение
  действия (привязано к пользователю; истёкший или чужой идентификатор отклоняется,
  перезагрузка требует слово). Результат и отказы пишутся в `audit_log` с пользователем,
  временем и исходом.
- `GET /api/v1/server/logs?unit=<юнит>&lines=<1..1000>` — последние строки
  `journalctl --user -u <юнит>.service` только для разрешённых юнитов; произвольный юнит
  отклоняется с `unit_not_allowed` и записью в аудит.
- `GET /api/v1/docker/containers` — список контейнеров из `docker ps -a`: имя, образ,
  состояние, статус, health и порты; ошибка Docker возвращается в `error` с пустым списком.
- `GET /api/v1/docker/logs?container=<имя>&lines=<1..1000>` — последние строки
  `docker logs --tail`; имя контейнера проверяется по `docker ps -a`, неизвестный или
  недопустимый контейнер отклоняется с `container_not_allowed` и записью `logs_refused`
  в аудите.
- `GET /api/v1/server/audit?limit=<1..200>` — журнал действий и отказов (по убыванию даты).
  Для cookie-запросов `request`/`confirm` обязателен `X-CSRF-Token` (как для других изменяющих
  запросов).
- `GET /api/v1/dispatcher/status` — статус диспетчера YouTrack: состояние сервиса, время
  последнего и успешного опроса, активные job (задача, роль, агент, пользователь, проект,
  PID, время, лог), последний job, ошибки и сетевые сбои, проекты из `state.json`, последние
  действия и список логов запусков. Управление сервисом — через общие действия
  `service.start`/`service.stop`/`service.restart` с юнитом `youtrack-dispatcher`.
- `GET /api/v1/dispatcher/logs?limit=<1..500>` — список логов запусков из `runs/*.log`.
- `GET /api/v1/dispatcher/log?name=<имя>&lines=<1..1000>` — последние строки лога запуска;
  имя проверяется, path traversal и чужие файлы отклоняются с `log_not_allowed` и записью
  `logs_refused` в аудите.
- `GET /api/v1/ws` — WebSocket обновлений дашборда и уведомлений (аутентификация cookie или
  `Authorization: Bearer <token>`; токен в URL не принимается). Сервер присылает
  `{"type": "dashboard", "data": ...}` с интервалом `dashboard_interval_seconds`, heartbeat
  `{"type": "ping", "ts": ...}` (клиент отвечает `{"type": "pong"}`; можно слать
  `{"type": "ping"}` для ответа `pong`) и закрывает соединение кодом `4408` при отсутствии
  ответа дольше `ws_client_timeout_seconds`; без аутентификации — код `4401`, при
  некорректном `last_event_id` — `4400`.
  Уведомления приходят сообщениями `{"type": "notification", "id": ..., "category": ...,
  "kind": "alert"|"recovery", "title": ..., "body": ..., "data": {...}, "created_at": ...}`.
  Подключение с `?last_event_id=<id>` досылает пропущенные события устройства с большим id;
  уже доставленные события и повторы с тем же ключом дедупликации не отправляются.
  Наблюдатель уведомлений с интервалом `notifications_interval_seconds` (по умолчанию 15 с,
  0 — выключен) сравнивает снимки дашборда и шлёт события о падении/восстановлении сервисов и
  контейнеров, ошибках и сетевых обрывах диспетчера, упавших job агента, устаревшем бэкапе,
  пороге лимита OpenCode Go и проблемах Джарвиса. События `opencode_reply` создаёт
  наблюдатель подписок на сессии OpenCode (см. ниже). Настройки хранятся в SQLite
  (`notification_preferences`, `notification_quiet_hours`), журнал и доставки — в
  `notification_events` и `notification_deliveries`.
- `GET /api/v1/opencode/...` — раздел OpenCode через HTTP API экземпляра пользователя (Basic
  auth `opencode:<пароль из service.json>`): проекты с каноническими путями и порт экземпляра
  (`GET /projects`), сессии проекта с признаком занятости и подписки устройства
  (`GET /sessions?project_id=...`), создание сессии в выбранном проекте с агентом и моделью
  (`POST /sessions`), история сообщений (`GET /sessions/{id}/messages`), отправка сообщения
  (`POST /sessions/{id}/prompt`), прерывание ответа (`POST /sessions/{id}/interrupt`), смена
  агента/модели (`POST /sessions/{id}/settings`), списки агентов и моделей (`GET /agents`,
  `GET /models`) и поток событий SSE (`GET /events`). Веб-раздел показывает проекты и сессии,
  создаёт сессию, ведёт чат с потоковым ответом, выбором агента/модели, индикацией занятости и
  переключателем «Следить за сессией», а при обрыве SSE переподключается и догружает историю;
  чужой экземпляр недоступен, пароль не логируется.
- Подписки на сессии OpenCode (`opencode_reply`): `GET /api/v1/opencode/subscriptions` —
  подписки текущего устройства; `PUT /api/v1/opencode/sessions/{id}/subscription` и
  `DELETE /api/v1/opencode/sessions/{id}/subscription` — подписка/отписка устройства на
  сессию (cookie-запросу нужен `X-CSRF-Token`, изменения пишутся в аудит). Фоновый наблюдатель
  слушает поток событий экземпляра пользователя и по завершении ответа ассистента
  (`session.execution.succeeded`/`failed`/`interrupted`) публикует уведомление только
  подписанным устройствам через `NotificationService`/`DeviceHub` с учётом категории
  `opencode_reply`, тихих часов и дедупликации; сообщения пользователя уведомлений не создают.
- `GET /api/v1/jarvis/status` — состояние службы `jarvis-voice` (systemd) и данные
  управляющего API Джарвиса (`127.0.0.1:8788`, Bearer-токен из файла 600
  `~/.config/jarvis/api_token`): активность, будильник, напоминания и таймеры,
  переключатель «ходить в OpenCode». Пока служба остановлена, ответ содержит
  `available: false` без обращения к API; веб-страница показывает состояние и кнопку запуска,
  а правки недоступны. Запуск, остановка и перезапуск службы — через
  `service.start`/`service.stop`/`service.restart` с юнитом `jarvis-voice`.
- `GET /api/v1/jarvis/reminders`, `POST /api/v1/jarvis/reminders` (создание; `kind`
  `timer`/`reminder`, `due` Unix-секунды, необязательные `text`, `person`, `label`,
  `repeat_sec`, `repeat_label`, `id`), `PUT`/`PATCH /api/v1/jarvis/reminders/{id}`
  (изменение переданных полей), `DELETE /api/v1/jarvis/reminders/{id}` — прокси к
  управляющему API Джарвиса; изменения требуют `X-CSRF-Token` и пишутся в аудит.
- `PUT /api/v1/jarvis/alarm` — `{enabled: bool}`, `POST /api/v1/jarvis/alarm/test` —
  тестовый запуск будильника (4 цикла), `PUT /api/v1/jarvis/settings/opencode` —
  переключатель «ходить в OpenCode». Коды ошибок — `jarvis_*`: `400`/`404`/`409` от API
  Джарвиса, `502` при неверном токене, `503` при недоступности или отсутствии токена, `504`
  при таймауте; токен не логируется и не попадает в ответы.
- `POST /api/v1/jarvis/command` — локальная команда текстом `{text, person?}` (по умолчанию
  `alice` → «Алиса», `bob` → «Борис»); ответ `{handled, answer, person, text, message?}`.
- `POST /api/v1/jarvis/voice` — голосовая команда: `multipart/form-data` с полем `audio`
  (WAV PCM 16 бит, моно или стерео, 8–48 кГц, до 15 с; тело запроса до 8 МБ) и
  необязательным `synthesize` (`true`/`false`, по умолчанию `false`). Пользователь берётся
  из сессии панели (`alice` → «Алиса», `bob` → «Борис»), переключатель «ходить в OpenCode»
  учитывается конвейером Джарвиса. Ответ `{ok, user, person, text, handled, answer, audio,
  message?}`; при `synthesize=true` и непустом ответе `audio` — `{mime: "audio/wav",
  format: "wav", base64}`. Ошибки: `400` (`jarvis_invalid_audio`, `jarvis_invalid_field`,
  `jarvis_invalid_body`, `jarvis_invalid_multipart`), `413 jarvis_payload_too_large`, `415
  jarvis_unsupported_media_type`, `422 jarvis_recognition_failed`, `409 jarvis_busy`, `503
  jarvis_tts_unavailable`/`jarvis_unavailable`, `504 jarvis_timeout`. Для cookie-запросов
  нужен `X-CSRF-Token`; аудио, текст команды и токен не попадают в логи и аудит (в аудит
  пишется событие `jarvis_voice_command` с персоной, `handled`, длиной текста и признаком
  синтеза). Веб-страница «Джарвис» записывает команду через `MediaRecorder`, преобразует в
  WAV PCM 16 бит 16 кГц, показывает распознанный текст и ответ и по переключателю
  «Озвучивать ответ» запрашивает и воспроизводит синтезированный ответ.
- `GET /api/v1/jarvis/audit?limit=<1..200>&kind=all|api|action` — журнал действий
  Джарвиса (изменяющие запросы API и действия голосом), новые сверху. Веб-раздел
  «Джарвис» показывает состояние службы, будильник и напоминания, переключатель OpenCode,
  голосовую и локальную команды и журнал действий.
- Тестовый WS-клиент: `cd server && uv run python -m whisperrig.ws_client --url
  ws://127.0.0.1:8787/api/v1/ws --token-file <файл-с-токеном> [--last-event-id N]
  [--max-messages N] [--reconnect]`. Отвечает на `ping` сообщением `pong`, печатает
  сообщения и запоминает id последнего уведомления для переподключения.

Авторизация: cookie для веба или `Authorization: Bearer <token>` для Android. Для
cookie-запросов, меняющих состояние (`logout`, `DELETE`), обязателен заголовок
`X-CSRF-Token` со значением cookie `whisperrig_csrf`. После `login_max_attempts` неудачных
попыток входа пользователь временно блокируется (`Retry-After`). Ошибки возвращаются в
едином формате `{"error": {"code": "...", "message": "..."}}`.
