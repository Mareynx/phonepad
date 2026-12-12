"""Thread-safe multi-phone virtual DS4 slot manager and telemetry engine.

Manages up to 8 concurrent phone slots, maps each client_id to a persistent
virtual DualShock 4 controller, tracks real-time HZ / jitter / packet loss / RTT,
handles rumble & lightbar feedback routing, and runs idle/disconnect watchdogs.
Compatible with Python 3.7+.
"""

from collections import deque
import logging
import threading
import time
from typing import Any, Callable, Deque, Dict, List, Optional, Tuple

from .protocol import (
    DS4_DPAD_NONE,
    FEEDBACK_FLAG_KICKED,
    FEEDBACK_FLAG_PING_REPLY,
    FEEDBACK_FLAG_SLOTS_FULL,
    TOUCH_FLAG_FINGER1,
    TOUCH_FLAG_FINGER2,
    ByePacket,
    FeedbackPacket,
    HelloPacket,
    InputPacket,
    PingPacket,
    clamp_int,
    is_newer_seq,
)
from .vigem_ds4 import BaseDS4Controller, BaseDS4Manager

LOGGER = logging.getLogger("phonepad.slots")

DEFAULT_PLAYER_COLORS = [
    (59, 130, 246),   # P1 Blue   #3B82F6
    (239, 68, 68),    # P2 Red    #EF4444
    (16, 185, 129),   # P3 Green  #10B981
    (236, 72, 153),   # P4 Pink   #EC4899
    (245, 158, 11),   # P5 Amber  #F59E0B
    (168, 85, 247),   # P6 Violet #A855F7
    (6, 182, 212),    # P7 Cyan   #06B6D4
    (255, 87, 34),    # P8 Signal #FF5722
]  # type: List[Tuple[int, int, int]]

FeedbackSender = Callable[[Tuple[str, int], FeedbackPacket], None]
LayoutRevProvider = Callable[[int], int]


def _default_color_for_slot(slot_index: int) -> Tuple[int, int, int]:
    return DEFAULT_PLAYER_COLORS[slot_index % len(DEFAULT_PLAYER_COLORS)]


def _neutral_state_dict() -> Dict[str, Any]:
    return {
        "lx": 128,
        "ly": 128,
        "rx": 128,
        "ry": 128,
        "l2": 0,
        "r2": 0,
        "dpad": DS4_DPAD_NONE,
        "buttons": DS4_DPAD_NONE,
        "special": 0,
        "gyro": [0, 0, 0],
        "accel": [0, 0, 8192],
        "touch": [
            {"active": False, "id": 0, "x": 0, "y": 0},
            {"active": False, "id": 0, "x": 0, "y": 0},
        ],
    }


def _input_to_state_dict(pkt: InputPacket) -> Dict[str, Any]:
    return {
        "lx": int(pkt.lx),
        "ly": int(pkt.ly),
        "rx": int(pkt.rx),
        "ry": int(pkt.ry),
        "l2": int(pkt.l2),
        "r2": int(pkt.r2),
        "dpad": int(pkt.dpad),
        "buttons": int(pkt.buttons),
        "special": int(pkt.special),
        "gyro": [int(pkt.gyro_x), int(pkt.gyro_y), int(pkt.gyro_z)],
        "accel": [int(pkt.accel_x), int(pkt.accel_y), int(pkt.accel_z)],
        "touch": [
            {
                "active": bool(pkt.touch_flags & TOUCH_FLAG_FINGER1),
                "id": int(pkt.f1_id),
                "x": int(pkt.f1_x),
                "y": int(pkt.f1_y),
            },
            {
                "active": bool(pkt.touch_flags & TOUCH_FLAG_FINGER2),
                "id": int(pkt.f2_id),
                "x": int(pkt.f2_x),
                "y": int(pkt.f2_y),
            },
        ],
    }


class SlotSession:
    """Mutable state for a single controller slot (0..max_slots-1)."""

    def __init__(self, slot_index: int) -> None:
        self.slot = slot_index
        self.connected = False
        self.idle = False
        self.client_id = None  # type: Optional[int]
        self.device_name = ""
        self.addr = None  # type: Optional[Tuple[str, int]]
        self.battery_pct = None  # type: Optional[int]
        self.controller = None  # type: Optional[BaseDS4Controller]

        self.lightbar = _default_color_for_slot(slot_index)
        self.rumble = (0, 0)  # type: Tuple[int, int]
        self.rumble_stop_mono = None  # type: Optional[float]
        self.rumble_timer = None  # type: Optional[threading.Timer]

        self.last_seq = None  # type: Optional[int]
        self.server_seq = 0
        self.last_seen_mono = 0.0
        self.last_input_mono = 0.0

        # Telemetry estimators
        self.rtt_ms = 0.0
        self.jitter_ms = 0.0
        self._last_arrival_us = None  # type: Optional[int]
        self._last_sender_ts_us = None  # type: Optional[int]
        self._arrival_times = deque()  # type: Deque[float]
        self._loss_window = deque()  # type: Deque[Tuple[float, int, int]]
        self.last_input = None  # type: Optional[InputPacket]

    def reset_to_disconnected(self) -> None:
        if self.rumble_timer is not None:
            try:
                self.rumble_timer.cancel()
            except Exception:
                pass
            self.rumble_timer = None
        self.connected = False
        self.idle = False
        self.client_id = None
        self.device_name = ""
        self.addr = None
        self.battery_pct = None
        self.controller = None
        self.lightbar = _default_color_for_slot(self.slot)
        self.rumble = (0, 0)
        self.rumble_stop_mono = None
        self.last_seq = None
        self.last_seen_mono = 0.0
        self.last_input_mono = 0.0
        self.rtt_ms = 0.0
        self.jitter_ms = 0.0
        self._last_arrival_us = None
        self._last_sender_ts_us = None
        self._arrival_times.clear()
        self._loss_window.clear()
        self.last_input = None

    def next_server_seq(self) -> int:
        self.server_seq = (self.server_seq + 1) & 0xFFFFFFFF
        return self.server_seq

    def record_input_telemetry(self, now_mono: float, sender_ts_us: int, lost_count: int) -> None:
        # 1-second sliding window for packet rate (Hz)
        self._arrival_times.append(now_mono)
        cutoff = now_mono - 1.0
        while self._arrival_times and self._arrival_times[0] < cutoff:
            self._arrival_times.popleft()

        # 2-second sliding window for packet loss percentage
        self._loss_window.append((now_mono, 1, max(0, lost_count)))
        loss_cutoff = now_mono - 2.0
        while self._loss_window and self._loss_window[0][0] < loss_cutoff:
            self._loss_window.popleft()

        # RFC 3550 inter-arrival jitter estimator (clock-offset invariant)
        arrival_us = int(time.perf_counter() * 1_000_000)
        if self._last_arrival_us is not None and self._last_sender_ts_us is not None:
            da_us = arrival_us - self._last_arrival_us
            ds_us = (sender_ts_us - self._last_sender_ts_us) & 0xFFFFFFFF
            if ds_us >= 0x80000000:
                ds_us -= 0x100000000
            # Guard against huge pauses (e.g., phone backgrounded)
            if abs(da_us) < 1_000_000 and abs(ds_us) < 1_000_000:
                diff_ms = abs(da_us - ds_us) / 1000.0
                self.jitter_ms += (diff_ms - self.jitter_ms) / 16.0
        self._last_arrival_us = arrival_us
        self._last_sender_ts_us = sender_ts_us

    def compute_hz(self, now_mono: float) -> float:
        if not self.connected or self.idle:
            return 0.0
        cutoff = now_mono - 1.0
        while self._arrival_times and self._arrival_times[0] < cutoff:
            self._arrival_times.popleft()
        count = len(self._arrival_times)
        if count < 2:
            return float(count)
        span = now_mono - self._arrival_times[0]
        if span <= 0.05:
            return float(count)
        # If stream has been running < 1s, normalize by actual elapsed span
        denom = min(1.0, max(span, 0.05))
        return round(count / denom, 1)

    def compute_packet_loss_pct(self, now_mono: float) -> float:
        if not self.connected:
            return 0.0
        cutoff = now_mono - 2.0
        while self._loss_window and self._loss_window[0][0] < cutoff:
            self._loss_window.popleft()
        total_rx = 0
        total_lost = 0
        for _ts, rx, lost in self._loss_window:
            total_rx += rx
            total_lost += lost
        denom = total_rx + total_lost
        if denom <= 0:
            return 0.0
        return round((total_lost * 100.0) / denom, 2)

    def to_snapshot(self, now_mono: float) -> Dict[str, Any]:
        if not self.connected or self.idle or self.last_input is None:
            state = _neutral_state_dict()
        else:
            state = _input_to_state_dict(self.last_input)
        return {
            "slot": self.slot,
            "connected": self.connected,
            "idle": self.idle,
            "client_id": self.client_id,
            "device_name": self.device_name,
            "ip": self.addr[0] if self.addr is not None else None,
            "battery_pct": self.battery_pct,
            "rtt_ms": round(self.rtt_ms, 2) if self.connected else 0.0,
            "hz": self.compute_hz(now_mono),
            "jitter_ms": round(self.jitter_ms, 2) if self.connected else 0.0,
            "packet_loss_pct": self.compute_packet_loss_pct(now_mono),
            "lightbar": [self.lightbar[0], self.lightbar[1], self.lightbar[2]],
            "rumble": [self.rumble[0], self.rumble[1]],
            "state": state,
        }


class SlotManager:
    """Thread-safe multi-phone slot allocator, input router, and feedback bridge."""

    def __init__(
        self,
        controller_manager: BaseDS4Manager,
        max_slots: int = 4,
        feedback_sender: Optional[FeedbackSender] = None,
        idle_timeout_s: float = 0.25,
        disconnect_timeout_s: float = 15.0,
        layout_rev_provider: Optional[LayoutRevProvider] = None,
    ) -> None:
        self._controller_manager = controller_manager
        self.max_slots = clamp_int(int(max_slots), 1, 8)
        self._feedback_sender = feedback_sender
        self._layout_rev_provider = layout_rev_provider
        self.idle_timeout_s = float(idle_timeout_s)
        self.disconnect_timeout_s = float(disconnect_timeout_s)

        self._lock = threading.RLock()
        self._slots = [SlotSession(i) for i in range(self.max_slots)]
        self._client_to_slot = {}  # type: Dict[int, int]
        self._global_server_seq = 0

    def set_feedback_sender(self, sender: Optional[FeedbackSender]) -> None:
        with self._lock:
            self._feedback_sender = sender

    def set_layout_rev_provider(self, provider: Optional[LayoutRevProvider]) -> None:
        with self._lock:
            self._layout_rev_provider = provider

    def _get_layout_rev(self, slot_index: int) -> int:
        provider = self._layout_rev_provider
        if provider is None:
            return 0
        try:
            return int(provider(slot_index)) & 0xFF
        except Exception:
            LOGGER.exception("Failed to resolve layout_rev for slot %d", slot_index)
            return 0

    def _emit_feedback(self, addr: Optional[Tuple[str, int]], pkt: FeedbackPacket) -> None:
        sender = self._feedback_sender
        if sender is not None and addr is not None:
            try:
                sender(addr, pkt)
            except Exception:
                LOGGER.exception("Failed to send UDP feedback to %s", addr)

    def _next_global_seq(self) -> int:
        self._global_server_seq = (self._global_server_seq + 1) & 0xFFFFFFFF
        return self._global_server_seq

    def _on_vigem_feedback(
        self,
        slot_index: int,
        large_motor: int,
        small_motor: int,
        led_r: int,
        led_g: int,
        led_b: int,
    ) -> None:
        """Invoked from ViGEmBus callback thread when a game updates rumble/lightbar."""
        to_send = None  # type: Optional[Tuple[Tuple[str, int], FeedbackPacket]]
        with self._lock:
            if not (0 <= slot_index < self.max_slots):
                return
            session = self._slots[slot_index]
            if not session.connected:
                return
            session.rumble = (large_motor & 0xFF, small_motor & 0xFF)
            if (led_r | led_g | led_b) != 0:
                session.lightbar = (led_r & 0xFF, led_g & 0xFF, led_b & 0xFF)
            if session.addr is not None:
                pkt = FeedbackPacket(
                    slot_index=session.slot,
                    large_motor=session.rumble[0],
                    small_motor=session.rumble[1],
                    led_r=session.lightbar[0],
                    led_g=session.lightbar[1],
                    led_b=session.lightbar[2],
                    flags=0,
                    layout_rev=self._get_layout_rev(session.slot),
                    echo_time_us=0,
                    server_seq=session.next_server_seq(),
                )
                to_send = (session.addr, pkt)

        if to_send is not None:
            self._emit_feedback(to_send[0], to_send[1])

    def _allocate_or_get_slot_locked(
        self,
        client_id: int,
        addr: Tuple[str, int],
        now_mono: float,
        device_name: Optional[str] = None,
        battery_pct: Optional[int] = None,
    ) -> Optional[SlotSession]:
        # Reconnect / existing session lookup
        existing_idx = self._client_to_slot.get(client_id)
        if existing_idx is not None:
            session = self._slots[existing_idx]
            session.addr = addr
            session.last_seen_mono = now_mono
            if device_name:
                session.device_name = device_name
            if battery_pct is not None:
                session.battery_pct = None if battery_pct == 255 else clamp_int(battery_pct, 0, 100)
            return session

        # Allocate lowest available slot
        free_session = None  # type: Optional[SlotSession]
        for slot in self._slots:
            if not slot.connected:
                free_session = slot
                break

        if free_session is None:
            return None

        ctrl = self._controller_manager.create_controller(
            slot_index=free_session.slot,
            feedback_cb=self._on_vigem_feedback,
        )
        free_session.connected = True
        free_session.idle = False
        free_session.client_id = client_id
        free_session.device_name = device_name or "Phone {:04X}".format(client_id & 0xFFFF)
        free_session.addr = addr
        if battery_pct is not None:
            free_session.battery_pct = (
                None if battery_pct == 255 else clamp_int(battery_pct, 0, 100)
            )
        else:
            free_session.battery_pct = None
        free_session.controller = ctrl
        free_session.lightbar = _default_color_for_slot(free_session.slot)
        free_session.rumble = (0, 0)
        free_session.last_seq = None
        free_session.last_seen_mono = now_mono
        free_session.last_input_mono = now_mono
        self._client_to_slot[client_id] = free_session.slot
        LOGGER.info(
            "Assigned slot %d to client_id=%d (%s) from %s:%d",
            free_session.slot,
            client_id,
            free_session.device_name,
            addr[0],
            addr[1],
        )
        return free_session

    def _release_slot_locked(self, session: SlotSession) -> None:
        if session.client_id is not None:
            self._client_to_slot.pop(session.client_id, None)
        ctrl = session.controller
        session.reset_to_disconnected()
        if ctrl is not None:
            try:
                ctrl.reset_neutral()
            except Exception:
                LOGGER.exception("Error resetting DS4 controller on release")
            try:
                ctrl.close()
            except Exception:
                LOGGER.exception("Error closing DS4 controller on release")

    def handle_hello(
        self, pkt: HelloPacket, addr: Tuple[str, int], now_mono: Optional[float] = None
    ) -> Optional[int]:
        now = time.monotonic() if now_mono is None else now_mono
        feedback_to_send = None  # type: Optional[FeedbackPacket]
        assigned_slot = None  # type: Optional[int]

        with self._lock:
            is_existing = pkt.client_id in self._client_to_slot
            session = self._allocate_or_get_slot_locked(
                client_id=pkt.client_id,
                addr=addr,
                now_mono=now,
                device_name=pkt.device_name,
                battery_pct=pkt.battery_pct,
            )
            if session is None:
                feedback_to_send = FeedbackPacket(
                    slot_index=255,
                    flags=FEEDBACK_FLAG_SLOTS_FULL,
                    server_seq=self._next_global_seq(),
                )
            else:
                if is_existing:
                    # Allow clean seq restart on app reconnect
                    session.last_seq = None
                assigned_slot = session.slot
                feedback_to_send = FeedbackPacket(
                    slot_index=session.slot,
                    large_motor=session.rumble[0],
                    small_motor=session.rumble[1],
                    led_r=session.lightbar[0],
                    led_g=session.lightbar[1],
                    led_b=session.lightbar[2],
                    flags=0,
                    layout_rev=self._get_layout_rev(session.slot),
                    echo_time_us=0,
                    server_seq=session.next_server_seq(),
                )

        if feedback_to_send is not None:
            self._emit_feedback(addr, feedback_to_send)
        return assigned_slot

    def handle_input(
        self, pkt: InputPacket, addr: Tuple[str, int], now_mono: Optional[float] = None
    ) -> bool:
        now = time.monotonic() if now_mono is None else now_mono
        with self._lock:
            session = self._allocate_or_get_slot_locked(
                client_id=pkt.client_id,
                addr=addr,
                now_mono=now,
            )
            if session is None:
                return False

            lost_count = 0
            if session.last_seq is not None:
                if not is_newer_seq(pkt.seq, session.last_seq):
                    # Out-of-order or duplicate packet: reject
                    return False
                diff = (pkt.seq - session.last_seq) & 0xFFFFFFFF
                if 1 < diff <= 1000:
                    lost_count = diff - 1

            session.last_seq = pkt.seq
            session.addr = addr
            session.last_seen_mono = now
            session.last_input_mono = now
            session.idle = False
            session.last_input = pkt
            session.record_input_telemetry(now, pkt.timestamp_us, lost_count)

            if session.controller is not None:
                session.controller.submit_input(pkt)
            return True

    def handle_ping(
        self, pkt: PingPacket, addr: Tuple[str, int], now_mono: Optional[float] = None
    ) -> FeedbackPacket:
        start_ns = time.monotonic()
        now = start_ns if now_mono is None else now_mono
        with self._lock:
            idx = self._client_to_slot.get(pkt.client_id)
            if idx is not None:
                session = self._slots[idx]
                session.addr = addr
                session.last_seen_mono = now
                # Update EWMA RTT estimate from observed jitter & processing latency
                proc_ms = max(0.05, (time.monotonic() - start_ns) * 1000.0)
                sample_rtt_ms = max(proc_ms, session.jitter_ms * 2.0 + proc_ms)
                if session.rtt_ms <= 0.0:
                    session.rtt_ms = sample_rtt_ms
                else:
                    session.rtt_ms = 0.8 * session.rtt_ms + 0.2 * sample_rtt_ms

                reply = FeedbackPacket(
                    slot_index=session.slot,
                    large_motor=session.rumble[0],
                    small_motor=session.rumble[1],
                    led_r=session.lightbar[0],
                    led_g=session.lightbar[1],
                    led_b=session.lightbar[2],
                    flags=FEEDBACK_FLAG_PING_REPLY,
                    layout_rev=self._get_layout_rev(session.slot),
                    echo_time_us=pkt.client_time_us,
                    server_seq=session.next_server_seq(),
                )
            else:
                reply = FeedbackPacket(
                    slot_index=255,
                    flags=FEEDBACK_FLAG_PING_REPLY,
                    layout_rev=0,
                    echo_time_us=pkt.client_time_us,
                    server_seq=self._next_global_seq(),
                )

        self._emit_feedback(addr, reply)
        return reply

    def handle_bye(self, pkt: ByePacket) -> bool:
        with self._lock:
            idx = self._client_to_slot.get(pkt.client_id)
            if idx is None:
                return False
            session = self._slots[idx]
            LOGGER.info("Client %d disconnected cleanly from slot %d", pkt.client_id, idx)
            self._release_slot_locked(session)
            return True

    def record_rtt_sample(self, slot_index: int, rtt_ms: float) -> None:
        """Update EWMA RTT for a slot with an explicit measured RTT sample (ms)."""
        with self._lock:
            if not (0 <= slot_index < self.max_slots):
                return
            session = self._slots[slot_index]
            if not session.connected:
                return
            sample = max(0.0, float(rtt_ms))
            if session.rtt_ms <= 0.0:
                session.rtt_ms = sample
            else:
                session.rtt_ms = 0.75 * session.rtt_ms + 0.25 * sample

    def _stop_test_rumble(self, slot_index: int, expected_client_id: Optional[int]) -> None:
        to_send = None  # type: Optional[Tuple[Tuple[str, int], FeedbackPacket]]
        with self._lock:
            if not (0 <= slot_index < self.max_slots):
                return
            session = self._slots[slot_index]
            if not session.connected or session.client_id != expected_client_id:
                return
            session.rumble = (0, 0)
            session.rumble_stop_mono = None
            session.rumble_timer = None
            if session.addr is not None:
                pkt = FeedbackPacket(
                    slot_index=session.slot,
                    large_motor=0,
                    small_motor=0,
                    led_r=session.lightbar[0],
                    led_g=session.lightbar[1],
                    led_b=session.lightbar[2],
                    flags=0,
                    layout_rev=self._get_layout_rev(session.slot),
                    echo_time_us=0,
                    server_seq=session.next_server_seq(),
                )
                to_send = (session.addr, pkt)
        if to_send is not None:
            self._emit_feedback(to_send[0], to_send[1])

    def trigger_test_rumble(
        self, slot_index: int, large: int = 200, small: int = 140, duration_ms: int = 350
    ) -> bool:
        if not (0 <= slot_index < self.max_slots):
            raise IndexError("Invalid slot_index: {}".format(slot_index))
        large_clamped = clamp_int(int(large), 0, 255)
        small_clamped = clamp_int(int(small), 0, 255)
        dur_clamped = clamp_int(int(duration_ms), 20, 5000)

        to_send = None  # type: Optional[Tuple[Tuple[str, int], FeedbackPacket]]
        with self._lock:
            session = self._slots[slot_index]
            if not session.connected or session.addr is None:
                return False
            if session.rumble_timer is not None:
                try:
                    session.rumble_timer.cancel()
                except Exception:
                    pass
                session.rumble_timer = None

            session.rumble = (large_clamped, small_clamped)
            session.rumble_stop_mono = time.monotonic() + (dur_clamped / 1000.0)
            pkt = FeedbackPacket(
                slot_index=session.slot,
                large_motor=large_clamped,
                small_motor=small_clamped,
                led_r=session.lightbar[0],
                led_g=session.lightbar[1],
                led_b=session.lightbar[2],
                flags=0,
                layout_rev=self._get_layout_rev(session.slot),
                echo_time_us=0,
                server_seq=session.next_server_seq(),
            )
            to_send = (session.addr, pkt)

            if large_clamped > 0 or small_clamped > 0:
                timer = threading.Timer(
                    dur_clamped / 1000.0,
                    self._stop_test_rumble,
                    args=(slot_index, session.client_id),
                )
                timer.daemon = True
                session.rumble_timer = timer
                timer.start()

        if to_send is not None:
            self._emit_feedback(to_send[0], to_send[1])
        return True

    def kick_slot(self, slot_index: int) -> bool:
        if not (0 <= slot_index < self.max_slots):
            raise IndexError("Invalid slot_index: {}".format(slot_index))

        to_send = None  # type: Optional[Tuple[Tuple[str, int], FeedbackPacket]]
        with self._lock:
            session = self._slots[slot_index]
            if not session.connected:
                return False
            if session.addr is not None:
                pkt = FeedbackPacket(
                    slot_index=session.slot,
                    large_motor=0,
                    small_motor=0,
                    led_r=0,
                    led_g=0,
                    led_b=0,
                    flags=FEEDBACK_FLAG_KICKED,
                    layout_rev=0,
                    echo_time_us=0,
                    server_seq=session.next_server_seq(),
                )
                to_send = (session.addr, pkt)
            LOGGER.info("Kicking slot %d (client_id=%s)", slot_index, session.client_id)
            self._release_slot_locked(session)

        if to_send is not None:
            self._emit_feedback(to_send[0], to_send[1])
        return True

    def tick_watchdogs(self, now_mono: Optional[float] = None) -> None:
        """Run 250ms idle neutralizer, rumble stop fallback, and 15s disconnect cleanup."""
        now = time.monotonic() if now_mono is None else now_mono
        feedbacks_to_send = []  # type: List[Tuple[Tuple[str, int], FeedbackPacket]]

        with self._lock:
            for session in self._slots:
                if not session.connected:
                    continue

                if (
                    session.rumble_stop_mono is not None
                    and now >= session.rumble_stop_mono
                ):
                    session.rumble = (0, 0)
                    session.rumble_stop_mono = None
                    if session.rumble_timer is not None:
                        try:
                            session.rumble_timer.cancel()
                        except Exception:
                            pass
                        session.rumble_timer = None
                    if session.addr is not None:
                        feedbacks_to_send.append(
                            (
                                session.addr,
                                FeedbackPacket(
                                    slot_index=session.slot,
                                    large_motor=0,
                                    small_motor=0,
                                    led_r=session.lightbar[0],
                                    led_g=session.lightbar[1],
                                    led_b=session.lightbar[2],
                                    flags=0,
                                    layout_rev=self._get_layout_rev(session.slot),
                                    echo_time_us=0,
                                    server_seq=session.next_server_seq(),
                                ),
                            )
                        )

                if now - session.last_seen_mono >= self.disconnect_timeout_s:
                    LOGGER.info(
                        "Slot %d timed out after %.1fs; disconnecting client_id=%s",
                        session.slot,
                        now - session.last_seen_mono,
                        session.client_id,
                    )
                    self._release_slot_locked(session)
                elif not session.idle and (now - session.last_input_mono >= self.idle_timeout_s):
                    session.idle = True
                    session.last_input = None
                    if session.controller is not None:
                        try:
                            session.controller.reset_neutral()
                        except Exception:
                            LOGGER.exception("Failed to neutralize idle slot %d", session.slot)

        for addr, pkt in feedbacks_to_send:
            self._emit_feedback(addr, pkt)

    def push_layout_update(self, slot_index: Optional[int] = None) -> int:
        """Immediately emit MSG_FEEDBACK with current layout_rev to one or all connected slots."""
        to_send = []  # type: List[Tuple[Tuple[str, int], FeedbackPacket]]
        with self._lock:
            if slot_index is not None:
                if 0 <= slot_index < self.max_slots:
                    targets = [self._slots[slot_index]]
                else:
                    targets = []
            else:
                targets = list(self._slots)

            for session in targets:
                if not session.connected or session.addr is None:
                    continue
                pkt = FeedbackPacket(
                    slot_index=session.slot,
                    large_motor=session.rumble[0],
                    small_motor=session.rumble[1],
                    led_r=session.lightbar[0],
                    led_g=session.lightbar[1],
                    led_b=session.lightbar[2],
                    flags=0,
                    layout_rev=self._get_layout_rev(session.slot),
                    echo_time_us=0,
                    server_seq=session.next_server_seq(),
                )
                to_send.append((session.addr, pkt))

        for addr, pkt in to_send:
            self._emit_feedback(addr, pkt)
        return len(to_send)

    def slots_used(self) -> int:
        with self._lock:
            return sum(1 for s in self._slots if s.connected)

    def get_controller(self, slot_index: int) -> Optional[BaseDS4Controller]:
        with self._lock:
            if 0 <= slot_index < self.max_slots:
                return self._slots[slot_index].controller
            return None

    def get_slots_snapshot(self, now_mono: Optional[float] = None) -> List[Dict[str, Any]]:
        now = time.monotonic() if now_mono is None else now_mono
        with self._lock:
            return [session.to_snapshot(now) for session in self._slots]

    def close_all(self) -> None:
        with self._lock:
            for session in self._slots:
                if session.connected:
                    self._release_slot_locked(session)
