# API WhisperRig

REST API и WebSocket backend-а: авторизация, разделы панели, уведомления и формат ошибок.

## Авторизация

Cookie для веба или `Authorization: Bearer <token>` для Android. Для
cookie-запросов, меняющих состояние (`logout`, `DELETE`, `PUT` настроек и уведомлений,
`POST` действий и подтверждений), обязателен заголовок `X-CSRF-Token` со значением cookie
`whisperrig_csrf`. Вход принимает до 16 КиБ (`413` при превышении). Лимит `login_max_attempts`
действует на пару адрес/логин, пятикратный лимит на адрес. Одновременно сервер проверяет
до трёх паролей. При перегрузке или блокировке сервер отвечает `429` с `Retry-After`.
Пользователи за общим прокси могут делить лимит. Ошибки возвращаются в
едином формате `{"error": {"code": "...", "message": "..."}}`.

Срок cookie и Bearer отсчитывается от выдачи (`session_max_age_seconds`). При отзыве или
истечении срока сервер закрывает WebSocket (4401) и завершает SSE. Проверка проходит перед
отправкой и при простое каждые две секунды. Для cookie WebSocket требует совпадения Origin
с адресом панели. Сообщения WebSocket ограничены 4 МиБ, события OpenCode 2 МиБ, ответы
OpenCode 32 МиБ. Для SSE выделено восемь подключений.

## Эндпоинты

- `GET /api/v1/health` — проверка сервиса (без авторизации).
- `POST /api/v1/auth/login` — `{username, password, client?: "web"|"android", device_name?}`.
  Для `web` выставляет httpOnly-cookie `whisperrig_session` и читаемую `whisperrig_csrf`;
  для `android` возвращает одноразово `token` устройства.
- `POST /api/v1/auth/logout` — выход и отзыв текущей сессии/устройства.
- `GET /api/v1/me` — текущий пользователь, устройство, подписи навигации `labels.server` /
  `labels.pc` из секции `[ui]` и признаки разделов `features` (`features.leads` — доступ к «Лидам»
  есть только у владельца из `[leads] owner` при `enabled = true`).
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
### Лиды (мини-CRM заявок Studio)

Раздел «Лиды» проксирует запросы веба и Android к `leads-api` (admin-контур на
`127.0.0.1:18084`, Bearer-токен из файла 600, секция `[leads]`: `enabled`, `url`,
`token_file`, `owner = "kate"`). PostgreSQL напрямую не используется; владелец данных —
`leads-api`. Доступ разрешён только пользователю `owner`: остальные получают
`403 forbidden` на всех `/api/v1/leads/...` независимо от клиентского скрытия пункта меню;
при `enabled = false` владелец получает `503 leads_unavailable`. Для cookie-запросов
изменяющие методы требуют `X-CSRF-Token`, Android использует Bearer без CSRF. Ответы
отдаются с `Cache-Control: no-store`; тела, поисковые строки и значения полей не пишутся
в журналы, ошибки содержат только код и общее сообщение.

- `GET /api/v1/leads?status=&from=&to=&q=&match=&limit=&cursor=` — список заявок:
  `status` один из `new`, `contacted`, `in_progress`, `support`, `done`, `closed`;
  `from`/`to` — ISO-время или дата; `q` — поиск от 3 символов по имени, контакту и сфере
  (`match=contains` по умолчанию или `prefix`, один GIN-индекс `pg_trgm`); `limit` 1–50
  (по умолчанию 20); курсор по `(created_at, id)`. Ответ `{items, next_cursor, counts}`,
  `counts` — счётчики по шести статусам с учётом фильтров даты и поиска.
- `GET /api/v1/leads/board?from=&to=&q=&match=` — канбан: шесть колонок по 20 последних
  заявок (один запрос к БД, не больше 120 строк), `columns[status] = {items, next_cursor}`
  и `counts`; догрузка колонки — обычный список с `status=...&cursor=...`.
- `GET /api/v1/leads/{id}` — карточка целиком: `lead` (поля, `revision`, `notes_count`,
  `telegram: {linked, sync_failed}`), `notes` с ревизиями и `timestamp_label` (Asia/Novosibirsk),
  `history` (события `lead_created`, `lead_updated`, `note_added`, `note_edited`,
  `note_deleted` без текстов и значений полей), `telegram_synced`, `telegram_error`.
- `PATCH /api/v1/leads/{id}` — `{revision, name?, messenger?, contact?, business_area?,
  request_text?, status?}`; меняются только поля и статус, у обезличенной заявки контакт
  менять нельзя (`422 contact_anonymized`). При расхождении ревизии — `409 conflict` с
  телом карточки (`lead`, `notes`, `history`, `telegram_synced`) для показа свежих данных.
  Источник, UTM, согласие, `consent_version`, Telegram-привязки и `anonymized_at` только для чтения.
- `POST /api/v1/leads/{id}/notes` — `{text}` (1–2000 символов), `201` с карточкой и `note`.
- `PATCH /api/v1/leads/{id}/notes/{note_id}` — `{revision, text}`; правка меняет только
  заметку и не меняет ревизию заявки; конфликт `409` возвращает свежую карточку и `note`.
- `DELETE /api/v1/leads/{id}/notes/{note_id}?revision=N` — удаление заметки с проверкой
  ревизии заметки; `409` возвращает свежую карточку и `note`.
- `DELETE /api/v1/leads/{id}` — полное удаление заявки (заметки и история удаляются
  каскадом); ответ `{deleted, id, telegram_synced, telegram_error}`. В аудите остаётся
  только факт `lead_deleted` с ID заявки и результатом.
- `POST /api/v1/leads/{id}/telegram-sync` — ручная повторная отправка карточки в Telegram
  после ошибки (`telegram_synced: false` в ответе мутации); очереди и фонового повтора нет.

Мутации пишут события аудита WhisperRig (`lead_updated`, `lead_note_added`,
`lead_note_edited`, `lead_note_deleted`, `lead_deleted`, `lead_telegram_synced`) с ID заявки,
именами изменённых полей и результатом, без значений и ПДн. Раздел не создаёт фоновых
задач, таймеров, polling, WebSocket, SSE и очередей: данные загружаются только при открытии
экрана, действиях пользователя и ручном обновлении. Ошибки прокси: `403 forbidden` для
не-владельца, `404 lead_not_found`/`note_not_found`, `409 conflict`, `422 validation_error`,
`502 leads_auth_failed`/`leads_bad_response`/`leads_upstream_error`, `503
leads_unavailable`/`leads_not_configured`, `504 leads_timeout`.

- `GET /api/v1/dashboard` — сводка дашборда: метрики сервера (CPU, load average, частота,
  RAM/swap, диск `/`, температуры k10temp/amdgpu/nvme, сеть `enp2s0`/`wlp3s0`, uptime),
  статусы пользовательских сервисов, ключевые проверки (приложение :5222 через `/actuator/health`,
  Prometheus, Grafana, PostgreSQL, YouTrack, Docker-контейнеры), Docker-контейнеры, бэкапы
  PostgreSQL, YouTrack, WhisperRig и Magic Context (`backups.postgresql`, `.youtrack`,
  `.whisperrig`, `.magic_context`; поле
  `backup` — совместимый алиас PostgreSQL) и лимиты подписки OpenCode Go (только чтение),
  плитки разделов и список проблем
  (включая упавший последний job диспетчера). Блок `opencode_go` содержит совместимые поля
  первого аккаунта (`error`, `plan`, `meters`, `note`, `checked_at`) и список `accounts`:
  у каждого аккаунта `id`, `label`, `error`, `plan`, `note`, `checked_at` и `meters` по
  окнам `fiveHour`/`week`/`month` с `label`, `used_percent`, `remaining_percent`,
  `exhausted`, `used_usd`, `limit_usd`, `resets_at`, `starts_at`. Аккаунты задаются в
  `[[opencode.usage_accounts]]` (`id`, `label`, `auth_file` — auth.json OpenCode или JSON
  из `opencode auth export`); без списка читается только `~/.local/share/opencode/auth.json`.
  Проблемы и уведомления формируются по каждому аккаунту и окну отдельно. Недоступный источник отдаёт `error` и `null`
  вместо выдуманных значений. У элементов `services.items` (и `sections.opencode.instances`)
  при `state: "deactivating"` есть `remaining_processes`: число оставшихся в cgroup процессов,
  если `MainPID` уже завершён; в этом случае UI показывает «основной процесс остановлен,
  осталось процессов: N» вместо «останавливается».
- `GET /api/v1/settings/notifications` — категории уведомлений и тихие часы для текущего
  устройства (эффективные значения и источник `device`/`user`/`default`). Категории:
  `opencode_reply` (ответ в отслеживаемой сессии OpenCode), `service` (сервис или
  контейнер перешёл в неактивное/нездоровое состояние; перезапуск короче интервала опроса
  не фиксируется), `dispatcher` (ошибка/сетевой обрыв диспетчера), `agent_job`
  (упавший запуск агента), `backup` (пропущенный бэкап БД: PostgreSQL, YouTrack,
  WhisperRig или Magic Context), `subscription` (порог
  лимита подписки OpenCode Go), `jarvis` (проблемы Джарвиса). Категория вызова `call` в
  настройки не входит: вызов запускает человек, поэтому событие приходит в обход
  категорий и тихих часов (см. «Голосовые вызовы»). У события есть
  `severity`: `critical` у падения и восстановления сервисов/контейнеров, службы
  `youtrack-dispatcher` и вызова (`call`), `warning` у остальных событий (ошибки и сетевые обрывы
  диспетчера, сбои опроса и источников, `agent_job`, бэкап, подписка, `jarvis`,
  `opencode_reply`). Категории по умолчанию
  включены, тихие часы по умолчанию выключены (интервал 23:00–08:00).
- `PUT /api/v1/settings/notifications` — `{scope: "user"|"device", categories?: {ключ: bool},
  quiet_hours?: {enabled, start: "ЧЧ:ММ", end: "ЧЧ:ММ"}}`; настройки пользователя
  действуют на все его устройства, настройки устройства их переопределяют. Для cookie-сессии
  нужен `X-CSRF-Token`; изменение пишется в аудит событием `notification_settings_changed`.
- Голосовые вызовы (запускает только локальная команда Джарвиса; выбора адресата в UI нет):
  - `POST /api/v1/internal/calls` — только с loopback `127.0.0.1`/`::1` (иначе `403
    forbidden`) и `Authorization: Bearer <токен из jarvis.token_file>` (файл с правами 600;
    без заголовка или с неверным токеном — `401 unauthorized`, при отсутствующем, пустом
    или небезопасном файле токена — `503 jarvis_token_unavailable`). Тело `{from:
    "kate"|"stepan", to: "kate"|"stepan", phrase, audio_wav_base64?}`: `phrase` 1–500
    символов (фраза из одних пробелов — `400 invalid_phrase`), `audio_wav_base64` — base64
    WAV до 5 МБ (битый base64 или пустые байты — `422 invalid_call_audio`, слишком
    большое аудио — `422`). Самовызов (`from == to`) — `400 call_self`, отсутствующий
    пользователь-адресат — `404 user_not_found`. Ответ `201 {id, from, to, phrase,
    expires_at, devices_online}`;
    `expires_at` — UTC в формате ISO 8601 секунд с суффиксом `Z`, `devices_online` — есть ли
    активное WS-подключение Android-устройства адресата. Повторный вызов тому же адресату от
    того же вызывающего обновляет тот же активный вызов (id сохраняется, фраза, аудио и TTL
    заменяются, событие доставляется заново), от другого — `409 call_busy`. TTL —
    `call_ttl_seconds` (по умолчанию 90 с).
  - `GET /api/v1/internal/calls/{id}` — состояние вызова для остановки озвучки на колонке
    (loopback + тот же токен): `{id, from, to, phrase, expires_at, state, has_audio,
    devices_online}`, где `state` — `ringing`/`accepted`/`declined`/`expired`/`canceled`
    (просроченный `ringing` при чтении переводится в `expired` с рассылкой `call_state`);
    неизвестный вызов — `404 call_not_found`.
  - `POST /api/v1/calls/{id}/ack` с `{action: "accept"|"decline"}` — только пользователь-
    адресат (чужой вызов — `403 call_forbidden`, неверное действие — `422 validation_error`,
    уже завершённый или просроченный — `409 call_not_ringing`, неизвестный — `404
    call_not_found`); cookie-запросу нужен `X-CSRF-Token`. Обновляет статус (`accepted` или
    `declined`) и возвращает состояние вызова в том же формате, что `GET
    /api/v1/internal/calls/{id}`. Одновременно рассылает всем активным WS-подключениям
    устройств адресата (сервисному и дашборда) WS-кадр
    `{"type": "call_state", "call_id": ..., "from": ..., "to": ..., "phrase": ...,
    "expires_at": ..., "state": "accepted"|"declined"|"canceled"|"expired"}`. Ответ и
    истечение TTL останавливают звонок и озвучку на колонке.
  - `GET /api/v1/calls/{id}/audio.wav` — WAV-фраза вызова только авторизованному
    пользователю-адресату (`audio/wav`, `Cache-Control: no-store`); чужому — `403
    call_forbidden`, без аудио — `404 call_audio_not_found`, без вызова — `404
    call_not_found`, без авторизации — `401 unauthorized`.
  - Вызов доставляется устройствам адресата событием `category: "call"`,
    `severity: "critical"`, `kind: "alert"`, заголовок «Входящий вызов», текст — фраза,
    `data: {call_id, from, to, phrase, expires_at, has_audio}` в обход категорий и тихих
    часов; категория `call` не входит в настройки и в ленту проблем дашборда. Просроченные или
    уже завершённые pending-доставки вызова при reconnect подавляются (`reason:
    "call_ended"`). Аудит: `call_started`, `call_acked`, `call_declined`, `call_expired` без
    аудио, токенов и текста фразы. Android-приложение старой версии показывает такое событие
    как обычное уведомление (`SERVICE`).
- `GET /api/v1/notifications?limit=<1..200>` — журнал событий устройства: `id`, `category`,
  `kind` (`alert`/`recovery`), `severity` (`critical`/`warning`), `title`, `body`, `data`, `created_at`, `status`
  (`pending`/`delivered`/`suppressed`), `reason` (`category_disabled`/`quiet_hours`/`call_ended`) и
  `delivered`; `last_event_id` — максимальный id доставленного (`delivered`) события
  устройства (курсор для WebSocket), `null` если доставок ещё не было.
- `GET /api/v1/server/actions` — каталог разрешённых действий: юниты `youtrack-dispatcher`,
  `jarvis-voice`, `opencode-server`, `opencode-server-stepan`, `opentunnel-default`, `yandex-disk`,
  `aurora-tunnel` (старт, стоп, рестарт) и `restart_only_units` — `whisperrig` только для перезапуска; старт/стоп/рестарт
  существующих Docker-контейнеров
  (`docker.start`/`docker.stop`/`docker.restart`), уборка мусора по белому списку
  `cleanup.py`, отложенная перезагрузка (слово `ПЕРЕЗАГРУЗИТЬ`), блок `pc` —
  `pc.reboot`/`pc.shutdown` для тестового ПК (слова `ПЕРЕЗАГРУЗИТЬ`/`ВЫКЛЮЧИТЬ`, задержка
  2 с), TTL подтверждения.
- `POST /api/v1/server/actions/request` — `{action, unit?, container?}`: проверка белого
  списка (для Docker-действий контейнер должен существовать в `docker ps -a`) и выдача
  одноразового `confirmation_id` с TTL (`action_confirm_ttl_seconds`, по умолчанию 120 с).
  Действие ещё не выполняется; запрос пишется в аудит.
- `POST /api/v1/server/actions/confirm` — `{confirmation_id, word?}`: одноразовое выполнение
  действия (привязано к пользователю; истёкший или чужой идентификатор отклоняется,
  перезагрузка требует слово). Действия над сервисами ставятся в systemd с `--no-block`:
  ответ приходит сразу с сообщением «Команда … отправлена», а состояние обновляется через
  дашборд и опрос статуса. Результат и отказы пишутся в `audit_log` с пользователем,
  временем и исходом.
- `GET /api/v1/server/logs?unit=<юнит>&lines=<1..1000>` — последние строки
  `journalctl --user -u <юнит>.service` только для разрешённых юнитов; произвольный юнит
  отклоняется с `unit_not_allowed` и записью в аудит.
- `GET /api/v1/pc/overview` — снимок тестового ПК по SSH (только чтение,
  `[pc] ssh_host` по умолчанию `pc`, `timeout_seconds` по умолчанию 8): хост и uptime,
  CPU/GPU/VRAM, память, swap, диск `/`, температуры, сеть и Wi-Fi, Docker-контейнеры с
  summary, стенды `stand-*`, службы (Docker, libvirt, KVM, GitHub runners, Android
  эмулятор, Conky PC Widget, сбои systemd). Источники те же, что у Conky PC Widget.
  Ответ кэшируется на 2 секунды, `?fresh=true` обходит кэш; ошибка SSH возвращается в
  верхнеуровневом `error`, поля данных при этом `null`.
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
  PID, время, лог), последний job, до 8 последних завершённых job (`recent_jobs` из
  `runs/*.log`), ошибки и сетевые сбои, проекты из `state.json` (у каждого `enabled` —
  флаг активности из `project_activity.json`, отсутствующий проект считается включённым),
  последние действия и до 100 последних логов запусков. Ответ кэшируется на 5 секунд
  (параллельные запросы не запускают `status.py` повторно); `?fresh=true` обходит кэш, а
  подтверждение любого действия через `/api/v1/server/actions/confirm` сбрасывает кэш.
  Управление сервисом — через общие действия `service.start`/`service.stop`/`service.restart`
  с юнитом `youtrack-dispatcher`.
- `POST /api/v1/dispatcher/projects/activity` — тело `{"project": "<имя>", "enabled": true|false}`:
  включает или выключает отслеживание проекта диспетчером (атомарно пишет
  `~/.local/state/youtrack-dispatcher/project_activity.json`; диспетчер подхватывает флаг
  без перезапуска, уже запущенный job не прерывается). Проект должен быть среди
  отслеживаемых, иначе `404 project_not_found`; ошибка записи — `500 activity_write_failed`.
  Cookie-запросу нужен `X-CSRF-Token` (иначе `403 csrf_failed`), Bearer-токен проходит без
  CSRF. Ответ — `{"project", "enabled", "project_activity"}`; изменение пишется в
  `audit_log` событием `dispatcher_project_activity`.
- `GET /api/v1/dispatcher/logs?limit=<1..100>` — отдаёт `{"items": [...], "total": N,
  "limit": K, "error": null}`: до `limit` самых свежих логов из `runs/*.log` (сортировка по
  `mtime`), `total` — сколько всего валидных логов есть (в UI показывается «Показаны
  последние K из N»). Нечитаемый каталог даёт `error` с типом исключения и не маскируется
  под пустой список; предупреждение также попадает в `warnings` статуса.
- `GET /api/v1/dispatcher/log?name=<имя>&lines=<1..1000>` — последние строки лога запуска
  без служебных меток Magic Context (`§N§`); имя проверяется, path traversal и чужие файлы
  отклоняются с `log_not_allowed` и записью `logs_refused` в аудите.
- `GET /api/v1/agents/overview` — агентская система OpenCode только для чтения:
  окружения из `opencode.instances` (`agent_count`, `skill_count`, `role_agents`), агенты
  (`name`, `environment`, `description`, `mode`, `model`, `hidden`, `role`, `skills`,
  `permissions`, `access` — краткая сводка прав), каталог скиллов (`category`, описание,
  агенты, проекты, размеры, `usage_count`, `last_used_at`), роли диспетчера (включая
  роли из `users.*.agents`, даже если их нет в `default_roles`), проекты, команды,
  `active_jobs`, `last_job`, `recent_runs`, статистика загрузок скиллов по последним 20
  логам и `warnings`. Кэш — 5 секунд. Секреты и `providers` из `opencode.json` не
  возвращаются.
- `GET /api/v1/agents/{environment}/agents/{name}` — карточка агента: поля сводки,
  разобранные `permissions` и полный текст промпта (`prompt`). Неизвестное окружение или
  агент — `404` (`environment_not_found` / `agent_not_found`).
- `GET /api/v1/agents/{environment}/skills/{name}` — карточка скилла: описание,
  категория, агенты и проекты, `content` из `SKILL.md` и список текстовых вложенных
  файлов (`files`: `path`, `size_bytes`); бинарные файлы не перечисляются.
- `GET /api/v1/agents/{environment}/skills/{name}/file?path=<относительный путь>` — текст
  вложенного файла скилла (белый список текстовых расширений, не больше 512 КБ, путь
  только из проиндексированного списка скилла; выход из каталога и бинарники
  отклоняются `404`, большой файл — `413`, нечитаемый как UTF-8 — `415`).
  Все четыре маршрута требуют авторизацию, изменяющих запросов у раздела нет.
- `GET /api/v1/projects` — API для внешних клиентов: веб-интерфейс этот маршрут не
  вызывает и берёт список проектов из `/api/v1/dispatcher/status`. Возвращает проекты из
  `status.json`/`state.json` диспетчера со счётчиками задач по статусам (`counts`, `total`)
  и `warnings` о недоступных файлах.
- `GET /api/v1/projects/{project}?days=<0..31>&limit=<1..24>&fresh=<bool>` — страница
  проекта «Следы мышления»: запуски из `runs/*.log` и `status.json` за период (`days=0` —
  всё время), ветви задач (`branches`), шаги с инструментами и токенами ответа/размышлений
  (`steps`, в цветке до 48 шагов и до 24 инструментов на шаг; сводные счётчики — по всем
  шагам файла), сводка и до `limit` цветков (`flowers`, по умолчанию 6; остальные запуски
  без шагов). Логи читаются потоково целиком (без загрузки в память) и кэшируются по
  размеру и mtime, ответ — на 5 с, `?fresh=true` обходит кэш; содержимое промптов и секреты
  не отдаются, предупреждения о недоступных логах и обрезке списка логов этого проекта
  (2000 файлов, текст содержит имя проекта) попадают в `warnings`, недоступный каталог — в
  `error`.
- `GET /api/v1/projects/{project}/summary?days=<0..31>&fresh=<bool>` — только сводка
  проекта за период (запуски, задачи, шаги, инструменты, токены, активные запуски, роли).
- `GET /api/v1/ws` — WebSocket обновлений дашборда и уведомлений (аутентификация cookie или
  `Authorization: Bearer <token>`; токен в URL не принимается). Сервер присылает
  `{"type": "dashboard", "data": ...}` с интервалом `dashboard_interval_seconds`, heartbeat
  `{"type": "ping", "ts": ...}` (клиент отвечает `{"type": "pong"}`; можно слать
  `{"type": "ping"}` для ответа `pong`) и закрывает соединение кодом `4408` при отсутствии
  ответа дольше `ws_client_timeout_seconds`; без аутентификации — код `4401`, при
  некорректном `last_event_id` (не ASCII-цифры, длиннее 19 знаков или больше int64;
  `0` допустим) — код `4400`.
  Уведомления приходят сообщениями `{"type": "notification", "id": ..., "category": ...,
  "kind": "alert"|"recovery", "severity": "critical"|"warning", "title": ..., "body": ...,
  "data": {...}, "created_at": ...}`.
  Подключение с `?last_event_id=<id>` досылает пропущенные события устройства с большим id
  (курсор — `last_event_id` из журнала или id последнего полученного уведомления);
  `pending`-события с id не больше курсора помечаются `delivered` и не отправляются,
  уже доставленные события и повторы с тем же ключом дедупликации тоже не отправляются.
  Доставка на устройство сериализуется между его одновременными WS-подключениями, а
  `pending`-события доставляет только последнее зарегистрированное подключение устройства
  (его же будит публикация нового события), поэтому одно событие не отправляется дважды и
  не теряется в ещё не закрытом старом сокете; после отключения последнего подключения
  актуальным снова становится предыдущее.
  Адресные кадры вызова `call_state` доставляются иначе: `{"type": "call_state", "call_id":
  ..., "from": ..., "to": ..., "phrase": ..., "expires_at": ..., "state": ...}` кладётся в
  очередь каждого активного WS-подключения устройства адресата (и сервисного, и дашборда),
  поэтому `call_state` останавливает звонок при любом порядке подключений.
  Наблюдатель уведомлений с интервалом `notifications_interval_seconds` (по умолчанию 15 с,
  0 — выключен) сравнивает снимки дашборда и шлёт события о падении/восстановлении сервисов и
  контейнеров (перезапуск короче интервала опроса отдельным событием не фиксируется),
  ошибках и сетевых обрывах диспетчера (уменьшение и сброс счётчиков обновляют
  сохранённое состояние без recovery-событий), упавших job агента, устаревшем бэкапе,
  пороге лимита OpenCode Go и проблемах раздела Джарвиса при активном `jarvis-voice`
  (падение самого сервиса относится к `service`; пока `jarvis-voice` не работает,
  состояние `jarvis` не оценивается и сохраняется прежним, поэтому подъём сервиса не даёт
  ложного восстановления `jarvis`).
  Критичность проставляется при создании
  события: `critical` — падение и восстановление сервиса/контейнера и службы
  `youtrack-dispatcher`; `warning` — ошибки/сбои опроса и источников диспетчера,
  `agent_job` и остальные категории. События `opencode_reply` создаёт
  наблюдатель подписок на сессии OpenCode (см. ниже). Настройки хранятся в SQLite
  (`notification_preferences`, `notification_quiet_hours`), журнал (включая колонку
  `severity`) и доставки — в `notification_events` и `notification_deliveries`.
  Журнал хранит до 5 000 последних событий на пользователя: старые события и их доставки
  удаляются при добавлении новых; срок хранения по времени и автоматической очистки по
  возрасту нет.
  Тестовый WS-клиент из `server/`: `uv run python -m whisperrig.ws_client --url
  ws://127.0.0.1:8787/api/v1/ws --token-file <файл-с-токеном>` (или `--token`,
  `WHISPERRIG_TOKEN`); опции `--last-event-id`, `--max-messages`, `--timeout`,
  `--reconnect`, отвечает `pong` на `ping`.
- `GET /api/v1/opencode/...` — раздел OpenCode через HTTP API экземпляра пользователя (Basic
  auth `opencode:<пароль из service.json>`): проекты с каноническими путями и порт экземпляра
  (`GET /projects`), сессии проекта с признаком занятости и подписки устройства
  (`GET /sessions?project_id=...`), карточка сессии по id (`GET /sessions/{id}` — для
  перехода к сессии старше последних 50), создание сессии в выбранном проекте с агентом и моделью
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
  «Отклонить» (постоянное `always` в UI не выведено), объявляет запрос разрешения,
  пришедший по SSE (`aria-live="polite"` на `.oc-perm`), убирает блок при `404` на ответ и
  на время чтения прикреплённых файлов показывает чип «<имя>, читаем…», блокируя отправку;
  при обрыве SSE переподключается и догружает историю; чужой экземпляр недоступен, пароль
  не логируется. Стили раздела —
  `web/src/opencode.css` на токенах дизайн-пакета `docs/design/system/`; кнопки
  `.oc-btn--primary` («Новая сессия», «Отправить», «Разрешить») и `.oc-btn--danger`
  («Остановить ответ») набраны тёмным текстом `--oc-accent-ink` / `--oc-error-ink` на
  `--oc-accent` / `--oc-error` (контраст ≥ 4.5:1), в `disabled` у них `opacity: 0.8`
  вместо 0.55 у остальных `.oc-btn`, чтобы надпись оставалась читаемой. Сброс шрифта и
  цвета у `button`, `select`, `textarea` в `.oc-root` задан через `:where(...)` и не
  перебивает цвета модификаторов кнопок. Целевые значения элементов OpenCode зафиксированы
  в WR-63 и совпадают с дизайн-пакетом: `.oc-btn` 14px/500, `.oc-btn--ghost` цвет
  `--oc-ink-2`, `.oc-session-link` 13px, `.oc-watch` 14px; у отключённых цветных кнопок
  `.btn--primary:disabled`/`.btn--danger:disabled` в `web/src/components.css` и
  `docs/design/system/components.css` тоже `opacity: 0.8`.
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
  `available: false` без обращения к API; раздел показывает состояние и кнопку запуска,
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
  `kate` → «Катя», `stepan` → «Стёпа»); ответ `{handled, answer, person, text, message?}`.
- `POST /api/v1/jarvis/voice` — голосовая команда: `multipart/form-data` с полем `audio`
  (WAV PCM 16 бит, моно или стерео, 8–48 кГц, до 15 с; тело запроса до 8 МБ) и
  необязательным `synthesize` (`true`/`false`, по умолчанию `false`). Пользователь берётся
  из сессии панели (`kate` → «Катя», `stepan` → «Стёпа»), переключатель «ходить в OpenCode»
  учитывается конвейером Джарвиса. Ответ `{ok, user, person, text, handled, answer, audio,
  message?}`; при `synthesize=true` и непустом ответе `audio` — `{mime: "audio/wav",
  format: "wav", base64}`. Ошибки: `400` (`jarvis_invalid_audio`, `jarvis_invalid_field`,
  `jarvis_invalid_body`, `jarvis_invalid_multipart`), `413 jarvis_payload_too_large`, `415
  jarvis_unsupported_media_type`, `422 jarvis_recognition_failed`, `409 jarvis_busy`, `503
  jarvis_tts_unavailable`/`jarvis_unavailable`, `504 jarvis_timeout`. Для cookie-запросов
  нужен `X-CSRF-Token`; аудио, текст команды и токен не попадают в логи и аудит (в аудит
  пишется событие `jarvis_voice_command` с персоной, `handled`, длиной текста и признаком
  синтеза).
- `GET /api/v1/jarvis/audit?limit=<1..200>&kind=all|api|action` — журнал действий
  Джарвиса (изменяющие запросы API и действия голосом), новые сверху. Разделы «Джарвис»
  в вебе и Android показывают состояние службы, будильник и напоминания, переключатель
  OpenCode, голосовую и локальную команды и журнал действий.
- `GET /api/v1/jarvis/social` — посты соцсетей Джарвиса (VK, X; Reddit на паузе) из его API:
  `{items: [{id, network, title, text, subreddit, image, image_data_url, status,
  status_label, scheduled_at, created_at, updated_at, published_at, url,
  edit_instruction, last_error}]}`; статусы
  `pending` («Ждёт одобрения»), `editing` («В очереди на редактирование»), `approved`
  («Одобрен»), `published` («Опубликован»), `failed` («Ошибка публикации»).
- `POST /api/v1/jarvis/social/{id}/approve` — одобрить пост: он встаёт в очередь
  публикации по графику площадки (требует `X-CSRF-Token`; событие аудита
  `jarvis_social_approved`).
- `POST /api/v1/jarvis/social/{id}/edit` с `{instruction}` (1–1000 символов) — отправить
  пост на переработку Джарвису (статус `editing`, затем снова `pending` с новым текстом
  или `last_error`); требует `X-CSRF-Token`; событие аудита `jarvis_social_edited`.
  В разделе «Джарвис» веба блок «Соцсети» перед «Журналом действий» показывает три
  равные по высоте колонки: «Хочет опубликовать» — черновики с кнопками «Одобрить» и
  «Редактировать» (модальное окно с инструкцией), «Одобрено» — посты, ожидающие
  публикации по графику, «Опубликовано» — посты со ссылками, датами и статусами.
  Длинные тексты в карточках свёрнуты до четырёх строк под кнопкой «Развернуть»
  (повторное нажатие — «Свернуть»); картинки постов (`image_data_url`) показываются
  в карточках всех колонок.
