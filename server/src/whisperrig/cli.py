from __future__ import annotations

import argparse
import getpass
import sys
from pathlib import Path

import uvicorn

from .access_log import uvicorn_log_config
from .app import create_app
from .auth import AuthService, UserExistsError, UserNotFoundError
from .config import default_config_path, settings_from_path
from .db import Database


def _build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="whisperrig", description="Панель управления whisperrig-server")
    parser.add_argument(
        "--config",
        default=str(default_config_path()),
        help="Путь к config.toml (по умолчанию ~/.config/whisperrig/config.toml)",
    )
    subparsers = parser.add_subparsers(dest="command", required=True)
    subparsers.add_parser("serve", help="Запустить HTTP-сервер")
    create = subparsers.add_parser("create-user", help="Создать пользователя")
    create.add_argument("username")
    create.add_argument(
        "--password-stdin", action="store_true", help="Читать пароль из stdin (без эха и приглашений)"
    )
    change = subparsers.add_parser("set-password", help="Сменить или сбросить пароль пользователя")
    change.add_argument("username")
    change.add_argument(
        "--password-stdin", action="store_true", help="Читать пароль из stdin (без эха и приглашений)"
    )
    return parser


def _read_password(password_stdin: bool) -> str | None:
    if password_stdin:
        return sys.stdin.readline().rstrip("\r\n")
    first = getpass.getpass("Пароль: ")
    second = getpass.getpass("Повторите пароль: ")
    if first != second:
        print("Пароли не совпадают", file=sys.stderr)
        return None
    return first


def main(argv: list[str] | None = None) -> int:
    parser = _build_parser()
    args = parser.parse_args(argv)
    if args.command == "serve":
        settings = settings_from_path(Path(args.config))
        app = create_app(settings)
        uvicorn.run(
            app,
            host=settings.host,
            port=settings.port,
            log_level="info",
            access_log=True,
            log_config=uvicorn_log_config(),
        )
        return 0

    settings = settings_from_path(Path(args.config))
    db = Database(settings.db_path)
    db.migrate()
    auth = AuthService(db)
    password = _read_password(args.password_stdin)
    if password is None:
        return 2
    try:
        if args.command == "create-user":
            user = auth.create_user(args.username, password)
            print(f"Пользователь {user['username']} создан")
        else:
            user = auth.set_password(args.username, password)
            print(f"Пароль пользователя {user['username']} обновлён, активные устройства отозваны")
    except UserExistsError:
        print(f"Пользователь {args.username} уже существует", file=sys.stderr)
        return 1
    except UserNotFoundError:
        print(f"Пользователь {args.username} не найден", file=sys.stderr)
        return 1
    except ValueError as exc:
        print(f"Ошибка: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
