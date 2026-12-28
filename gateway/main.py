from __future__ import annotations

import asyncio
import base64
import hmac
import json
import os
import secrets
import shutil
import socket
import sqlite3
import hashlib
import subprocess
import time
import uuid
import urllib.request
import urllib.error
from contextlib import contextmanager, suppress
from pathlib import Path
from urllib.parse import quote

from starlette.applications import Starlette
from starlette.responses import HTMLResponse, JSONResponse
from starlette.routing import Route, WebSocketRoute
from starlette.websockets import WebSocket, WebSocketDisconnect
from websockets.asyncio.client import connect as ws_connect


def gateway_token() -> str:
    token = os.environ.get("FREEFALL_GATEWAY_TOKEN", "")
    if len(token) < 32:
        raise RuntimeError("FREEFALL_GATEWAY_TOKEN must contain at least 32 characters")
    return token


def allowed_providers() -> list[str]:
    raw = os.environ.get("FREEFALL_ALLOWED_PROVIDERS", "")
    items = [item.strip() for item in raw.split(",") if item.strip()]
    if any(len(item) > 240 or any(ord(char) < 32 for char in item) for item in items):
        raise RuntimeError("FREEFALL_ALLOWED_PROVIDERS contains an invalid entry")
    return list(dict.fromkeys(items))


def bearer_value(headers) -> str:
    supplied = headers.get("authorization", "")
    return supplied[7:].strip() if supplied.startswith("Bearer ") else ""


def master_authorized(headers) -> bool:
    try:
        return hmac.compare_digest(bearer_value(headers).encode(), gateway_token().encode())
    except RuntimeError:
        return False


def b64url(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode("ascii")


class D1Cursor:
    def __init__(self, payload: dict):
        if not isinstance(payload, dict) or payload.get("success") is not True:
            errors = payload.get("errors", []) if isinstance(payload, dict) else []
            detail = "; ".join(
                str(item.get("message", "D1 query failed"))
                for item in errors[:3]
                if isinstance(item, dict)
            )
            raise sqlite3.OperationalError(
                f"Cloudflare D1 query failed: {(detail or 'invalid response')[:180]}"
            )
        results = payload.get("result")
        if not isinstance(results, list) or not results:
            raise sqlite3.OperationalError("Cloudflare D1 returned no query result")
        result = results[0]
        if not isinstance(result, dict) or result.get("success", True) is not True:
            raise sqlite3.OperationalError("Cloudflare D1 statement failed")
        self._rows = result.get("results", [])
        self.rowcount = int((result.get("meta") or {}).get("changes", 0))

    def fetchone(self):
        return self._rows[0] if self._rows else None

    def fetchall(self):
        return self._rows


class D1Connection:
    def __init__(self, account_id: str, database_id: str, token: str):
        self.endpoint = (
            "https://api.cloudflare.com/client/v4/accounts/"
            + account_id
            + "/d1/database/"
            + database_id
            + "/query"
        )
        self.token = token
        self.row_factory = None

    def execute(self, sql: str, params=()):
        body = json.dumps({"sql": sql, "params": [str(value) for value in params]}).encode("utf-8")
        request = urllib.request.Request(
            self.endpoint,
            data=body,
            headers={
                "Authorization": "Bearer " + self.token,
                "Content-Type": "application/json",
                "Cache-Control": "no-store",
            },
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=15) as response:
                payload = json.loads(response.read().decode("utf-8"))
        except urllib.error.HTTPError as exc:
            detail = exc.read(512).decode("utf-8", errors="replace")
            raise sqlite3.OperationalError(
                f"Cloudflare D1 HTTP {exc.code}: {detail[:180]}"
            ) from exc
        except (urllib.error.URLError, TimeoutError, OSError) as exc:
            raise sqlite3.OperationalError(
                f"Cloudflare D1 network request failed: {type(exc).__name__}"
            ) from exc
        return D1Cursor(payload)

    def commit(self):
        # Cloudflare commits each successful D1 query before returning its result.
        return None

    def rollback(self):
        # A single D1 query is atomic; there is no open HTTP transaction to roll back.
        return None

    def close(self):
        return None


@contextmanager
def database_connection():
    account_id = os.environ.get("CLOUDFLARE_ACCOUNT_ID", "").strip()
    database_id = os.environ.get("CLOUDFLARE_D1_DATABASE_ID", "").strip()
    token = os.environ.get("CLOUDFLARE_API_TOKEN", "").strip()

    d1_values = (account_id, database_id, token)
    if any(d1_values):
        if not all(d1_values) or len(token) < 32:
            raise RuntimeError("Cloudflare D1 environment variables are incomplete")
        connection = D1Connection(account_id, database_id, token)
        try:
            connection.execute("""
                CREATE TABLE IF NOT EXISTS devices (
                    device_id TEXT PRIMARY KEY,
                    device_name TEXT NOT NULL,
                    created_at INTEGER NOT NULL,
                    last_seen INTEGER NOT NULL,
                    revoked_at INTEGER
                );
                CREATE TABLE IF NOT EXISTS pairing_codes (
                    code_hash TEXT PRIMARY KEY,
                    created_at INTEGER NOT NULL,
                    expires_at INTEGER NOT NULL,
                    used_at INTEGER
                );
            """)
            yield connection
            connection.commit()
        except Exception:
            connection.rollback()
            raise
        finally:
            connection.close()
        return

    # Local development and CI only. Production uses the Cloudflare D1 REST API.
    data_root = Path(os.environ.get("FREEFALL_GATEWAY_DATA", "/data"))
    data_root.mkdir(parents=True, exist_ok=True)
    connection = sqlite3.connect(str(data_root / "freefall-devices.sqlite3"), timeout=10)
    connection.row_factory = sqlite3.Row
    try:
        connection.execute("""
            CREATE TABLE IF NOT EXISTS devices (
                device_id TEXT PRIMARY KEY,
                device_name TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                last_seen INTEGER NOT NULL,
                revoked_at INTEGER
            )
        """)
        connection.execute("""
            CREATE TABLE IF NOT EXISTS pairing_codes (
                code_hash TEXT PRIMARY KEY,
                created_at INTEGER NOT NULL,
                expires_at INTEGER NOT NULL,
                used_at INTEGER
            )
        """)
        connection.commit()
        yield connection
        connection.commit()
    except Exception:
        connection.rollback()
        raise
    finally:
        connection.close()

def register_device(device_id: str, device_name: str) -> None:
    now = int(time.time())
    with database_connection() as db:
        db.execute("""
            INSERT INTO devices(device_id, device_name, created_at, last_seen, revoked_at)
            VALUES (?, ?, ?, ?, NULL)
            ON CONFLICT(device_id) DO UPDATE SET
                device_name=excluded.device_name,
                last_seen=excluded.last_seen,
                revoked_at=NULL
        """, (device_id, device_name, now, now))


def device_is_active(device_id: str, device_name: str) -> bool:
    now = int(time.time())
    with database_connection() as db:
        row = db.execute(
            "SELECT revoked_at FROM devices WHERE device_id = ?", (device_id,)
        ).fetchone()
        if row is None:
            # Adopt tokens issued before the durable registry was introduced.
            db.execute(
                "INSERT INTO devices(device_id, device_name, created_at, last_seen) VALUES (?, ?, ?, ?)",
                (device_id, device_name or "Android device", now, now),
            )
            return True
        if row["revoked_at"] is not None:
            return False
        db.execute(
            "UPDATE devices SET last_seen = ? WHERE device_id = ?", (now, device_id)
        )
        return True


def create_pairing_code() -> tuple[str, int]:
    code = secrets.token_urlsafe(24)
    now = int(time.time())
    expires = now + 5 * 60
    digest = hashlib.sha256(code.encode("utf-8")).hexdigest()
    with database_connection() as db:
        db.execute("DELETE FROM pairing_codes WHERE expires_at < ? OR used_at IS NOT NULL", (now,))
        db.execute(
            "INSERT INTO pairing_codes(code_hash, created_at, expires_at) VALUES (?, ?, ?)",
            (digest, now, expires),
        )
    return code, expires


def consume_pairing_code(code: str) -> bool:
    if not code or len(code) > 128:
        return False
    now = int(time.time())
    digest = hashlib.sha256(code.encode("utf-8")).hexdigest()
    with database_connection() as db:
        cursor = db.execute("""
            UPDATE pairing_codes SET used_at = ?
            WHERE code_hash = ? AND used_at IS NULL AND expires_at >= ?
        """, (now, digest, now))
        return cursor.rowcount == 1


def issue_device_token(device_id: str, device_name: str) -> tuple[str, int]:
    now = int(time.time())
    expires = now + 90 * 24 * 60 * 60
    payload = {
        "iss": "freefall-gateway",
        "scope": "device",
        "sub": device_id,
        "name": device_name,
        "iat": now,
        "exp": expires,
    }
    encoded = b64url(json.dumps(payload, separators=(",", ":"), sort_keys=True).encode())
    signing_input = "ffdev1." + encoded
    signature = hmac.new(gateway_token().encode(), signing_input.encode(), "sha256").digest()
    return signing_input + "." + b64url(signature), expires


def valid_device_token(token: str) -> bool:
    if len(token) > 4096:
        return False
    parts = token.split(".")
    if len(parts) != 3 or parts[0] != "ffdev1":
        return False
    encoded = parts[1]
    signing_input = "ffdev1." + encoded
    try:
        expected = hmac.new(gateway_token().encode(), signing_input.encode(), "sha256").digest()
        supplied = base64.urlsafe_b64decode(parts[2] + "=" * (-len(parts[2]) % 4))
        if not hmac.compare_digest(expected, supplied):
            return False
        raw = base64.urlsafe_b64decode(encoded + "=" * (-len(encoded) % 4))
        payload = json.loads(raw)
        return (
            payload.get("iss") == "freefall-gateway"
            and payload.get("scope") == "device"
            and isinstance(payload.get("sub"), str)
            and 1 <= len(payload["sub"]) <= 64
            and isinstance(payload.get("exp"), int)
            and int(time.time()) < payload["exp"]
            and device_is_active(payload["sub"], str(payload.get("name", "Android device")))
        )
    except (ValueError, TypeError, KeyError, RuntimeError, sqlite3.Error, OSError):
        return False


def authorized(headers) -> bool:
    if master_authorized(headers):
        return True
    try:
        return valid_device_token(bearer_value(headers))
    except RuntimeError:
        return False


OWNER_PORTAL_HTML = """<!doctype html>
<html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Freefall Owner Portal</title>
<style>
body{margin:0;background:#0b0d12;color:#eef3fb;font:16px system-ui;padding:24px}
main{max-width:560px;margin:8vh auto;background:#151922;border:1px solid #283243;border-radius:20px;padding:24px}
h1{margin-top:0}p{color:#adb6c5;line-height:1.5}input,button{box-sizing:border-box;width:100%;padding:14px;border-radius:12px;margin:8px 0;background:#0e131b;color:#fff;border:1px solid #3a4658}
button{background:#294b78;border:0;font-weight:700}a{color:#9fc5ff;overflow-wrap:anywhere}pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#0e131b;padding:12px;border-radius:10px}
.small{font-size:12px;color:#8994a5}
</style>
<main><h1>Freefall Owner Portal</h1>
<p>Generate a one-time pairing link for this phone. The owner key is sent only to this gateway over HTTPS and is not saved by this page.</p>
<label for="key">Railway Gateway Owner Key</label>
<input id="key" type="password" autocomplete="current-password" placeholder="Enter owner key">
<button id="make">Generate one-time pairing link</button>
<p id="status" role="status"></p><div id="result" hidden><a id="open"></a><p class="small">This link expires in 5 minutes and works once.</p><button id="copy">Copy pairing link</button></div>
<hr><h2>Paired devices</h2><button id="refresh">Load device list</button><div id="devices"></div>
<script>
const key=document.getElementById('key'),status=document.getElementById('status'),result=document.getElementById('result'),link=document.getElementById('open'),devices=document.getElementById('devices');
const auth=()=>({Authorization:'Bearer '+key.value,'Content-Type':'application/json'});
document.getElementById('make').onclick=async()=>{
 status.textContent='Creating secure pairing link...';result.hidden=true;
 try{
  const r=await fetch('/api/pairing-codes',{method:'POST',headers:auth()});
  const d=await r.json();if(!r.ok)throw new Error(d.error||'Request failed');
  link.href=d.pairing_uri;link.textContent='Open Freefall and pair this phone';result.hidden=false;
  status.textContent='Pairing link created. Open it on the phone with Freefall installed.';
 }catch(e){status.textContent=e.message||'Could not create link.'}
};
document.getElementById('copy').onclick=async()=>{try{await navigator.clipboard.writeText(link.href);status.textContent='Link copied.'}catch(e){status.textContent='Tap the link above to open Freefall.'}};
async function loadDevices(){
 devices.textContent='Loading devices...';
 try{
  const r=await fetch('/api/devices',{headers:auth()});const d=await r.json();if(!r.ok)throw new Error(d.error||'Request failed');
  devices.replaceChildren();
  if(!d.devices.length){devices.textContent='No paired devices yet.';return}
  for(const item of d.devices){
   const card=document.createElement('section');card.style.cssText='border:1px solid #344054;border-radius:12px;padding:12px;margin:10px 0';
   const title=document.createElement('strong');title.textContent=item.device_name+' · '+item.device_id;
   const state=document.createElement('p');state.textContent=item.revoked_at?'Revoked':'Active';
   card.append(title,state);
   if(!item.revoked_at){
    const button=document.createElement('button');button.textContent='Revoke this device';
    button.onclick=async()=>{if(!confirm('Revoke this device now? Its saved token will stop working.'))return;
     const rr=await fetch('/api/devices/'+encodeURIComponent(item.device_id)+'/revoke',{method:'POST',headers:auth()});
     const dd=await rr.json();if(!rr.ok){status.textContent=dd.error||'Revoke failed';return}
     status.textContent='Device revoked.';loadDevices();
    };card.append(button);
   }
   devices.append(card);
  }
 }catch(e){devices.textContent=e.message||'Could not load devices.'}
}
document.getElementById('refresh').onclick=loadDevices;
</script></main></html>"""


async def health(_request):
    try:
        with database_connection() as db:
            row = db.execute("SELECT 1 AS ok").fetchone()
        if not row or int(row["ok"]) != 1:
            raise sqlite3.OperationalError("registry health query failed")
        registry = "cloudflare-d1" if os.environ.get("CLOUDFLARE_API_TOKEN") else "sqlite-local"
        return JSONResponse({
            "ok": True,
            "service": "freefall-android-gateway",
            "registry": registry,
        })
    except (RuntimeError, sqlite3.Error, OSError, KeyError, TypeError, ValueError) as exc:
        print(f"Device registry healthcheck failed: {type(exc).__name__}: {str(exc)[:220]}", flush=True)
        return JSONResponse({"ok": False, "error": "device registry unavailable"}, status_code=503)


async def create_pairing_code_route(request):
    if not master_authorized(request.headers):
        return JSONResponse({"error": "owner authorization required"}, status_code=401)
    try:
        code, expires = create_pairing_code()
        return JSONResponse({
            "pairing_code": code,
            "expires_at": expires,
            "expires_in_seconds": 300,
            "pairing_uri": "freefall://pair?code=" + code,
        })
    except (RuntimeError, sqlite3.Error, OSError):
        return JSONResponse({"error": "could not create pairing code"}, status_code=503)


async def pair_device(request):
    try:
        body = await request.json()
        code = str(body.get("pairing_code", ""))
        device_id = str(uuid.UUID(str(body.get("device_id", ""))))
        device_name = str(body.get("device_name", "Android device")).strip()
        if not device_name or len(device_name) > 64 or any(ord(c) < 32 for c in device_name):
            return JSONResponse({"error": "invalid device name"}, status_code=400)
        if not consume_pairing_code(code):
            return JSONResponse({"error": "pairing link is invalid, expired, or already used"}, status_code=401)
        register_device(device_id, device_name)
        token, expires = issue_device_token(device_id, device_name)
        return JSONResponse({
            "device_token": token,
            "device_id": device_id,
            "device_name": device_name,
            "expires_at": expires,
            "expires_in_days": 90
        })
    except (ValueError, TypeError, AttributeError):
        return JSONResponse({"error": "invalid pairing request"}, status_code=400)
    except (RuntimeError, sqlite3.Error, OSError):
        return JSONResponse({"error": "gateway storage or authentication is not configured"}, status_code=503)


async def list_devices(request):
    if not master_authorized(request.headers):
        return JSONResponse({"error": "owner authorization required"}, status_code=401)
    try:
        with database_connection() as db:
            rows = db.execute("""
                SELECT device_id, device_name, created_at, last_seen, revoked_at
                FROM devices ORDER BY created_at DESC
            """).fetchall()
        return JSONResponse({"devices": [dict(row) for row in rows]})
    except (sqlite3.Error, OSError):
        return JSONResponse({"error": "device registry unavailable"}, status_code=503)


async def revoke_device(request):
    if not master_authorized(request.headers):
        return JSONResponse({"error": "owner authorization required"}, status_code=401)
    try:
        device_id = str(uuid.UUID(request.path_params.get("device_id", "")))
        now = int(time.time())
        with database_connection() as db:
            cursor = db.execute(
                "UPDATE devices SET revoked_at = ? WHERE device_id = ? AND revoked_at IS NULL",
                (now, device_id),
            )
        if cursor.rowcount == 0:
            return JSONResponse({"error": "device not found or already revoked"}, status_code=404)
        return JSONResponse({"ok": True, "device_id": device_id, "revoked_at": now})
    except (ValueError, TypeError):
        return JSONResponse({"error": "invalid device id"}, status_code=400)
    except (sqlite3.Error, OSError):
        return JSONResponse({"error": "device registry unavailable"}, status_code=503)


async def owner_portal(_request):
    return HTMLResponse(OWNER_PORTAL_HTML)


async def providers(request):
    try:
        if not authorized(request.headers):
            return JSONResponse({"error": "unauthorized"}, status_code=401)
        return JSONResponse({"providers": allowed_providers()})
    except RuntimeError:
        return JSONResponse({"error": "gateway authentication is not configured"}, status_code=503)


def reserve_local_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


async def wait_for_brain(process: subprocess.Popen, port: int) -> None:
    for _ in range(120):
        if process.poll() is not None:
            raise RuntimeError("Freefall brain exited during startup")
        try:
            _reader, writer = await asyncio.wait_for(
                asyncio.open_connection("127.0.0.1", port), timeout=0.25
            )
            writer.close()
            await writer.wait_closed()
            return
        except (OSError, TimeoutError):
            await asyncio.sleep(0.25)
    raise RuntimeError("Freefall brain did not start listening in time")


def brain_environment(provider: str, home: Path) -> dict[str, str]:
    # Only pass the provider's documented key families and optional base URLs.
    # Gateway credentials and unrelated hosting secrets are not inherited.
    env = {
        "PATH": os.environ.get("PATH", "/usr/local/bin:/usr/bin:/bin"),
        "HOME": str(home),
        "PYTHONUNBUFFERED": "1",
        # Load the startup hook only in the isolated Freefall child process.
        "PYTHONPATH": "/app/gateway",
        "FREEFALL_GEMINI_FALLBACK_MODEL": os.environ.get(
            "FREEFALL_GEMINI_FALLBACK_MODEL", "gemini-3.5-flash-lite"
        ),
        "FREEFALL_PROVIDER": provider,
        "FREEFALL_DECIDER": os.environ.get("FREEFALL_DECIDER", f"structured:{provider}"),
    }
    # Match Freefall's DEFAULT_KEY_ENVS and FREEFALL_<VENDOR>_BASE_URL
    # conventions exactly. Never inherit the gateway token or unrelated secrets.
    provider_key_names = {
        "OPENAI_API_KEY",
        "ANTHROPIC_API_KEY", "CLAUDE_API_KEY",
        "GEMINI_API_KEY", "GOOGLE_API_KEY",
        "OPENROUTER_API_KEY",
        "DEEPSEEK_API_KEY",
        "AI_GATEWAY_API_KEY",
        "OPENAI_COMPATIBLE_API_KEY",
        "OLLAMA_API_KEY",
        "DEEPGRAM_API_KEY",
        "TYPESAFE_API_KEY",
        "DASHSCOPE_API_KEY",
        "FREEFALL_DEXTER_KEY",
    }
    provider_base_url_names = {
        "FREEFALL_OPENAI_BASE_URL",
        "FREEFALL_ANTHROPIC_BASE_URL",
        "FREEFALL_GEMINI_BASE_URL",
        "FREEFALL_OPENROUTER_BASE_URL",
        "FREEFALL_DEEPSEEK_BASE_URL",
        "FREEFALL_VERCEL_BASE_URL",
        "FREEFALL_OPENAI_COMPATIBLE_BASE_URL",
        "FREEFALL_OLLAMA_BASE_URL",
        "FREEFALL_LMSTUDIO_BASE_URL",
        "FREEFALL_VLLM_BASE_URL",
    }
    for name in provider_key_names | provider_base_url_names:
        value = os.environ.get(name)
        if value:
            env[name] = value
    return env


def prepare_brain_home(home: Path) -> None:
    """Create an isolated Freefall config for an authenticated gateway session."""
    config_dir = home / ".config" / "freefall"
    config_dir.mkdir(parents=True, exist_ok=True)
    config_file = config_dir / "config.toml"
    # A paired device may request Drive only by sending drive_consent=true.
    # The brain is loopback-only and has no unauthenticated external client.
    config_file.write_text("drive_allowed = true\n", encoding="utf-8")
    os.chmod(config_file, 0o600)


async def launch_brain(provider: str) -> tuple[subprocess.Popen, int]:
    executable = shutil.which("freefall")
    if not executable:
        raise RuntimeError("Freefall executable is not installed")
    port = reserve_local_port()
    data_root = Path(os.environ.get("FREEFALL_GATEWAY_DATA", "/data"))
    home = data_root / "brains" / secrets.token_hex(12)
    home.mkdir(parents=True, exist_ok=True)
    # This brain is reachable only through the authenticated gateway. Permit
    # Drive requests at the brain layer, but only when the paired Android
    # client explicitly asks for drive mode and sends drive_consent=true.
    # Freefall otherwise defaults drive_allowed=False for non-owner clients,
    # which rejects session.create before the gateway can establish a session.
    prepare_brain_home(home)
    command = [
        executable, "serve",
        "--host", "127.0.0.1",
        "--port", str(port),
        "--provider", provider,
        "--decider", os.environ.get("FREEFALL_DECIDER", f"structured:{provider}"),
        "--only-named-hosted",
    ]
    process = subprocess.Popen(
        command,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        # Freefall writes scrubbed planner/provider diagnostics to stderr.
        # Forward them to Railway logs instead of silently discarding the
        # only evidence when a task remains in Thinking.
        stderr=None,
        env=brain_environment(provider, home),
        close_fds=True,
    )
    try:
        await wait_for_brain(process, port)
        return process, port
    except Exception:
        with suppress(Exception):
            process.terminate()
            await asyncio.to_thread(process.wait, 3)
        if process.poll() is None:
            process.kill()
            await asyncio.to_thread(process.wait)
        raise


async def stop_brain(process: subprocess.Popen) -> None:
    if process.poll() is not None:
        return
    process.terminate()
    try:
        await asyncio.wait_for(asyncio.to_thread(process.wait, 4), timeout=5)
    except TimeoutError:
        process.kill()
        await asyncio.to_thread(process.wait)


MAX_SESSIONS = max(1, int(os.environ.get("FREEFALL_MAX_SESSIONS", "3")))
SESSION_LIMIT = asyncio.Semaphore(MAX_SESSIONS)


async def session(websocket: WebSocket):
    try:
        if not authorized(websocket.headers):
            await websocket.close(code=4401, reason="Unauthorized")
            return
        choices = allowed_providers()
    except RuntimeError:
        await websocket.close(code=1011, reason="Gateway configuration error")
        return

    selected = websocket.query_params.get("provider", "")
    if selected not in choices:
        await websocket.close(code=4403, reason="Provider is not enabled on this gateway")
        return

    await websocket.accept()
    process = None
    try:
        async with SESSION_LIMIT:
            process, port = await launch_brain(selected)
            async with ws_connect(
                f"ws://127.0.0.1:{port}/v1/session",
                max_size=8 << 20,
                ping_interval=20,
                open_timeout=12,
            ) as brain:
                async def brain_to_phone():
                    async for message in brain:
                        if isinstance(message, str):
                            # Log protocol metadata only. Never log user text, images,
                            # credentials, or screen contents.
                            try:
                                outgoing = json.loads(message)
                                event_type = str(outgoing.get("type", "unknown"))[:48]
                                event_data = outgoing.get("data") or {}
                                detail = ""
                                if event_type == "computer.commands":
                                    cmds = event_data.get("cmds") or []
                                    detail = f" commands={len(cmds)}"
                                elif event_type == "error":
                                    detail = f" code={str(event_data.get('code', ''))[:48]}"
                                elif event_type == "task.updated":
                                    detail = f" state={str(event_data.get('state', ''))[:24]}"
                                print(f"Freefall->Android event={event_type}{detail}", flush=True)
                            except Exception:
                                print("Freefall->Android event=unparsed_text", flush=True)
                            await websocket.send_text(message)
                        else:
                            print(f"Freefall->Android event=binary bytes={len(message)}", flush=True)
                            await websocket.send_bytes(message)

                phone_disconnected = asyncio.Event()

                async def phone_to_brain():
                    while True:
                        event = await websocket.receive()
                        if event["type"] == "websocket.disconnect":
                            phone_disconnected.set()
                            print("Android->Freefall event=disconnect", flush=True)
                            return
                        if event.get("text") is not None:
                            raw = event["text"]
                            try:
                                incoming = json.loads(raw)
                                event_type = str(incoming.get("type", "unknown"))[:48]
                                event_data = incoming.get("data") or {}
                                detail = ""
                                if event_type == "input.text.append":
                                    detail = f" text_chars={len(str(event_data.get('text', '')))}"
                                elif event_type == "computer.command.results":
                                    results = event_data.get("results") or []
                                    detail = f" results={len(results)}"
                                elif event_type == "media.frame.meta":
                                    detail = f" frame_seq={event_data.get('seq', 'unknown')}"
                                print(f"Android->Freefall event={event_type}{detail}", flush=True)
                            except Exception:
                                print("Android->Freefall event=unparsed_text", flush=True)
                            await brain.send(raw)
                        elif event.get("bytes") is not None:
                            raw_bytes = event["bytes"]
                            print(f"Android->Freefall event=binary bytes={len(raw_bytes)}", flush=True)
                            await brain.send(raw_bytes)

                phone_task = asyncio.create_task(phone_to_brain())
                brain_task = asyncio.create_task(brain_to_phone())
                done, pending = await asyncio.wait(
                    {phone_task, brain_task},
                    return_when=asyncio.FIRST_COMPLETED,
                )
                for task in pending:
                    task.cancel()
                await asyncio.gather(*pending, return_exceptions=True)

                if not phone_disconnected.is_set():
                    if brain_task in done:
                        try:
                            brain_task.result()
                        except WebSocketDisconnect:
                            raise RuntimeError("Freefall brain disconnected unexpectedly") from None
                        except Exception as exc:
                            raise RuntimeError(
                                f"Freefall brain transport failed ({type(exc).__name__})"
                            ) from None
                        raise RuntimeError(
                            "Freefall brain closed the session unexpectedly "
                            f"(close_code={getattr(brain, 'close_code', None)}, "
                            f"close_reason={str(getattr(brain, 'close_reason', '') or '')[:160]})"
                        )
                    if phone_task in done:
                        try:
                            phone_task.result()
                        except WebSocketDisconnect:
                            pass
                        except Exception as exc:
                            raise RuntimeError(
                                f"Android client transport failed ({type(exc).__name__})"
                            ) from None
                        raise RuntimeError("Android client transport closed unexpectedly")
    except WebSocketDisconnect:
        pass
    except Exception as exc:
        error_type = type(exc).__name__
        safe_detail = str(exc)
        safe_detail = safe_detail.replace(os.environ.get("GEMINI_API_KEY", "__no_key__"), "[redacted]")
        safe_detail = safe_detail.replace(os.environ.get("GOOGLE_API_KEY", "__no_key__"), "[redacted]")
        safe_detail = safe_detail.replace(os.environ.get("FREEFALL_GATEWAY_TOKEN", "__no_token__"), "[redacted]")
        print(f"Freefall session failed: {error_type}: {safe_detail[:240]}", flush=True)
        error_event = {
            "type": "error",
            "id": str(uuid.uuid4()),
            "session": None,
            "ts": time.time(),
            "data": {
                "code": "gateway_session_failed",
                "message": (
                    "The gateway could not establish a working Freefall brain session. "
                    f"Failure type: {error_type}. Check the Railway gateway logs and provider configuration."
                ),
            },
        }
        with suppress(Exception):
            await websocket.send_text(json.dumps(error_event))
        with suppress(Exception):
            await websocket.close(code=1011, reason="Gateway session failed")
    finally:
        if process is not None:
            await stop_brain(process)


LIVE_SESSION_LIMIT = asyncio.Semaphore(max(1, int(os.environ.get("FREEFALL_LIVE_MAX_SESSIONS", "2"))))


async def live_session(websocket: WebSocket):
    """Authenticated, server-side Gemini Live WebSocket proxy.

    The Gemini API key never reaches the Android client. Only paired devices
    can open this route. Audio remains a transient stream and is not written
    to the gateway registry or local disk.
    """
    try:
        if not authorized(websocket.headers):
            await websocket.close(code=4401, reason="Unauthorized")
            return
    except RuntimeError:
        await websocket.close(code=1011, reason="Gateway authentication is not configured")
        return

    api_key = os.environ.get("GEMINI_API_KEY") or os.environ.get("GOOGLE_API_KEY") or ""
    if len(api_key) < 20:
        await websocket.close(code=1013, reason="Gemini Live API key is not configured")
        return

    await websocket.accept()
    try:
        async with LIVE_SESSION_LIMIT:
            upstream_url = (
                "wss://generativelanguage.googleapis.com/ws/"
                "google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
                "?key=" + quote(api_key, safe="")
            )
            async with ws_connect(
                upstream_url,
                max_size=8 << 20,
                ping_interval=20,
                open_timeout=30,
                close_timeout=5,
            ) as live:
                print("Gemini Live upstream WebSocket connected", flush=True)
                async def phone_to_gemini():
                    while True:
                        event = await websocket.receive()
                        if event["type"] == "websocket.disconnect":
                            return
                        if event.get("text") is not None:
                            raw_text = event["text"]
                            try:
                                outgoing = json.loads(raw_text)
                                if "setup" in outgoing:
                                    print("Android->Gemini Live event=setup", flush=True)
                                elif "realtimeInput" in outgoing:
                                    audio = (outgoing.get("realtimeInput") or {}).get("audio") or {}
                                    print(f"Android->Gemini Live event=audio chars={len(str(audio.get('data', '')))}", flush=True)
                                elif "toolResponse" in outgoing:
                                    print("Android->Gemini Live event=toolResponse", flush=True)
                            except (ValueError, TypeError):
                                print("Android->Gemini Live event=unparsed", flush=True)
                            await live.send(raw_text)
                        elif event.get("bytes") is not None:
                            await live.send(event["bytes"])

                async def gemini_to_phone():
                    setup_complete = False
                    try:
                        async for message in live:
                            if isinstance(message, str):
                                try:
                                    payload = json.loads(message)
                                    if "setupComplete" in payload:
                                        setup_complete = True
                                        print("Gemini->Android event=setupComplete", flush=True)
                                    elif "error" in payload:
                                        error = payload.get("error") or {}
                                        print(f"Gemini->Android event=error code={str(error.get('code', 'unknown'))[:48]}", flush=True)
                                    elif "toolCall" in payload:
                                        calls = (payload.get("toolCall") or {}).get("functionCalls") or []
                                        print(f"Gemini->Android event=toolCall count={len(calls)}", flush=True)
                                    elif "serverContent" in payload:
                                        content = payload.get("serverContent") or {}
                                        parts = (content.get("modelTurn") or {}).get("parts") or []
                                        audio_parts = sum(1 for part in parts if isinstance(part, dict) and "inlineData" in part)
                                        print(f"Gemini->Android event=serverContent audio_parts={audio_parts} turn_complete={bool(content.get('turnComplete'))}", flush=True)
                                except (ValueError, TypeError):
                                    print("Gemini->Android event=unparsed", flush=True)
                                await websocket.send_text(message)
                            else:
                                await websocket.send_bytes(message)
                        if not setup_complete:
                            code = getattr(live, "close_code", None)
                            reason = str(getattr(live, "close_reason", "") or "")
                            detail = f"Gemini Live upstream closed before setupComplete (code {code or 'unknown'})."
                            if reason:
                                detail += " " + reason[:180]
                            with suppress(Exception):
                                await websocket.send_json({"gatewayError": {"message": detail, "status": int(code) if isinstance(code, int) else 0}})
                    except WebSocketDisconnect:
                        raise
                    except Exception as exc:
                        # Upstream closes (for example INVALID_ARGUMENT 1007)
                        # must reach Android. Never include the upstream URL,
                        # which contains the API key.
                        received = getattr(exc, "rcvd", None)
                        close_code = getattr(received, "code", None)
                        close_reason = str(getattr(received, "reason", "") or "")
                        detail = f"Gemini Live upstream closed (code {close_code or 'unknown'})."
                        if close_reason:
                            detail += " " + close_reason[:180]
                        with suppress(Exception):
                            await websocket.send_json({
                                "gatewayError": {
                                    "message": detail,
                                    "status": int(close_code) if isinstance(close_code, int) else 0,
                                }
                            })

                tasks = {
                    asyncio.create_task(phone_to_gemini()),
                    asyncio.create_task(gemini_to_phone()),
                }
                done, pending = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
                for task in pending:
                    task.cancel()
                await asyncio.gather(*pending, return_exceptions=True)
                for task in done:
                    with suppress(WebSocketDisconnect, Exception):
                        task.result()
    except WebSocketDisconnect:
        pass
    except Exception as exc:
        # Never log the exception string here: upstream WebSocket errors can
        # contain the Gemini API URL, including its query-string credential.
        error_type = type(exc).__name__
        print(f"Gemini Live upstream connection failed: {error_type}", flush=True)
        response = getattr(exc, "response", None)
        status_code = getattr(response, "status_code", None)
        reason = getattr(response, "reason_phrase", None) or getattr(response, "reason", None)
        if reason:
            print(f"Gemini Live handshake detail: HTTP {status_code or 'unknown'} {str(reason)[:120]}", flush=True)
        if status_code:
            message = f"Gemini Live provider rejected the connection (HTTP {status_code}). Check the Live model access and server-side API key."
        elif error_type in {"InvalidURI", "InvalidHandshake", "InvalidStatus"}:
            message = "Gemini Live provider rejected the WebSocket handshake. Check the Live model and API configuration."
        else:
            message = "Railway could not reach the Gemini Live provider. Check the gateway network and try again."
        with suppress(Exception):
            await websocket.send_json({"gatewayError": {"message": message, "status": status_code or 0}})
        with suppress(Exception):
            await websocket.close(code=1011, reason="Gemini Live upstream connection failed")


app = Starlette(routes=[
    Route("/healthz", health, methods=["GET"]),
    Route("/owner", owner_portal, methods=["GET"]),
    Route("/api/providers", providers, methods=["GET"]),
    Route("/api/pairing-codes", create_pairing_code_route, methods=["POST"]),
    Route("/api/pair", pair_device, methods=["POST"]),
    Route("/api/devices", list_devices, methods=["GET"]),
    Route("/api/devices/{device_id}/revoke", revoke_device, methods=["POST"]),
    WebSocketRoute("/v1/session", session),
    WebSocketRoute("/v1/live", live_session),
])
