# WhisperRig

Панель управления сервером `whisperrig-server` и его сервисами: backend на Python 3.14 + FastAPI,
веб-интерфейс React + Vite + TypeScript и Android-приложение Kotlin + Compose (`minSdk 30`,
`compileSdk 37`).

## Структура

- `server/` — FastAPI-приложение, SQLite (WAL, миграции), CLI `whisperrig`, тесты и ruff.
- `web/` — React + TypeScript + Vite, ESLint, сборка в `web/dist`; дизайн-система «Нейроконтур смены»
  (тёмная и светлая тема, самохостинг шрифтов Unbounded / Golos Text / JetBrains Mono в `web/public/fonts`).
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

APK: `android/app/build/outputs/apk/debug/app-debug.apk`.

Экран входа: адрес сервера, логин, пароль и переключатель «Запомнить это устройство»
(по умолчанию включён). Адрес по умолчанию — внешний OpenTunnel
`https://whisperrig.example.com`; его можно изменить на экране входа или при сборке:
`./gradlew :app:assembleDebug -Pwhisperrig.serverUrl=http://127.0.0.1:8787`.
Вход — `POST /api/v1/auth/login` с `client: "android"` и `device_name` из
производителя/модели устройства (до 80 символов). При «Запомнить» токен шифруется
AES-GCM 256 бит ключом Android Keystore (`whisperrig_device_token`) и лежит в
SharedPreferences `whisperrig_auth` только шифртекстом и IV (`token_iv`,
`token_ciphertext`, Base64); без «Запомнить» токен живёт только в памяти до
перезапуска приложения. Адрес сервера и имя пользователя хранятся в
`whisperrig_session` без шифрования; `allowBackup=false`. Выход
(`POST /api/v1/auth/logout`, ошибка сети не мешает локальной очистке), ответ `401` или
закрытие WebSocket кодом `4401`, отзыв устройства или повреждение записи удаляют ключ и
шифртекст и возвращают на вход.

Дашборд берёт первый снимок `GET /api/v1/dashboard` и обновляется по `WS /api/v1/ws`
(`Authorization: Bearer`, `ping` → `pong`, переподключение через 3 с). На экране —
активные задачи смены, метрики сервера (CPU, память, диск, температуры, uptime,
нагрузка), разделы со статусами «Норма/Внимание/Ошибка/Нет данных», проблемы и время
снимка в UTC+7. Есть состояния загрузки, ошибки с «Повторить», баннер ошибки
обновления и офлайн-плашка «Переподключение» с временем последнего снимка (данные не
стираются). Debug-сборка разрешает `http` для локального стенда, release — только
`https` (`usesCleartextTraffic=false` в основном манифесте, `true` в `src/debug`).

Нижняя навигация на телефоне — пять пунктов в порядке «Дашборд», «YouTrack», «OpenCode»,
«Сервер», «Ещё»; разделы без своего пункта, включая «Диспетчер», подсвечивают «Ещё».
В «Ещё» — строки YouTrack, OpenCode, Диспетчер, Джарвис, Docker, Уведомления и
Настройки. На планшете (ширина от 840dp) — боковой рельс со всеми разделами в порядке
Дашборд, YouTrack, OpenCode, Сервер, Docker, Диспетчер, Джарвис, Уведомления, Настройки.
Разделы «Сервер» (метрики, службы с подписью «не активна» у неактивных, логи
`journalctl` с выбором юнита и числа строк, действия с подтверждением и журнал аудита),
«Docker» (контейнеры, логи, действия), «Диспетчер» (активные и последний job с
размерами логов, ошибки, логи запусков, управление службой), «YouTrack» (доски, канбан
с горизонтальной прокруткой и компактным видом, карточка задачи с описанием и
комментариями, смена статуса/исполнителя, создание задачи, «Мои задачи» и поиск),
«OpenCode» (проекты и сессии экземпляра пользователя, создание сессии с агентом и
моделью, чат с потоковым ответом по SSE и переподключением, выбор агента/модели,
вложения из файлов и камеры, запросы разрешений «Разрешить/Отклонить», прерывание
ответа и переключатель «Следить за сессией»), «Джарвис» (состояние службы
`jarvis-voice` с запуском/остановкой/перезапуском через подтверждение, будильник с
тестом, напоминания и таймеры с созданием/правкой/удалением, переключатель «Ходить в
OpenCode», локальные текстовые команды, журнал действий и голосовая команда: микрофон с
записью WAV PCM 16 бит моно 16 кГц до 15 с и запросом `RECORD_AUDIO`, отправка в
`POST /api/v1/jarvis/voice`, озвучивание и повторное прослушивание ответа через
`MediaPlayer`; ошибки разрешения, микрофона, сети и воспроизведения показываются
баннерами) и «Настройки» (устройства с отзывом, категории уведомлений, тихие часы,
выход) работают через общие API `/api/v1/server/*`, `/api/v1/docker/*`,
`/api/v1/dispatcher/*`, `/api/v1/youtrack/*`, `/api/v1/opencode/*`,
`/api/v1/jarvis/*`, `/api/v1/devices` и `/api/v1/settings/notifications`.

Действия в «Сервере», «Docker» и «Диспетчере» идут через двухшаговое подтверждение
(одноразовый `confirmation_id` с TTL, для перезагрузки — слово «ПЕРЕЗАГРУЗИТЬ») и
пишутся в журнал аудита. Смена юнита `journalctl` очищает показанные строки до нажатия
«Показать логи»; ошибка загрузки каталога действий показывает «Повторить». Ошибка
обновления Docker сохраняет прежний список, выбранный контейнер и логи под баннером
ошибки, первичная ошибка показывает «Повторить». В «Настройках» тихие часы сохраняются
только после ответа сервера (с проверкой формата `ЧЧ:ММ` и несовпадения начала и
конца), отзыв текущего устройства завершает сессию и возвращает на экран входа, отзыв
другого устройства отключает его токен.

Уведомления в Android: foreground-сервис (`specialUse`) держит постоянный WebSocket
`/api/v1/ws` с `Authorization: Bearer`, переподключением с экспоненциальной задержкой,
heartbeat и повторной доставкой по `last_event_id` без дублей; события показываются в
каналах по категориям сервера, нажатие открывает нужный раздел (Сервер, Docker,
Диспетчер, YouTrack, OpenCode, Джарвис) или дашборд с выделением раздела.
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
(см. `deploy/config.example.toml`); по умолчанию `kate` → `~/.config/youtrack-token-kate`,
`stepan` → `~/.config/youtrack-token`.

### Пользователи и пароли (CLI на сервере)

```bash
~/.local/share/whisperrig/venv/bin/whisperrig create-user kate
~/.local/share/whisperrig/venv/bin/whisperrig set-password kate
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
  (`[youtrack]` в конфиге: URL и файлы токенов для `kate` и `stepan`): доски и колонки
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
  статусы пользовательских сервисов, ключевые проверки (приложение :5222 через `/actuator/health`,
  Prometheus, Grafana, PostgreSQL, YouTrack, Docker-контейнеры), Docker-контейнеры, бэкапы
  PostgreSQL, YouTrack и WhisperRig (`backups.postgresql`, `.youtrack`, `.whisperrig`; поле
  `backup` — совместимый алиас PostgreSQL) и лимит подписки OpenCode Go (только чтение),
  плитки разделов и список проблем
  (включая упавший последний job диспетчера). Недоступный источник отдаёт `error` и `null`
  вместо выдуманных значений.
- `GET /api/v1/settings/notifications` — категории уведомлений и тихие часы для текущего
  устройства (эффективные значения и источник `device`/`user`/`default`). Категории:
  `opencode_reply` (ответ в отслеживаемой сессии OpenCode), `service` (сервис или
  контейнер перешёл в неактивное/нездоровое состояние; перезапуск короче интервала опроса
  не фиксируется), `dispatcher` (ошибка/сетевой обрыв диспетчера), `agent_job`
  (упавший запуск агента), `backup` (пропущенный бэкап БД: PostgreSQL, YouTrack или
  WhisperRig), `subscription` (порог
  лимита подписки OpenCode Go), `jarvis` (проблемы Джарвиса). У события есть
  `severity`: `critical` у падения и восстановления сервисов/контейнеров и службы
  `youtrack-dispatcher`, `warning` у остальных событий (ошибки и сетевые обрывы
  диспетчера, сбои опроса и источников, `agent_job`, бэкап, подписка, `jarvis`,
  `opencode_reply`). Категории по умолчанию
  включены, тихие часы по умолчанию выключены (интервал 23:00–08:00).
- `PUT /api/v1/settings/notifications` — `{scope: "user"|"device", categories?: {ключ: bool},
  quiet_hours?: {enabled, start: "ЧЧ:ММ", end: "ЧЧ:ММ"}}`; настройки пользователя
  действуют на все его устройства, настройки устройства их переопределяют. Для cookie-сессии
  нужен `X-CSRF-Token`; изменение пишется в аудит событием `notification_settings_changed`.
- `GET /api/v1/notifications?limit=<1..200>` — журнал событий устройства: `id`, `category`,
  `kind` (`alert`/`recovery`), `severity` (`critical`/`warning`), `title`, `body`, `data`, `created_at`, `status`
  (`pending`/`delivered`/`suppressed`), `reason` (`category_disabled`/`quiet_hours`) и
  `delivered`; `last_event_id` — максимальный id доставленного (`delivered`) события
  устройства (курсор для WebSocket), `null` если доставок ещё не было.
- `GET /api/v1/server/actions` — каталог разрешённых действий: юниты `youtrack-dispatcher`,
  `jarvis-voice`, `opencode-server`, `opencode-server-stepan`, `opentunnel-default` (без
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
  действия и до 100 последних логов запусков. Ответ кэшируется на 5 секунд (параллельные
  запросы не запускают `status.py` повторно); `?fresh=true` обходит кэш, а подтверждение
  любого действия через `/api/v1/server/actions/confirm` сбрасывает кэш. Управление
  сервисом — через общие действия `service.start`/`service.stop`/`service.restart` с юнитом
  `youtrack-dispatcher`.
- `GET /api/v1/dispatcher/logs?limit=<1..100>` — отдаёт `{"items": [...], "total": N,
  "limit": K, "error": null}`: до `limit` самых свежих логов из `runs/*.log` (сортировка по
  `mtime`), `total` — сколько всего валидных логов есть (в UI показывается «Показаны
  последние K из N»). Нечитаемый каталог даёт `error` с типом исключения и не маскируется
  под пустой список; предупреждение также попадает в `warnings` статуса.
- `GET /api/v1/dispatcher/log?name=<имя>&lines=<1..1000>` — последние строки лога запуска;
  имя проверяется, path traversal и чужие файлы отклоняются с `log_not_allowed` и записью
  `logs_refused` в аудите.
- `GET /api/v1/ws` — WebSocket обновлений дашборда и уведомлений (аутентификация cookie или
  `Authorization: Bearer <token>`; токен в URL не принимается). Сервер присылает
  `{"type": "dashboard", "data": ...}` с интервалом `dashboard_interval_seconds`, heartbeat
  `{"type": "ping", "ts": ...}` (клиент отвечает `{"type": "pong"}`; можно слать
  `{"type": "ping"}` для ответа `pong`) и закрывает соединение кодом `4408` при отсутствии
  ответа дольше `ws_client_timeout_seconds`; без аутентификации — код `4401`, при
  некорректном `last_event_id` (не ASCII-цифры, длиннее 19 знаков или больше int64) —
  код `4400`.
  Уведомления приходят сообщениями `{"type": "notification", "id": ..., "category": ...,
  "kind": "alert"|"recovery", "severity": "critical"|"warning", "title": ..., "body": ...,
  "data": {...}, "created_at": ...}`.
  Подключение с `?last_event_id=<id>` досылает пропущенные события устройства с большим id
  (курсор — `last_event_id` из журнала или id последнего полученного уведомления);
  `pending`-события с id не больше курсора помечаются `delivered` и не отправляются,
  уже доставленные события и повторы с тем же ключом дедупликации тоже не отправляются.
  Доставка на устройство сериализуется между его одновременными WS-подключениями, поэтому
  одно событие не отправляется дважды.
  Наблюдатель уведомлений с интервалом `notifications_interval_seconds` (по умолчанию 15 с,
  0 — выключен) сравнивает снимки дашборда и шлёт события о падении/восстановлении сервисов и
  контейнеров, ошибках и сетевых обрывах диспетчера (уменьшение и сброс счётчиков обновляют
  сохранённое состояние без recovery-событий), упавших job агента, устаревшем бэкапе,
  пороге лимита OpenCode Go и проблемах Джарвиса. Критичность проставляется при создании
  события: `critical` — падение и восстановление сервиса/контейнера и службы
  `youtrack-dispatcher`; `warning` — ошибки/сбои опроса и источников диспетчера,
  `agent_job` и остальные категории. События `opencode_reply` создаёт
  наблюдатель подписок на сессии OpenCode (см. ниже). Настройки хранятся в SQLite
  (`notification_preferences`, `notification_quiet_hours`), журнал (включая колонку
  `severity`) и доставки — в `notification_events` и `notification_deliveries`;
  автоматической очистки журнала пока нет.
  Тестовый WS-клиент из `server/`: `uv run python -m whisperrig.ws_client --url
  ws://127.0.0.1:8787/api/v1/ws --token-file <файл-с-токеном>` (или `--token`,
  `WHISPERRIG_TOKEN`); опции `--last-event-id`, `--max-messages`, `--timeout`,
  `--reconnect`, отвечает `pong` на `ping`.
- `GET /api/v1/opencode/...` — раздел OpenCode через HTTP API экземпляра пользователя (Basic
  auth `opencode:<пароль из service.json>`): проекты с каноническими путями и порт экземпляра
  (`GET /projects`), сессии проекта с признаком занятости и подписки устройства
  (`GET /sessions?project_id=...`), создание сессии в выбранном проекте с агентом и моделью
  (`POST /sessions`), история сообщений (`GET /sessions/{id}/messages`; у сообщений
  пользователя вложения отдаются метаданными `attachments: [{name, mime, size}]` без
  base64-данных), отправка сообщения с вложениями (`POST /sessions/{id}/prompt`, вложения —
  base64 в JSON, до 5 файлов, 10 МБ на файл и 20 МБ всего; разрешены PNG/JPEG/WebP/GIF,
  PDF, TXT/MD/CSV/JSON; пустой текст допустим только с вложением, нарушения — `422
  validation_error`), прерывание ответа (`POST /sessions/{id}/interrupt`), смена
  агента/модели (`POST /sessions/{id}/settings`), список ожидающих разрешений
  (`GET /sessions/{id}/permissions`) и ответ «Разрешить/Отклонить»
  (`POST /sessions/{id}/permissions/{requestID}/reply`, `decision: allow|reject`; `allow`
  уходит в OpenCode как `once`, неизвестный или обработанный запрос — `404`), списки агентов
  и моделей (`GET /agents`, `GET /models`) и поток событий SSE (`GET /events`, включая
  `permission.asked` и `permission.replied`). Веб-раздел показывает проекты и сессии,
  создаёт сессию, ведёт чат с потоковым ответом, выбором агента/модели, индикацией занятости и
  переключателем «Следить за сессией», прикрепляет файлы и фото, показывает вложения в
  переписке и подтверждает запросы разрешений в чате кнопками «Разрешить» (разово, `once`) и
  «Отклонить» (постоянное `always` в UI не выведено); при обрыве SSE переподключается и
  догружает историю; чужой экземпляр недоступен, пароль не логируется. Стили раздела —
  `web/src/opencode.css` на токенах дизайн-пакета `docs/design/system/`; кнопки
  `.oc-btn--primary` («Новая сессия», «Отправить», «Разрешить») и `.oc-btn--danger`
  («Остановить ответ») набраны тёмным текстом `--oc-accent-ink` / `--oc-error-ink` на
  `--oc-accent` / `--oc-error` (контраст ≥ 4.5:1), в `disabled` у них `opacity: 0.8`
  вместо 0.55 у остальных `.oc-btn`, чтобы надпись оставалась читаемой. Сброс шрифта и
  цвета у `button`, `select`, `textarea` в `.oc-root` задан через `:where(...)` и не
  перебивает цвета модификаторов кнопок.

Авторизация: cookie для веба или `Authorization: Bearer <token>` для Android. Для
cookie-запросов, меняющих состояние (`logout`, `DELETE`, `PUT` настроек и уведомлений,
`POST` действий и подтверждений), обязателен заголовок `X-CSRF-Token` со значением cookie
`whisperrig_csrf`. После `login_max_attempts` неудачных
попыток входа пользователь временно блокируется (`Retry-After`). Ошибки возвращаются в
едином формате `{"error": {"code": "...", "message": "..."}}`.
