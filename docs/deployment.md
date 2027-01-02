# Установка и эксплуатация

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
настройки уведомлений, подписки на сессии, вызовы с WAV-фразой). Пароли хранятся как
Argon2-хеши, токены устройств и CSRF — как SHA-256-хеши; в логах и аудите секретов нет.

### Голосовые вызовы

Голосовой вызов между `kate` и `stepan` запускает локальная голосовая команда Джарвиса;
выбора адресата в интерфейсе нет. Джарвис вызывает `POST /api/v1/internal/calls` на
`127.0.0.1:8787` с Bearer-токеном из файла `[jarvis] token_file` (права 600; по умолчанию
`~/.config/jarvis/api_token`); тот же токен нужен для управляющего API Джарвиса. Внутренние
маршруты `/api/v1/internal/calls*` принимают запросы только с loopback (`127.0.0.1`/`::1`);
если файла токена нет или его права шире 600, сервер отвечает `503 jarvis_token_unavailable`.

Срок жизни вызова задаёт `call_ttl_seconds` в `config.toml` (по умолчанию 90 с, минимум 1;
см. `deploy/config.example.toml`). В `whisperrig.db` вызовы лежат в таблице `calls`
(миграция 5): вызывающий и адресат, фраза, аудиофраза (`phrase_audio`, крупнее 5 МБ не
принимается), время создания и истечения, статус `ringing`/`accepted`/`declined`/`expired`/
`canceled`, время ответа и завершения. Аудит хранит события `call_started`, `call_acked`,
`call_declined` и `call_expired` без аудио, токенов и текста фразы.

YouTrack: URL и токены пользователей задаются в `config.toml` в секции `[youtrack]`
(см. `deploy/config.example.toml`); по умолчанию `kate` → `~/.config/youtrack-token-kate`,
`stepan` → `~/.config/youtrack-token`.

Лиды: секция `[leads]` (`enabled`, `url = "http://127.0.0.1:18084"`, `token_file`,
`owner = "kate"`) включает прокси к admin-контуру `leads-api` на loopback. Токен лежит в
файле с правами 600 (по умолчанию `~/.config/studio-leads/admin_token`, на сервере —
`~/.config/studio-leads/admin_token`) и не входит в git; при отсутствии файла или
правах шире 600 владелец получает `503 leads_not_configured`. Доступ к `/api/v1/leads/...`
есть только у `owner` (остальные — `403`), признак `features.leads` приходит в
`GET /api/v1/me`. Раздел не создаёт новых процессов, контейнеров, фоновых задач и
опросов: WhisperRig ходит в admin-контур по одному keep-alive клиенту только во время
запросов пользователя.

### Пользователи и пароли (CLI на сервере)

```bash
~/.local/share/whisperrig/venv/bin/whisperrig create-user kate
~/.local/share/whisperrig/venv/bin/whisperrig set-password kate
```

Пароль запрашивается без эха. Для автоматизации есть `--password-stdin` (пароль читается
одной строкой из stdin и не попадает в аргументы процесса). Смена пароля отзывает все
активные устройства пользователя.
