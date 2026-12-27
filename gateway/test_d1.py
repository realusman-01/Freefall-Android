import json
import os
import unittest
from unittest.mock import patch

from gateway.main import D1Connection, D1Cursor


class FakeResponse:
    def __init__(self, payload):
        self.payload = json.dumps(payload).encode("utf-8")

    def __enter__(self):
        return self

    def __exit__(self, *_args):
        return False

    def read(self):
        return self.payload


class BrainHomeConfigTests(unittest.TestCase):
    def test_gateway_brain_allows_drive_only_after_client_consent(self):
        from pathlib import Path
        from tempfile import TemporaryDirectory
        from freefall.config import load_config

        with TemporaryDirectory() as directory:
            home = Path(directory)
            import freefall.config as freefall_config
            from gateway.main import prepare_brain_home
            prepare_brain_home(home)
            config_paths = [
                home / ".config" / "freefall" / "config.toml",
                home / "freefall.toml",
            ]
            with patch.object(freefall_config, "CONFIG_PATHS", config_paths):
                config = load_config()
            self.assertTrue(config.drive_allowed)



class BrainDecisionConfigTests(unittest.TestCase):
    def test_selected_provider_is_default_structured_decider(self):
        from pathlib import Path
        from gateway.main import brain_environment

        with patch.dict(os.environ, {}, clear=True):
            env = brain_environment("gemini:gemini-3.8-flash", Path("/tmp/freefall-test"))
        self.assertEqual(
            env["FREEFALL_DECIDER"],
            "structured:gemini:gemini-3.8-flash",
        )

    def test_explicit_decider_override_is_preserved(self):
        from pathlib import Path
        from gateway.main import brain_environment

        with patch.dict(os.environ, {"FREEFALL_DECIDER": "local"}, clear=True):
            env = brain_environment("gemini:gemini-3.8-flash", Path("/tmp/freefall-test"))
        self.assertEqual(env["FREEFALL_DECIDER"], "local")


class D1AdapterTests(unittest.TestCase):
    def test_cursor_returns_rows_and_change_count(self):
        cursor = D1Cursor({
            "success": True,
            "result": [{
                "success": True,
                "results": [{"ok": 1}],
                "meta": {"changes": 1},
            }],
        })
        self.assertEqual(cursor.fetchone(), {"ok": 1})
        self.assertEqual(cursor.fetchall(), [{"ok": 1}])
        self.assertEqual(cursor.rowcount, 1)

    def test_cursor_rejects_cloudflare_error(self):
        with self.assertRaisesRegex(Exception, "Cloudflare D1 query failed"):
            D1Cursor({
                "success": False,
                "errors": [{"message": "permission denied"}],
            })

    @patch("gateway.main.urllib.request.urlopen")
    def test_connection_sends_parameterized_d1_request(self, mocked_urlopen):
        mocked_urlopen.return_value = FakeResponse({
            "success": True,
            "result": [{
                "success": True,
                "results": [{"ok": 1}],
                "meta": {"changes": 0},
            }],
        })
        db = D1Connection("account-id", "database-id", "test-token")
        row = db.execute("SELECT ? AS ok", (1,)).fetchone()

        self.assertEqual(row, {"ok": 1})
        request = mocked_urlopen.call_args.args[0]
        self.assertEqual(
            request.full_url,
            "https://api.cloudflare.com/client/v4/accounts/account-id/d1/database/database-id/query",
        )
        self.assertEqual(request.get_header("Authorization"), "Bearer test-token")
        self.assertEqual(
            json.loads(request.data.decode("utf-8")),
            {"sql": "SELECT ? AS ok", "params": ["1"]},
        )

    @patch("gateway.main.urllib.request.urlopen")
    def test_connection_raises_on_d1_error(self, mocked_urlopen):
        mocked_urlopen.return_value = FakeResponse({
            "success": False,
            "errors": [{"message": "bad SQL"}],
        })
        db = D1Connection("account-id", "database-id", "test-token")
        with self.assertRaisesRegex(Exception, "Cloudflare D1 query failed"):
            db.execute("SELECT broken")


if __name__ == "__main__":
    unittest.main()
