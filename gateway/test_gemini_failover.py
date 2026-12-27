import asyncio
import os
import unittest
from unittest.mock import patch

from freefall.providers.base import Message, ProviderError
from freefall.providers.gemini import GeminiProvider

from gemini_failover import install_gemini_failover


class GeminiFailoverTests(unittest.TestCase):
    def test_transient_primary_failure_uses_fallback_model(self):
        original = GeminiProvider.stream
        calls = []

        async def fake_stream(self, messages, *, images=(), tools=(), max_tokens=800):
            calls.append(self.model)
            if self.model == "gemini-3.8-flash":
                raise ProviderError(
                    "HTTP 503 from generativelanguage.googleapis.com: overloaded",
                    status=503,
                )
            yield 'open "WhatsApp"'

        try:
            GeminiProvider.stream = fake_stream
            GeminiProvider._freefall_failover_installed = False
            with patch.dict(os.environ, {"FREEFALL_GEMINI_FALLBACK_MODEL": "gemini-3.5-flash-lite"}):
                self.assertTrue(install_gemini_failover())
                provider = GeminiProvider(
                    "gemini-3.8-flash", "test-key", "https://generativelanguage.googleapis.com/v1beta"
                )
                result = asyncio.run(self._collect(provider))
            self.assertEqual(result, ['open "WhatsApp"'])
            self.assertEqual(calls, ["gemini-3.8-flash", "gemini-3.5-flash-lite"])
        finally:
            GeminiProvider.stream = original
            if hasattr(GeminiProvider, "_freefall_failover_installed"):
                delattr(GeminiProvider, "_freefall_failover_installed")

    @staticmethod
    async def _collect(provider):
        return [
            chunk async for chunk in provider.stream(
                [Message("user", "Open WhatsApp")], max_tokens=100
            )
        ]


if __name__ == "__main__":
    unittest.main()
