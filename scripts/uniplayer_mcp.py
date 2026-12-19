#!/usr/bin/env python3
"""
Servidor MCP (Model Context Protocol) local por stdio para conectar el agente
directamente con la app UniPlayerPlus en http://127.0.0.1:17420.

Uso manual de prueba:
  python3 /root/UnityLauncher/scripts/uniplayer_mcp.py
"""

import json
import os
import sys
import urllib.error
import urllib.parse
import urllib.request

BASE_URL = os.environ.get("UNIPLAYER_DEBUG_URL", "http://127.0.0.1:17420")

TOOLS = [
    {
        "name": "uniplayer_status",
        "description": "Obtiene el estado en vivo de la sesión (X11, VirGL, PulseAudio e hilos en /proc).",
        "inputSchema": {"type": "object", "properties": {}, "required": []},
    },
    {
        "name": "uniplayer_logs",
        "description": "Lee las últimas N líneas del log en tiempo real de UniPlayerPlus.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "tail": {
                    "type": "integer",
                    "description": "Cantidad de líneas recientes a devolver (1-1000, por defecto 120).",
                    "default": 120,
                }
            },
            "required": [],
        },
    },
    {
        "name": "uniplayer_stop",
        "description": "Detiene la sesión de juego activa en UniPlayerPlus.",
        "inputSchema": {"type": "object", "properties": {}, "required": []},
    },
    {
        "name": "uniplayer_click",
        "description": "Envía un clic en coordenadas normalizadas (0.0 a 1.0) al juego activo.",
        "inputSchema": {
            "type": "object",
            "properties": {
                "x": {"type": "number", "description": "Coordenada X normalizada (0..1).", "default": 0.5},
                "y": {"type": "number", "description": "Coordenada Y normalizada (0..1).", "default": 0.5},
                "button": {
                    "type": "string",
                    "description": "LEFT_CLICK, RIGHT_CLICK o MIDDLE_CLICK.",
                    "default": "LEFT_CLICK",
                },
            },
            "required": [],
        },
    },
    {
        "name": "uniplayer_key",
        "description": "Envía una pulsación de tecla (ENTER, ESC, SPACE, UP, DOWN, LEFT, RIGHT, etc.).",
        "inputSchema": {
            "type": "object",
            "properties": {
                "key": {"type": "string", "description": "Nombre de la tecla.", "default": "ENTER"}
            },
            "required": ["key"],
        },
    },
]


def http_get_json(path: str) -> dict:
    url = f"{BASE_URL}{path}"
    req = urllib.request.Request(url, method="GET")
    with urllib.request.urlopen(req, timeout=4.0) as resp:
        return json.loads(resp.read().decode("utf-8"))


def handle_tool_call(name: str, args: dict) -> str:
    try:
        if name == "uniplayer_status":
            data = http_get_json("/status")
            return json.dumps(data, indent=2, ensure_ascii=False)
        if name == "uniplayer_logs":
            tail = int(args.get("tail", 120))
            data = http_get_json(f"/logs?tail={tail}")
            lines = data.get("lines", [])
            header = f"state={data.get('state')} total={data.get('total')} showing={len(lines)}\n"
            return header + "\n".join(lines)
        if name == "uniplayer_stop":
            data = http_get_json("/stop")
            return json.dumps(data, ensure_ascii=False)
        if name == "uniplayer_click":
            x = float(args.get("x", 0.5))
            y = float(args.get("y", 0.5))
            btn = urllib.parse.quote(str(args.get("button", "LEFT_CLICK")))
            data = http_get_json(f"/input/click?x={x}&y={y}&button={btn}")
            return json.dumps(data, ensure_ascii=False)
        if name == "uniplayer_key":
            key = urllib.parse.quote(str(args.get("key", "ENTER")))
            data = http_get_json(f"/input/key?key={key}")
            return json.dumps(data, ensure_ascii=False)
        return f"Herramienta desconocida: {name}"
    except urllib.error.URLError as exc:
        return (
            f"No se pudo conectar con UniPlayerPlus en {BASE_URL} ({exc}). "
            "Asegúrate de que la app esté abierta en el teléfono."
        )
    except Exception as exc:
        return f"Error ejecutando {name}: {exc}"


def write_msg(msg: dict) -> None:
    sys.stdout.write(json.dumps(msg, ensure_ascii=False) + "\n")
    sys.stdout.flush()


def main() -> None:
    for raw_line in sys.stdin:
        line = raw_line.strip()
        if not line:
            continue
        try:
            req = json.loads(line)
        except json.JSONDecodeError:
            continue

        req_id = req.get("id")
        method = req.get("method", "")
        params = req.get("params") or {}

        if method == "initialize":
            write_msg(
                {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {
                        "protocolVersion": "2024-11-05",
                        "capabilities": {"tools": {}},
                        "serverInfo": {"name": "uniplayer-local", "version": "1.0.0"},
                    },
                }
            )
        elif method == "notifications/initialized":
            continue
        elif method == "ping":
            write_msg({"jsonrpc": "2.0", "id": req_id, "result": {}})
        elif method == "tools/list":
            write_msg({"jsonrpc": "2.0", "id": req_id, "result": {"tools": TOOLS}})
        elif method == "tools/call":
            name = params.get("name", "")
            args = params.get("arguments") or {}
            text = handle_tool_call(name, args)
            write_msg(
                {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "result": {"content": [{"type": "text", "text": text}]},
                }
            )
        elif req_id is not None:
            write_msg(
                {
                    "jsonrpc": "2.0",
                    "id": req_id,
                    "error": {"code": -32601, "message": f"Method not found: {method}"},
                }
            )


if __name__ == "__main__":
    main()
