from __future__ import annotations

import logging
from copy import deepcopy
from typing import Any

from uvicorn.config import LOGGING_CONFIG


def _strip_query(value: Any) -> Any:
    if isinstance(value, str) and value.startswith("/") and "?" in value:
        return value.partition("?")[0]
    return value


class StripQueryStringFilter(logging.Filter):
    """Убирает query string из путей uvicorn: WebSocket пишет в uvicorn.error, HTTP — в uvicorn.access."""

    def filter(self, record: logging.LogRecord) -> bool:
        if isinstance(record.args, tuple):
            record.args = tuple(_strip_query(arg) for arg in record.args)
        elif isinstance(record.args, dict):
            record.args = {key: _strip_query(value) for key, value in record.args.items()}
        else:
            record.args = _strip_query(record.args)
        return True


def uvicorn_log_config() -> dict[str, Any]:
    config = deepcopy(LOGGING_CONFIG)
    config["filters"] = {
        "strip_query": {"()": "whisperrig.access_log.StripQueryStringFilter"},
    }
    config["handlers"]["default"]["filters"] = ["strip_query"]
    config["handlers"]["access"]["filters"] = ["strip_query"]
    return config
