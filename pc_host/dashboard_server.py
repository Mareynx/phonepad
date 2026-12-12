"""Tornado 6.2 HTTP + WebSocket dashboard server for PhonePad PC Host.

Implements every HTTP and WebSocket endpoint defined in PROTOCOL_CONTRACT.md.
Compatible with Python 3.7+.
"""

import ipaddress
import json
import logging
import os
import socket
import time
from typing import Any, Dict, List, Optional, Set, Tuple

import psutil
import tornado.ioloop
import tornado.web
import tornado.websocket

from .layout_store import LayoutStore
from .qr_svg import generate_qr_svg
from .slot_manager import SlotManager

LOGGER = logging.getLogger("phonepad.dashboard")

_VIRTUAL_ADAPTER_KEYWORDS = (
    "vethernet",
    "hyper-v",
    "wsl",
    "virtual",
    "vmware",
    "vbox",
    "virtualbox",
    "docker",
    "loopback",
    "tailscale",
    "zerotier",
    "hamachi",
    "vpn",
    "wireguard",
    "bluetooth",
    "isatap",
    "teredo",
    "npcap",
)

_PREFERRED_ADAPTER_KEYWORDS = (
    "wi-fi",
    "wifi",
    "wlan",
    "wireless",
    "ethernet",
    "lan",
)

_PLACEHOLDER_HTML = """<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <title>PhonePad DS4 Host</title>
  <style>
    body { background:#111214; color:#EAECEF; font-family: system-ui, sans-serif; padding: 32px; }
    code { color:#FF5722; }
  </style>
</head>
<body>
  <h1>PhonePad DS4 Host Backend Running</h1>
  <p>Dashboard frontend (<code>pc_host/static/index.html</code>) has not been installed yet.</p>
  <p>Inspect live JSON status at <a href="/api/status" style="color:#2DD4BF">/api/status</a>.</p>
</body>
</html>
"""


def _get_default_outbound_ip() -> Optional[str]:
    """Determine the preferred local IPv4 via a non-transmitting UDP route probe."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.connect(("8.8.8.8", 80))
        ip = sock.getsockname()[0]
        if ip and not ip.startswith("127."):
            return ip
    except OSError:
        return None
    finally:
        sock.close()
    return None


def _is_rfc1918_private(ip_str: str) -> bool:
    try:
        addr = ipaddress.IPv4Address(ip_str)
        return addr.is_private and not addr.is_loopback and not addr.is_link_local
    except ValueError:
        return False


def discover_local_ips() -> Tuple[List[Dict[str, Any]], str]:
    """Enumerate local IPv4 addresses, prioritizing real Wi-Fi/Ethernet LAN adapters."""
    outbound_ip = _get_default_outbound_ip()
    scored = []  # type: List[Tuple[int, str, str]]
    seen_ips = set()  # type: Set[str]

    try:
        if_addrs = psutil.net_if_addrs()
        if_stats = psutil.net_if_stats()
    except Exception:
        if_addrs = {}
        if_stats = {}

    for if_name, addrs in if_addrs.items():
        stats = if_stats.get(if_name)
        if stats is not None and not stats.isup:
            continue
        lower_name = if_name.lower()
        is_virtual = any(kw in lower_name for kw in _VIRTUAL_ADAPTER_KEYWORDS)
        is_preferred_iface = any(kw in lower_name for kw in _PREFERRED_ADAPTER_KEYWORDS)

        for addr in addrs:
            if addr.family != socket.AF_INET:
                continue
            ip = addr.address
            if not ip or ip in seen_ips:
                continue
            if ip.startswith("127.") or ip.startswith("169.254.") or ip == "0.0.0.0":
                continue

            seen_ips.add(ip)
            score = 0
            if _is_rfc1918_private(ip):
                score += 40
            if ip.startswith("192.168."):
                score += 20
            elif ip.startswith("10."):
                score += 15
            elif ip.startswith("172."):
                score += 10
            if is_preferred_iface:
                score += 30
            if "wi-fi" in lower_name or "wifi" in lower_name or "wlan" in lower_name:
                score += 10
            if is_virtual:
                score -= 80
            if outbound_ip and ip == outbound_ip:
                score += 50

            scored.append((score, ip, if_name))

    if not scored and outbound_ip:
        scored.append((50, outbound_ip, "LAN"))

    if not scored:
        return ([{"ip": "127.0.0.1", "label": "Localhost", "preferred": True}], "127.0.0.1")

    scored.sort(key=lambda item: (-item[0], item[1]))
    results = []  # type: List[Dict[str, Any]]
    for idx, (_score, ip, label) in enumerate(scored):
        results.append(
            {
                "ip": ip,
                "label": label,
                "preferred": idx == 0,
            }
        )
    return results, results[0]["ip"]


class DashboardContext:
    """Shared runtime state injected into Tornado request and WebSocket handlers."""

    def __init__(
        self,
        slot_manager: SlotManager,
        host_name: Optional[str] = None,
        udp_port: int = 42420,
        discovery_port: int = 42421,
        http_port: int = 8080,
        vigem_ready: bool = False,
        vigem_mode: str = "mock",
        vigem_error: Optional[str] = None,
        static_dir: Optional[str] = None,
        apk_path: Optional[str] = None,
        layout_store: Optional[LayoutStore] = None,
    ) -> None:
        pkg_dir = os.path.dirname(os.path.abspath(__file__))
        self.slot_manager = slot_manager
        self.host_name = host_name or socket.gethostname()
        self.udp_port = int(udp_port)
        self.discovery_port = int(discovery_port)
        self.http_port = int(http_port)
        self.vigem_ready = bool(vigem_ready)
        self.vigem_mode = str(vigem_mode)
        self.vigem_error = vigem_error
        self.static_dir = static_dir or os.path.join(pkg_dir, "static")
        self.apk_path = apk_path or os.path.join(pkg_dir, "apk", "phonepad.apk")
        if layout_store is None:
            layouts_dir = os.path.join(pkg_dir, "layouts")
            self.layout_store = LayoutStore(
                layouts_dir=layouts_dir,
                on_change=slot_manager.push_layout_update,
            )
        else:
            self.layout_store = layout_store
        if getattr(slot_manager, "_layout_rev_provider", None) is None:
            slot_manager.set_layout_rev_provider(self.layout_store.get_rev)
        self.ws_clients = set()  # type: Set[TelemetryWebSocketHandler]

    def get_apk_info(self) -> Tuple[bool, int]:
        try:
            if os.path.isfile(self.apk_path):
                size = os.path.getsize(self.apk_path)
                if size > 0:
                    return (True, int(size))
        except OSError:
            pass
        return (False, 0)

    def build_status_payload(self) -> Dict[str, Any]:
        apk_available, apk_size = self.get_apk_info()
        ips, selected_ip = discover_local_ips()
        active_layout = self.layout_store.get_active_layout()
        return {
            "host_name": self.host_name,
            "udp_port": self.udp_port,
            "discovery_port": self.discovery_port,
            "http_port": self.http_port,
            "vigem_ready": self.vigem_ready,
            "vigem_mode": self.vigem_mode,
            "vigem_error": self.vigem_error,
            "apk_available": apk_available,
            "apk_size_bytes": apk_size,
            "ips": ips,
            "selected_ip": selected_ip,
            "max_slots": self.slot_manager.max_slots,
            "active_layout_id": active_layout["id"],
            "active_layout_name": active_layout["name"],
            "layout_rev": self.layout_store.rev,
            "slot_layout_overrides": self.layout_store.get_slot_overrides(),
            "slots": self.slot_manager.get_slots_snapshot(),
        }

    def build_telemetry_payload(self) -> Dict[str, Any]:
        apk_available, _apk_size = self.get_apk_info()
        active_layout = self.layout_store.get_active_layout()
        return {
            "type": "telemetry",
            "ts": round(time.time(), 3),
            "vigem_ready": self.vigem_ready,
            "vigem_mode": self.vigem_mode,
            "apk_available": apk_available,
            "active_layout_id": active_layout["id"],
            "active_layout_name": active_layout["name"],
            "layout_rev": self.layout_store.rev,
            "slot_layout_overrides": self.layout_store.get_slot_overrides(),
            "slots": self.slot_manager.get_slots_snapshot(),
        }

    def broadcast_telemetry(self) -> None:
        if not self.ws_clients:
            return
        payload = json.dumps(self.build_telemetry_payload(), separators=(",", ":"))
        dead = []  # type: List[TelemetryWebSocketHandler]
        for client in list(self.ws_clients):
            try:
                client.write_message(payload)
            except Exception:
                dead.append(client)
        for client in dead:
            self.ws_clients.discard(client)


class _BaseHandler(tornado.web.RequestHandler):
    def initialize(self, ctx: DashboardContext) -> None:
        self.ctx = ctx

    def write_json(self, obj: Dict[str, Any], status: int = 200) -> None:
        self.set_status(status)
        self.set_header("Content-Type", "application/json; charset=utf-8")
        self.set_header("Cache-Control", "no-store")
        self.finish(json.dumps(obj))


class IndexHandler(_BaseHandler):
    def get(self) -> None:
        index_path = os.path.join(self.ctx.static_dir, "index.html")
        self.set_header("Content-Type", "text/html; charset=utf-8")
        self.set_header("Cache-Control", "no-cache")
        if os.path.isfile(index_path):
            with open(index_path, "rb") as fh:
                self.finish(fh.read())
        else:
            self.finish(_PLACEHOLDER_HTML)


class StatusHandler(_BaseHandler):
    def get(self) -> None:
        self.write_json(self.ctx.build_status_payload())


class QrSvgHandler(_BaseHandler):
    def get(self) -> None:
        data = self.get_query_argument("data", default="").strip()
        if not data:
            self.write_json({"error": "Missing required 'data' query parameter"}, status=400)
            return
        if len(data) > 512:
            self.write_json({"error": "QR payload too long"}, status=400)
            return
        try:
            svg = generate_qr_svg(data)
        except Exception as exc:
            self.write_json({"error": str(exc)}, status=400)
            return
        self.set_header("Content-Type", "image/svg+xml; charset=utf-8")
        self.set_header("Cache-Control", "no-store")
        self.finish(svg)


class SlotRumbleHandler(_BaseHandler):
    def post(self, slot_str: str) -> None:
        try:
            slot_index = int(slot_str)
        except ValueError:
            self.write_json({"ok": False, "error": "Invalid slot index"}, status=400)
            return

        body = {}  # type: Dict[str, Any]
        if self.request.body:
            try:
                parsed = json.loads(self.request.body.decode("utf-8"))
                if isinstance(parsed, dict):
                    body = parsed
            except (UnicodeDecodeError, ValueError):
                self.write_json({"ok": False, "error": "Invalid JSON body"}, status=400)
                return

        large = int(body.get("large", 200))
        small = int(body.get("small", 140))
        duration_ms = int(body.get("duration_ms", 350))

        try:
            delivered = self.ctx.slot_manager.trigger_test_rumble(
                slot_index=slot_index,
                large=large,
                small=small,
                duration_ms=duration_ms,
            )
        except IndexError:
            self.write_json({"ok": False, "error": "Slot index out of range"}, status=404)
            return

        self.write_json({"ok": True, "delivered": delivered})


class SlotKickHandler(_BaseHandler):
    def post(self, slot_str: str) -> None:
        try:
            slot_index = int(slot_str)
        except ValueError:
            self.write_json({"ok": False, "error": "Invalid slot index"}, status=400)
            return

        try:
            kicked = self.ctx.slot_manager.kick_slot(slot_index)
        except IndexError:
            self.write_json({"ok": False, "error": "Slot index out of range"}, status=404)
            return

        self.write_json({"ok": True, "kicked": kicked})


def _parse_json_object_body(handler: _BaseHandler) -> Optional[Dict[str, Any]]:
    if not handler.request.body:
        return {}
    try:
        parsed = json.loads(handler.request.body.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        return None
    if not isinstance(parsed, dict):
        return None
    return parsed


def _parse_optional_slot(raw_slot: Any) -> Optional[int]:
    if raw_slot is None or raw_slot == "":
        return None
    if isinstance(raw_slot, bool):
        raise ValueError("Invalid slot index")
    try:
        idx = int(raw_slot)
    except (TypeError, ValueError) as exc:
        raise ValueError("Invalid slot index") from exc
    if not (0 <= idx < 8):
        raise ValueError("Slot index out of range (0..7)")
    return idx


class LayoutsCollectionHandler(_BaseHandler):
    def get(self) -> None:
        store = self.ctx.layout_store
        self.write_json(
            {
                "active_id": store.active_id,
                "rev": store.rev,
                "slot_overrides": store.get_slot_overrides(),
                "layouts": store.list_layouts(),
            }
        )

    def post(self) -> None:
        body = _parse_json_object_body(self)
        if body is None:
            self.write_json({"ok": False, "error": "Invalid JSON body"}, status=400)
            return

        activate = bool(body.get("activate", False))
        try:
            slot = _parse_optional_slot(body.get("slot", None))
        except ValueError as exc:
            self.write_json({"ok": False, "error": str(exc)}, status=400)
            return

        store = self.ctx.layout_store
        try:
            if "yaml" in body and body["yaml"] is not None:
                yaml_text = body["yaml"]
                if not isinstance(yaml_text, str):
                    raise ValueError("'yaml' field must be a string")
                override_id = body.get("id")
                saved = store.save_from_yaml(
                    yaml_text=yaml_text,
                    layout_id=override_id,
                    activate=activate,
                    slot=slot,
                )
            elif "layout" in body and isinstance(body["layout"], dict):
                layout_dict = dict(body["layout"])
                if body.get("id") and not layout_dict.get("id"):
                    layout_dict["id"] = body["id"]
                saved = store.save_from_dict(
                    layout_dict=layout_dict,
                    activate=activate,
                    slot=slot,
                )
            else:
                self.write_json(
                    {
                        "ok": False,
                        "error": "Request body must include 'layout' object or 'yaml' string",
                    },
                    status=400,
                )
                return
        except ValueError as exc:
            self.write_json({"ok": False, "error": str(exc)}, status=400)
            return

        push_slot = slot if (activate and slot is not None) else None
        self.ctx.slot_manager.push_layout_update(push_slot)
        self.write_json(
            {
                "ok": True,
                "rev": store.rev,
                "layout": saved,
                "yaml": store.get_layout_yaml(saved["id"]),
            }
        )


class ActiveLayoutHandler(_BaseHandler):
    def get(self) -> None:
        slot_arg = self.get_query_argument("slot", default="")
        try:
            slot = _parse_optional_slot(slot_arg.strip() if slot_arg else None)
        except ValueError as exc:
            self.write_json({"error": str(exc)}, status=400)
            return

        store = self.ctx.layout_store
        layout = store.get_active_layout(slot=slot)
        self.write_json(
            {
                "rev": store.rev,
                "layout": layout,
            }
        )


class LayoutYamlHandler(_BaseHandler):
    def get(self, layout_id: str) -> None:
        try:
            yaml_text = self.ctx.layout_store.get_layout_yaml(layout_id)
        except KeyError:
            self.write_json({"error": "Layout '{}' not found".format(layout_id)}, status=404)
            return
        self.set_header("Content-Type", "text/yaml; charset=utf-8")
        self.set_header(
            "Content-Disposition",
            'attachment; filename="{}.yaml"'.format(layout_id),
        )
        self.set_header("Cache-Control", "no-store")
        self.finish(yaml_text)


class LayoutActivateHandler(_BaseHandler):
    def post(self, layout_id: str) -> None:
        body = _parse_json_object_body(self)
        if body is None:
            self.write_json({"ok": False, "error": "Invalid JSON body"}, status=400)
            return

        try:
            slot = _parse_optional_slot(body.get("slot", None))
        except ValueError as exc:
            self.write_json({"ok": False, "error": str(exc)}, status=400)
            return

        try:
            result = self.ctx.layout_store.activate(layout_id, slot=slot)
        except KeyError:
            self.write_json(
                {"ok": False, "error": "Layout '{}' not found".format(layout_id)},
                status=404,
            )
            return
        except ValueError as exc:
            self.write_json({"ok": False, "error": str(exc)}, status=400)
            return

        self.ctx.slot_manager.push_layout_update(slot)
        self.write_json(
            {
                "ok": True,
                "rev": result["rev"],
                "active_id": result["active_id"],
                "slot_overrides": result["slot_overrides"],
            }
        )


class LayoutItemHandler(_BaseHandler):
    def get(self, layout_id: str) -> None:
        store = self.ctx.layout_store
        try:
            layout = store.get_layout(layout_id)
            yaml_text = store.get_layout_yaml(layout_id)
        except KeyError:
            self.write_json({"error": "Layout '{}' not found".format(layout_id)}, status=404)
            return
        self.write_json(
            {
                "rev": store.rev,
                "layout": layout,
                "yaml": yaml_text,
            }
        )

    def delete(self, layout_id: str) -> None:
        try:
            result = self.ctx.layout_store.delete_layout(layout_id)
        except ValueError as exc:
            self.write_json({"ok": False, "error": str(exc)}, status=400)
            return
        except KeyError:
            self.write_json(
                {"ok": False, "error": "Layout '{}' not found".format(layout_id)},
                status=404,
            )
            return

        self.ctx.slot_manager.push_layout_update()
        self.write_json(
            {
                "ok": True,
                "active_id": result["active_id"],
                "rev": result["rev"],
            }
        )


class ApkDownloadHandler(_BaseHandler):
    def _set_apk_headers(self, size: int) -> None:
        self.set_header("Content-Type", "application/vnd.android.package-archive")
        self.set_header("Content-Disposition", 'attachment; filename="phonepad.apk"')
        self.set_header("Content-Length", str(size))

    def head(self) -> None:
        available, size = self.ctx.get_apk_info()
        if not available:
            self.set_status(404)
            self.finish()
            return
        self._set_apk_headers(size)
        self.finish()

    def get(self) -> None:
        available, size = self.ctx.get_apk_info()
        if not available:
            self.write_json(
                {
                    "error": "APK not available yet",
                    "expected_path": "pc_host/apk/phonepad.apk",
                },
                status=404,
            )
            return

        self._set_apk_headers(size)
        with open(self.ctx.apk_path, "rb") as fh:
            while True:
                chunk = fh.read(65536)
                if not chunk:
                    break
                self.write(chunk)
        self.finish()


class TelemetryWebSocketHandler(tornado.websocket.WebSocketHandler):
    def initialize(self, ctx: DashboardContext) -> None:
        self.ctx = ctx

    def check_origin(self, origin: str) -> bool:
        return True

    def open(self) -> None:
        self.ctx.ws_clients.add(self)
        try:
            payload = json.dumps(self.ctx.build_telemetry_payload(), separators=(",", ":"))
            self.write_message(payload)
        except Exception:
            self.ctx.ws_clients.discard(self)

    def on_message(self, message: Any) -> None:
        # Clients may send lightweight keepalive/ping JSON; ignore gracefully
        pass

    def on_close(self) -> None:
        self.ctx.ws_clients.discard(self)


class NoCacheStaticFileHandler(tornado.web.StaticFileHandler):
    def set_extra_headers(self, path: str) -> None:
        self.set_header("Cache-Control", "no-store, no-cache, must-revalidate, max-age=0")
        self.set_header("Pragma", "no-cache")


def create_dashboard_app(ctx: DashboardContext) -> tornado.web.Application:
    """Create the Tornado web.Application serving the PhonePad PC dashboard."""
    os.makedirs(ctx.static_dir, exist_ok=True)
    return tornado.web.Application(
        [
            (r"/", IndexHandler, {"ctx": ctx}),
            (r"/api/status", StatusHandler, {"ctx": ctx}),
            (r"/api/qr\.svg", QrSvgHandler, {"ctx": ctx}),
            (r"/api/slot/(\d+)/rumble", SlotRumbleHandler, {"ctx": ctx}),
            (r"/api/slot/(\d+)/kick", SlotKickHandler, {"ctx": ctx}),
            (r"/api/layouts", LayoutsCollectionHandler, {"ctx": ctx}),
            (r"/api/layouts/active", ActiveLayoutHandler, {"ctx": ctx}),
            (r"/api/layouts/([a-zA-Z0-9_-]+)/yaml", LayoutYamlHandler, {"ctx": ctx}),
            (r"/api/layouts/([a-zA-Z0-9_-]+)/activate", LayoutActivateHandler, {"ctx": ctx}),
            (r"/api/layouts/([a-zA-Z0-9_-]+)", LayoutItemHandler, {"ctx": ctx}),
            (r"/download/phonepad\.apk", ApkDownloadHandler, {"ctx": ctx}),
            (r"/ws", TelemetryWebSocketHandler, {"ctx": ctx}),
            (
                r"/static/(.*)",
                NoCacheStaticFileHandler,
                {"path": ctx.static_dir},
            ),
        ]
    )


class DashboardServer:
    """Lifecycle wrapper running Tornado HTTP + 30Hz WS telemetry broadcaster."""

    def __init__(self, ctx: DashboardContext, host: str = "0.0.0.0", port: int = 8080) -> None:
        self.ctx = ctx
        self.host = host
        self.port = int(port)
        self.app = create_dashboard_app(ctx)
        self._server = None  # type: Optional[tornado.httpserver.HTTPServer]
        self._ws_timer = None  # type: Optional[tornado.ioloop.PeriodicCallback]
        self._layout_watch_timer = None  # type: Optional[tornado.ioloop.PeriodicCallback]

    def start(self) -> None:
        self._server = self.app.listen(self.port, address=self.host)
        # Update actual bound port if port=0 was passed
        if self.port == 0 and self._server._sockets:
            sock = next(iter(self._server._sockets.values()))
            self.port = sock.getsockname()[1]
            self.ctx.http_port = self.port
        self._ws_timer = tornado.ioloop.PeriodicCallback(
            self.ctx.broadcast_telemetry,
            1000.0 / 30.0,
        )
        self._ws_timer.start()
        self._layout_watch_timer = tornado.ioloop.PeriodicCallback(
            self.ctx.layout_store.check_disk_changes,
            1000.0,
        )
        self._layout_watch_timer.start()
        LOGGER.info("Dashboard HTTP/WS server listening on http://%s:%d", self.host, self.port)

    def stop(self) -> None:
        if self._layout_watch_timer is not None:
            self._layout_watch_timer.stop()
            self._layout_watch_timer = None
        if self._ws_timer is not None:
            self._ws_timer.stop()
            self._ws_timer = None
        for client in list(self.ctx.ws_clients):
            try:
                client.close()
            except Exception:
                pass
        self.ctx.ws_clients.clear()
        if self._server is not None:
            self._server.stop()
            self._server = None
