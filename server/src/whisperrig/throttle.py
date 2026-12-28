from __future__ import annotations

import threading
import time
from collections.abc import Callable


class LoginThrottle:
    """Ограничение попыток входа по адресу и паре адрес/имя: окно неудач и блокировка."""

    def __init__(
        self,
        max_attempts: int,
        window_seconds: int,
        lockout_seconds: int,
        clock: Callable[[], float] = time.monotonic,
    ) -> None:
        self.max_attempts = max_attempts
        self.window_seconds = window_seconds
        self.lockout_seconds = lockout_seconds
        self._clock = clock
        self._failures: dict[str, list[float]] = {}
        self._locked_until: dict[str, float] = {}
        self._lock = threading.RLock()
        self._pending: dict[str, int] = {}

    def reserve(self, key: str) -> int:
        with self._lock:
            delay = self.retry_after(key)
            if delay:
                return delay
            now = self._clock()
            count = sum(now - t < self.window_seconds for t in self._failures.get(key, ()))
            if count + self._pending.get(key, 0) >= self.max_attempts:
                return 1
            self._pending[key] = self._pending.get(key, 0) + 1
            return 0

    def release(self, key: str) -> None:
        with self._lock:
            self._pending[key] -= 1
            if not self._pending[key]:
                del self._pending[key]

    def retry_after(self, key: str) -> int:
        now = self._clock()
        with self._lock:
            locked_until = self._locked_until.get(key)
            if locked_until is None:
                return 0
            if locked_until <= now:
                del self._locked_until[key]
                self._failures.pop(key, None)
                return 0
            return max(1, int(locked_until - now + 0.999))

    def record_failure(self, key: str) -> None:
        now = self._clock()
        with self._lock:
            attempts = [t for t in self._failures.get(key, []) if now - t < self.window_seconds]
            attempts.append(now)
            if len(attempts) >= self.max_attempts:
                self._locked_until[key] = now + self.lockout_seconds
                attempts = []
            self._failures[key] = attempts
            if len(self._failures) > 4096:
                oldest = next(iter(self._failures))
                self.record_success(oldest)

    def record_success(self, key: str) -> None:
        with self._lock:
            self._failures.pop(key, None)
            self._locked_until.pop(key, None)
