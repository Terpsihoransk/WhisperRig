"""Тестовый WebSocket-клиент WhisperRig: heartbeat, уведомления и повторная доставка."""

from __future__ import annotations

import argparse
import asyncio
import json
import os
import sys
from pathlib import Path

import websockets


def ws_url(base: str, last_event_id: int | None = None) -> str:
    url = base.strip()
    if url.startswith("http://"):
        url = "ws://" + url[len("http://") :]
    elif url.startswith("https://"):
        url = "wss://" + url[len("https://") :]
    if last_event_id is not None:
        separator = "&" if "?" in url else "?"
        url = f"{url}{separator}last_event_id={last_event_id}"
    return url


def _read_token(args: argparse.Namespace) -> str:
    token = args.token or os.environ.get("WHISPERRIG_TOKEN")
    if not token and args.token_file:
        token = Path(args.token_file).expanduser().read_text(encoding="utf-8").strip()
    if not token:
        raise ValueError("Укажите токен устройства: --token, --token-file или WHISPERRIG_TOKEN")
    return token


async def run(
    base_url: str,
    token: str,
    *,
    last_event_id: int | None = None,
    max_messages: int | None = None,
    recv_timeout: float = 30.0,
    reconnect: bool = False,
) -> int:
    headers = {"Authorization": f"Bearer {token}"}
    received = 0
    cursor = last_event_id
    while True:
        url = ws_url(base_url, cursor)
        try:
            async with websockets.connect(
                url,
                additional_headers=headers,
                open_timeout=recv_timeout,
            ) as socket:
                while True:
                    try:
                        raw = await asyncio.wait_for(socket.recv(), recv_timeout)
                    except TimeoutError:
                        print("Таймаут ожидания сообщений", file=sys.stderr)
                        return 1
                    print(raw, flush=True)
                    try:
                        payload = json.loads(raw)
                    except ValueError:
                        payload = None
                    if isinstance(payload, dict):
                        if payload.get("type") == "ping":
                            await socket.send(json.dumps({"type": "pong"}))
                        elif payload.get("type") == "notification" and isinstance(payload.get("id"), int):
                            cursor = payload["id"]
                    received += 1
                    if max_messages and received >= max_messages:
                        return 0
        except asyncio.CancelledError:
            raise
        except Exception as exc:  # noqa: BLE001 - клиент печатает причину обрыва
            print(f"Соединение закрыто: {type(exc).__name__}: {exc}", file=sys.stderr, flush=True)
            if not reconnect:
                return 1
            await asyncio.sleep(1.0)


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="whisperrig-ws", description="Тестовый WS-клиент WhisperRig")
    parser.add_argument(
        "--url",
        default="ws://127.0.0.1:8787/api/v1/ws",
        help="WebSocket-адрес /api/v1/ws",
    )
    parser.add_argument("--token", help="Токен устройства (Bearer)")
    parser.add_argument("--token-file", help="Файл с токеном устройства")
    parser.add_argument(
        "--last-event-id",
        type=int,
        default=None,
        help="ID последнего полученного события для повторной доставки",
    )
    parser.add_argument("--max-messages", type=int, default=0, help="Остановиться после N сообщений")
    parser.add_argument("--timeout", type=float, default=30.0, help="Таймаут ожидания, секунды")
    parser.add_argument("--reconnect", action="store_true", help="Переподключаться с последним ID события")
    return parser


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        token = _read_token(args)
    except (OSError, ValueError) as exc:
        print(f"Ошибка: {exc}", file=sys.stderr)
        return 2
    max_messages = args.max_messages if args.max_messages > 0 else None
    try:
        return asyncio.run(
            run(
                args.url,
                token,
                last_event_id=args.last_event_id,
                max_messages=max_messages,
                recv_timeout=args.timeout,
                reconnect=args.reconnect,
            )
        )
    except KeyboardInterrupt:
        return 0


if __name__ == "__main__":
    raise SystemExit(main())
