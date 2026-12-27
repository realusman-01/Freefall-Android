from __future__ import annotations

import asyncio
import hmac
import os
import shutil
import socket
import subprocess
from contextlib import suppress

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
    raw = os.environ.get("FREEFALL_ALLOWED_PROVIDERS", "fake:demo")
    items = [item.strip() for item in raw.split(",") if item.strip()]
    if not items or any(len(item) > 240 or "\n" in item or "\r" in item for item in items):
        raise RuntimeError("FREEFALL_ALLOWED_PROVIDERS is invalid")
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
    except RuntimeError as exc:
        return JSONResponse({"error": str(exc)}, status_code=503)


def reserve_local_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as sock:
        sock.bind(("127.0.0.1", 0))
        return int(sock.getsockname()[1])


async def wait_for_brain(process: subprocess.Popen, port: int) -> None:
    for _ in range(80):
        if process.poll() is not None:
            raise RuntimeError("Freefall brain exited during startup")
        try:
            reader, writer = await asyncio.wait_for(
                asyncio.open_connection("127.0.0.1", port), timeout=0.25
            )
            writer.close()
            await writer.wait_closed()
            return
        except (OSError, TimeoutError):
            await asyncio.sleep(0.125)
    raise RuntimeError("Freefall brain did not start listening in time")


async def launch_brain(provider: str) -> tuple[subprocess.Popen, int]:
    executable = shutil.which("freefall")
    if not executable:
        raise RuntimeError("Freefall executable is not installed")
    port = reserve_local_port()
    decider = os.environ.get("FREEFALL_DECIDER", "local")
    command = [
        executable, "serve",
        "--host", "127.0.0.1",
        "--port", str(port),
        "--provider", provider,
        "--decider", decider,
    ]
    process = subprocess.Popen(
        command,
        stdin=subprocess.DEVNULL,
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
        env=os.environ.copy(),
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


async def session(websocket: WebSocket):
    try:
        if not authorized(websocket.headers):
            await websocket.close(code=4401, reason="Unauthorized")
            return
        choices = allowed_providers()
    except RuntimeError:
        await websocket.close(code=1011, reason="Gateway configuration error")
        return

    selected = websocket.query_params.get("provider", choices[0])
    if selected not in choices:
        await websocket.close(code=4403, reason="Provider is not enabled on this gateway")
        return

    process = None
    try:
        process, port = await launch_brain(selected)
        async with ws_connect(
            f"ws://127.0.0.1:{port}/v1/session",
            max_size=8 << 20,
            ping_interval=None,
        ) as brain:
            await websocket.accept()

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
