"""Low-latency UDP gamepad server, LAN discovery responder, and watchdog loop.

Runs:
  1. High-priority OS thread for gamepad UDP traffic (:42420)
  2. LAN broadcast discovery responder thread (:42421)
  3. 50ms watchdog thread for idle neutralization and disconnect cleanup
Compatible with Python 3.7+.
"""

import ctypes
import json
import logging
import socket
import sys
import threading
import time
from typing import Optional, Tuple

from .protocol import (
    DEFAULT_DISCOVERY_PORT,
    DEFAULT_HTTP_PORT,
    DEFAULT_UDP_PORT,
    DISCOVERY_PROBE,
    PROTOCOL_VERSION,
    ByePacket,
    FeedbackPacket,
    HelloPacket,
    InputPacket,
    PingPacket,
    ProtocolError,
    decode_client_packet,
    encode_feedback,
)
from .slot_manager import SlotManager

LOGGER = logging.getLogger("phonepad.udp")

# Windows API constants
_THREAD_PRIORITY_HIGHEST = 2
_SIO_UDP_CONNRESET = 0x9800000C


def _win_time_begin_period(period_ms: int = 1) -> bool:
    if sys.platform != "win32":
        return False
    try:
        res = ctypes.windll.winmm.timeBeginPeriod(period_ms)
        return res == 0
    except Exception:
        return False


def _win_time_end_period(period_ms: int = 1) -> None:
    if sys.platform != "win32":
        return
    try:
        ctypes.windll.winmm.timeEndPeriod(period_ms)
    except Exception:
        pass


def _win_boost_current_thread_priority() -> None:
    if sys.platform != "win32":
        return
    try:
        kernel32 = ctypes.windll.kernel32
        handle = kernel32.GetCurrentThread()
        kernel32.SetThreadPriority(handle, _THREAD_PRIORITY_HIGHEST)
    except Exception:
        LOGGER.debug("Could not elevate UDP thread priority", exc_info=True)


def _disable_win_udp_connreset(sock: socket.socket) -> None:
    if sys.platform != "win32":
        return
    try:
        sock.ioctl(_SIO_UDP_CONNRESET, False)
    except Exception:
        pass


class GamepadUDPServer:
    """Manages UDP gamepad I/O, LAN discovery responder, and 50ms watchdog thread."""

    def __init__(
        self,
        slot_manager: SlotManager,
        host: str = "0.0.0.0",
        udp_port: int = DEFAULT_UDP_PORT,
        discovery_port: int = DEFAULT_DISCOVERY_PORT,
        http_port: int = DEFAULT_HTTP_PORT,
        host_name: Optional[str] = None,
        enable_discovery: bool = True,
    ) -> None:
        self.slot_manager = slot_manager
        self.host = host
        self.udp_port = int(udp_port)
        self.discovery_port = int(discovery_port)
        self.http_port = int(http_port)
        self.host_name = host_name or socket.gethostname()
        self.enable_discovery = bool(enable_discovery)

        self._stop_event = threading.Event()
        self._send_lock = threading.Lock()
        self._gamepad_sock = None  # type: Optional[socket.socket]
        self._discovery_sock = None  # type: Optional[socket.socket]

        self._udp_thread = None  # type: Optional[threading.Thread]
        self._discovery_thread = None  # type: Optional[threading.Thread]
        self._watchdog_thread = None  # type: Optional[threading.Thread]
        self._timer_period_active = False
        self._started = False

        # Stats
        self.packets_received = 0
        self.packets_malformed = 0
        self.packets_sent = 0

    def start(self) -> None:
        if self._started:
            return
        self._stop_event.clear()

        # Bind gamepad UDP socket
        gsock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        gsock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            gsock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 524288)
            gsock.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 262144)
        except OSError:
            LOGGER.debug("Could not resize UDP socket buffers", exc_info=True)
        _disable_win_udp_connreset(gsock)
        gsock.bind((self.host, self.udp_port))
        gsock.settimeout(0.1)
        self.udp_port = gsock.getsockname()[1]
        self._gamepad_sock = gsock

        # Bind discovery UDP socket if enabled
        if self.enable_discovery:
            dsock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            dsock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            try:
                dsock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
            except OSError:
                LOGGER.debug("Could not enable SO_BROADCAST on discovery socket", exc_info=True)
            _disable_win_udp_connreset(dsock)
            try:
                dsock.bind((self.host, self.discovery_port))
                dsock.settimeout(0.2)
                self.discovery_port = dsock.getsockname()[1]
                self._discovery_sock = dsock
            except OSError as exc:
                dsock.close()
                LOGGER.warning(
                    "Could not bind LAN discovery port %d (%s); continuing without discovery",
                    self.discovery_port,
                    exc,
                )
                self._discovery_sock = None

        self.slot_manager.set_feedback_sender(self.send_feedback)
        self._timer_period_active = _win_time_begin_period(1)

        self._udp_thread = threading.Thread(
            target=self._udp_loop, name="PhonePad-UDP", daemon=True
        )
        self._udp_thread.start()

        if self._discovery_sock is not None:
            self._discovery_thread = threading.Thread(
                target=self._discovery_loop, name="PhonePad-Discovery", daemon=True
            )
            self._discovery_thread.start()

        self._watchdog_thread = threading.Thread(
            target=self._watchdog_loop, name="PhonePad-Watchdog", daemon=True
        )
        self._watchdog_thread.start()

        self._started = True
        LOGGER.info(
            "UDP server listening on %s:%d (discovery :%d)",
            self.host,
            self.udp_port,
            self.discovery_port,
        )

    def stop(self) -> None:
        if not self._started:
            return
        self._started = False
        self._stop_event.set()
        self.slot_manager.set_feedback_sender(None)

        for sock in (self._gamepad_sock, self._discovery_sock):
            if sock is not None:
                try:
                    sock.close()
                except Exception:
                    pass
        self._gamepad_sock = None
        self._discovery_sock = None

        for thread in (self._udp_thread, self._discovery_thread, self._watchdog_thread):
            if thread is not None and thread.is_alive():
                thread.join(timeout=1.0)
        self._udp_thread = None
        self._discovery_thread = None
        self._watchdog_thread = None

        if self._timer_period_active:
            _win_time_end_period(1)
            self._timer_period_active = False

    def send_feedback(self, addr: Tuple[str, int], pkt: FeedbackPacket) -> None:
        raw = encode_feedback(pkt)
        with self._send_lock:
            sock = self._gamepad_sock
            if sock is None:
                return
            try:
                sock.sendto(raw, addr)
                self.packets_sent += 1
            except OSError:
                LOGGER.debug("UDP sendto failed for %s", addr, exc_info=True)

    def _udp_loop(self) -> None:
        _win_boost_current_thread_priority()
        while not self._stop_event.is_set():
            sock = self._gamepad_sock
            if sock is None:
                break
            try:
                data, addr = sock.recvfrom(2048)
            except socket.timeout:
                continue
            except ConnectionResetError:
                # Windows WSAECONNRESET from ICMP Port Unreachable; safe to ignore
                continue
            except OSError:
                if self._stop_event.is_set():
                    break
                continue

            self.packets_received += 1
            try:
                pkt = decode_client_packet(data)
            except ProtocolError:
                self.packets_malformed += 1
                continue

            now_mono = time.monotonic()
            if isinstance(pkt, InputPacket):
                self.slot_manager.handle_input(pkt, addr, now_mono=now_mono)
            elif isinstance(pkt, PingPacket):
                self.slot_manager.handle_ping(pkt, addr, now_mono=now_mono)
            elif isinstance(pkt, HelloPacket):
                self.slot_manager.handle_hello(pkt, addr, now_mono=now_mono)
            elif isinstance(pkt, ByePacket):
                self.slot_manager.handle_bye(pkt)

    def _build_discovery_payload(self) -> bytes:
        payload = {
            "name": self.host_name,
            "udp_port": self.udp_port,
            "http_port": self.http_port,
            "slots_used": self.slot_manager.slots_used(),
            "slots_max": self.slot_manager.max_slots,
            "protocol": PROTOCOL_VERSION,
        }
        return json.dumps(payload, separators=(",", ":")).encode("utf-8")

    def _discovery_loop(self) -> None:
        while not self._stop_event.is_set():
            sock = self._discovery_sock
            if sock is None:
                break
            try:
                data, addr = sock.recvfrom(256)
            except socket.timeout:
                continue
            except ConnectionResetError:
                continue
            except OSError:
                if self._stop_event.is_set():
                    break
                continue

            if data.strip() == DISCOVERY_PROBE or data[: len(DISCOVERY_PROBE)] == DISCOVERY_PROBE:
                try:
                    reply = self._build_discovery_payload()
                    sock.sendto(reply, addr)
                except OSError:
                    LOGGER.debug("Discovery reply failed to %s", addr, exc_info=True)

    def _watchdog_loop(self) -> None:
        while not self._stop_event.wait(0.05):
            try:
                self.slot_manager.tick_watchdogs()
            except Exception:
                LOGGER.exception("Error inside watchdog tick")
