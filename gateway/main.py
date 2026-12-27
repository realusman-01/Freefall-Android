from __future__ import annotations

import asyncio
import hmac
import os
import secrets
import shutil
import socket
import subprocess
from contextlib import suppress
from pathlib import Path

from starlette.applications import Starlette
from starlette.responses import JSONResponse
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


def authorized(headers) -> bool:
    supplied = headers.get("authorization", "")
    expected = "Bearer " + gateway_token()
    return hmac.compare_digest(supplied.encode(), expected.encode())


async def health(_request):
    return JSONResponse({"ok": True, "service": "freefall-android-gateway"})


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
        "FREEFALL_PROVIDER": provider,
        "FREEFALL_DECIDER": os.environ.get("FREEFALL_DECIDER", "local"),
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


async def launch_brain(provider: str) -> tuple[subprocess.Popen, int]:
    executable = shutil.which("freefall")
    if not executable:
        raise RuntimeError("Freefall executable is not installed")
    port = reserve_local_port()
    data_root = Path(os.environ.get("FREEFALL_GATEWAY_DATA", "/data"))
    home = data_root / "brains" / secrets.token_hex(12)
    home.mkdir(parents=True, exist_ok=True)
    command = [
        executable, "serve",
        "--host", "127.0.0.1",
        "--port", str(port),
        "--provider", provider,
        "--decider", os.environ.get("FREEFALL_DECIDER", "local"),
        "--only-named-hosted",
    ]
    process = subprocess.Popen(
        command,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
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
                async def phone_to_brain():
                    while True:
                        event = await websocket.receive()
                        if event["type"] == "websocket.disconnect":
                            return
                        if event.get("text") is not None:
                            await brain.send(event["text"])
                        elif event.get("bytes") is not None:
                            await brain.send(event["bytes"])

                async def brain_to_phone():
                    async for message in brain:
                        if isinstance(message, str):
                            await websocket.send_text(message)
                        else:
                            await websocket.send_bytes(message)

                tasks = {
                    asyncio.create_task(phone_to_brain()),
                    asyncio.create_task(brain_to_phone()),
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
    except Exception:
        with suppress(Exception):
            await websocket.close(code=1011, reason="Gateway session failed")
    finally:
        if process is not None:
            await stop_brain(process)


app = Starlette(routes=[
    Route("/healthz", health, methods=["GET"]),
    Route("/api/providers", providers, methods=["GET"]),
    WebSocketRoute("/v1/session", session),
])
