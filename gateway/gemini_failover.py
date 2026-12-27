"""Safe Gemini model failover for Freefall's screen-control planner.

The primary Gemini model remains selected. If it returns a transient capacity
error before producing any command text, retry the same turn on a smaller
supported Gemini model. Never switch models after partial output, because
that could duplicate device actions.
"""
from __future__ import annotations

import os
import re


TRANSIENT_STATUSES = frozenset({429, 500, 502, 503, 504})
_STATUS_RE = re.compile(r"\\bHTTP (\\d{3})\\b")


def install_gemini_failover() -> bool:
    try:
        from freefall.providers.base import ProviderError
        from freefall.providers.gemini import GeminiProvider
    except ImportError:
        return False

    if getattr(GeminiProvider, "_freefall_failover_installed", False):
        return True

    original_stream = GeminiProvider.stream

    async def stream_with_fallback(
        self,
        messages,
        *,
        images=(),
        tools=(),
        max_tokens=800,
    ):
        emitted_nonblank = False
        try:
            async for chunk in original_stream(
                self, messages, images=images, tools=tools, max_tokens=max_tokens
            ):
                if chunk and chunk.strip():
                    emitted_nonblank = True
                yield chunk
        except ProviderError as exc:
            status = getattr(exc, "status", None)
            if status is None:
                match = _STATUS_RE.search(str(exc))
                status = int(match.group(1)) if match else None

            fallback_model = os.environ.get(
                "FREEFALL_GEMINI_FALLBACK_MODEL", "gemini-3.5-flash-lite"
            ).strip()
            if (
                status not in TRANSIENT_STATUSES
                or emitted_nonblank
                or not fallback_model
                or self.model == fallback_model
            ):
                raise

            print(
                "Gemini planner primary model returned a transient "
                f"HTTP {status}; retrying this turn with {fallback_model}.",
                flush=True,
            )
            fallback = GeminiProvider(
                fallback_model,
                self._key,
                self.base_url,
                thinking="auto",
            )
            async for chunk in fallback.stream(
                messages, images=images, tools=tools, max_tokens=max_tokens
            ):
                yield chunk

    GeminiProvider.stream = stream_with_fallback
    GeminiProvider._freefall_failover_installed = True
    return True
