#!/usr/bin/env bash
# Идемпотентная установка/обновление WhisperRig на whisperrig-server (пользователь kate).
#
# Что делает:
#   1. создаёт ~/.config/whisperrig/config.toml с правами 600 (если файла нет);
#   2. собирает web/ и копирует dist в ~/.local/share/whisperrig/web;
#   3. ставит Python-окружение по server/uv.lock в ~/.local/share/whisperrig/venv;
#   4. устанавливает и перезапускает whisperrig.service (systemd --user, enabled);
#   5. проверяет health на 127.0.0.1:8787 и регистрирует маршрут OpenTunnel
#      без --name (случайный HTTPS-адрес), если его ещё нет.
#
# Использование: bash deploy/install.sh

set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
DATA_DIR="$HOME/.local/share/whisperrig"
CONFIG_DIR="$HOME/.config/whisperrig"
CONFIG_FILE="$CONFIG_DIR/config.toml"
UNIT_DIR="$HOME/.config/systemd/user"
OPENTUNNEL="${OPENTUNNEL:-$HOME/.local/bin/opentunnel}"
HEALTH_URL="http://127.0.0.1:8787/api/v1/health"
TARGET="127.0.0.1:8787"

log() { printf '[whisperrig] %s\n' "$*"; }
die() { printf '[whisperrig] ОШИБКА: %s\n' "$*" >&2; exit 1; }

[[ -f "$ROOT/server/pyproject.toml" && -f "$ROOT/server/uv.lock" ]] || die "нет server/pyproject.toml или uv.lock в $ROOT"
[[ -f "$ROOT/web/package.json" && -f "$ROOT/web/package-lock.json" ]] || die "нет web/package.json или package-lock.json в $ROOT"

UV="${UV:-$(command -v uv || true)}"
[[ -n "$UV" && -x "$UV" ]] || die "не найден uv (нужен для Python 3.14)"
command -v npm >/dev/null || die "не найден npm/npx (нужен Node 24)"
command -v curl >/dev/null || die "не найден curl"
command -v systemctl >/dev/null || die "не найден systemctl"

umask 077
mkdir -p "$DATA_DIR" "$CONFIG_DIR"
chmod 700 "$DATA_DIR" "$CONFIG_DIR"
chmod 700 "$CONFIG_DIR"

if [[ ! -f "$CONFIG_FILE" ]]; then
  install -m 600 "$ROOT/deploy/config.example.toml" "$CONFIG_FILE"
  log "создан $CONFIG_FILE (права 600)"
else
  chmod 600 "$CONFIG_FILE"
fi

log "собираю веб-интерфейс"
npm --prefix "$ROOT/web" ci --no-audit --no-fund
npm --prefix "$ROOT/web" run build
rm -rf "$DATA_DIR/web.next"
mkdir -p "$DATA_DIR/web.next"
cp -a "$ROOT/web/dist/." "$DATA_DIR/web.next/"
rm -rf "$DATA_DIR/web"
mv "$DATA_DIR/web.next" "$DATA_DIR/web"

log "ставлю Python-окружение по uv.lock"
UV_PROJECT_ENVIRONMENT="$DATA_DIR/venv" "$UV" sync --project "$ROOT/server" --python 3.14 --frozen --no-dev --no-editable --reinstall-package whisperrig

log "устанавливаю whisperrig.service"
install -d -m 755 "$UNIT_DIR"
install -m 644 "$ROOT/deploy/whisperrig.service" "$UNIT_DIR/whisperrig.service"
systemctl --user daemon-reload
systemctl --user enable whisperrig.service
systemctl --user restart whisperrig.service

healthy=0
for _ in $(seq 1 30); do
  if curl -fsS --max-time 2 "$HEALTH_URL" >/dev/null 2>&1; then
    healthy=1
    break
  fi
  sleep 0.5
done
if [[ "$healthy" != 1 ]]; then
  systemctl --user status whisperrig.service --no-pager >&2 || true
  die "whisperrig.service не ответил на $HEALTH_URL"
fi
log "сервис активен: http://$TARGET"

[[ -x "$OPENTUNNEL" ]] || die "не найден opentunnel ($OPENTUNNEL)"
tunnel_url() {
  "$OPENTUNNEL" route list 2>/dev/null | awk -v target="$TARGET" '$3 == target { print "https://" $1; exit }'
}

url="$(tunnel_url || true)"
if [[ -z "$url" ]]; then
  log "регистрирую маршрут OpenTunnel $TARGET"
  "$OPENTUNNEL" route add "$TARGET" >/dev/null
  url="$(tunnel_url || true)"
fi
[[ -n "$url" ]] || die "не удалось получить HTTPS-адрес маршрута OpenTunnel для $TARGET"

tunnel_ok=0
for _ in $(seq 1 20); do
  if curl -fsS --max-time 5 "$url/api/v1/health" >/dev/null 2>&1; then
    tunnel_ok=1
    break
  fi
  sleep 1
done
if [[ "$tunnel_ok" == 1 ]]; then
  log "health через OpenTunnel отвечает"
else
  log "предупреждение: health через OpenTunnel пока не ответил ($url)"
fi
log "внешний адрес: $url"
