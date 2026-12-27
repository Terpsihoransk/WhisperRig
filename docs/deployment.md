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
