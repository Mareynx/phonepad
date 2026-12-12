"""Direct ctypes wrapper for ViGEmClient.dll DualShock 4 extended reports.

Provides full DS4_REPORT_EX (63 bytes) support including 6-axis gyro/accel,
2-finger 12-bit touchpad with previous-touch velocity history, rumble & lightbar
callbacks, plus a drop-in MockDS4Manager for testing or driverless fallback.
Compatible with Python 3.7+.
"""

import ctypes
from ctypes import (
    CDLL,
    POINTER,
    Structure,
    Union,
    c_short,
    c_ubyte,
    c_uint,
    c_ushort,
    c_void_p,
)
import importlib.util
import logging
import os
import platform
import threading
from typing import Callable, List, Optional

from .protocol import (
    DS4_DPAD_NONE,
    TOUCH_FLAG_FINGER1,
    TOUCH_FLAG_FINGER2,
    InputPacket,
    pack_ds4_touch_xy,
)

LOGGER = logging.getLogger("phonepad.vigem")

# ViGEm error codes
VIGEM_ERROR_NONE = 0x20000000
VIGEM_ERROR_BUS_NOT_FOUND = 0xE0000001
VIGEM_ERROR_NO_FREE_SLOT = 0xE0000002
VIGEM_ERROR_INVALID_TARGET = 0xE0000003
VIGEM_ERROR_REMOVAL_FAILED = 0xE0000004
VIGEM_ERROR_ALREADY_CONNECTED = 0xE0000005
VIGEM_ERROR_TARGET_UNINITIALIZED = 0xE0000006
VIGEM_ERROR_TARGET_NOT_PLUGGED_IN = 0xE0000007
VIGEM_ERROR_BUS_VERSION_MISMATCH = 0xE0000008
VIGEM_ERROR_BUS_ACCESS_FAILED = 0xE0000009
VIGEM_ERROR_CALLBACK_ALREADY_REGISTERED = 0xE0000010
VIGEM_ERROR_CALLBACK_NOT_FOUND = 0xE0000011
VIGEM_ERROR_BUS_ALREADY_CONNECTED = 0xE0000012
VIGEM_ERROR_BUS_INVALID_HANDLE = 0xE0000013
VIGEM_ERROR_INVALID_PARAMETER = 0xE0000015
VIGEM_ERROR_NOT_SUPPORTED = 0xE0000016

# Callback type: (slot_index, large_motor, small_motor, led_r, led_g, led_b) -> None
FeedbackCallback = Callable[[int, int, int, int, int, int], None]


class ViGEmNotAvailableError(RuntimeError):
    """Raised when ViGEmClient.dll or the ViGEmBus kernel driver is unavailable."""


class DS4_LIGHTBAR_COLOR(Structure):
    """DualShock 4 RGB lightbar color passed in ViGEm notification callbacks."""

    _pack_ = 1
    _fields_ = [
        ("Red", c_ubyte),
        ("Green", c_ubyte),
        ("Blue", c_ubyte),
    ]


class DS4_TOUCH(Structure):
    """DualShock 4 9-byte touchpad packet (2 fingers x 12-bit X/Y)."""

    _pack_ = 1
    _fields_ = [
        ("bPacketCounter", c_ubyte),
        ("bIsUpTrackingNum1", c_ubyte),
        ("bTouchData1", c_ubyte * 3),
        ("bIsUpTrackingNum2", c_ubyte),
        ("bTouchData2", c_ubyte * 3),
    ]


class DS4_REPORT_EX_BODY(Structure):
    """DualShock 4 extended HID input report body (60 bytes)."""

    _pack_ = 1
    _fields_ = [
        ("bThumbLX", c_ubyte),
        ("bThumbLY", c_ubyte),
        ("bThumbRX", c_ubyte),
        ("bThumbRY", c_ubyte),
        ("wButtons", c_ushort),
        ("bSpecial", c_ubyte),
        ("bTriggerL", c_ubyte),
        ("bTriggerR", c_ubyte),
        ("wTimestamp", c_ushort),
        ("bBatteryLvl", c_ubyte),
        ("wGyroX", c_short),
        ("wGyroY", c_short),
        ("wGyroZ", c_short),
        ("wAccelX", c_short),
        ("wAccelY", c_short),
        ("wAccelZ", c_short),
        ("_bUnknown1", c_ubyte * 5),
        ("bBatteryLvlSpecial", c_ubyte),
        ("_bUnknown2", c_ubyte * 2),
        ("bTouchPacketsN", c_ubyte),
        ("sCurrentTouch", DS4_TOUCH),
        ("sPreviousTouch", DS4_TOUCH * 2),
    ]


class DS4_REPORT_EX(Union):
    """DualShock 4 complete 63-byte HID input report union."""

    _pack_ = 1
    _fields_ = [
        ("Report", DS4_REPORT_EX_BODY),
        ("ReportBuffer", c_ubyte * 63),
    ]


class _DS4_REPORT_EX_BYVAL(Structure):
    """63-byte Structure wrapper used only when falling back to by-value update_ex."""

    _pack_ = 1
    _fields_ = [("ReportBuffer", c_ubyte * 63)]


assert ctypes.sizeof(DS4_LIGHTBAR_COLOR) == 3, "DS4_LIGHTBAR_COLOR must be 3 bytes"
assert ctypes.sizeof(DS4_TOUCH) == 9, "DS4_TOUCH must be 9 bytes"
assert ctypes.sizeof(DS4_REPORT_EX_BODY) == 60, "DS4_REPORT_EX_BODY must be 60 bytes"
assert ctypes.sizeof(DS4_REPORT_EX) == 63, "DS4_REPORT_EX must be 63 bytes"
assert ctypes.sizeof(_DS4_REPORT_EX_BYVAL) == 63, "_DS4_REPORT_EX_BYVAL must be 63 bytes"


def _make_inactive_touch(counter: int = 0) -> DS4_TOUCH:
    touch = DS4_TOUCH()
    touch.bPacketCounter = counter & 0xFF
    touch.bIsUpTrackingNum1 = 0x80
    touch.bIsUpTrackingNum2 = 0x80
    return touch


def _copy_touch(src: DS4_TOUCH) -> DS4_TOUCH:
    dst = DS4_TOUCH()
    ctypes.memmove(ctypes.byref(dst), ctypes.byref(src), ctypes.sizeof(DS4_TOUCH))
    return dst


def compute_ds4_timestamp_ticks(timestamp_us: int) -> int:
    """Convert microseconds into DS4 16-bit 5.3333us ticks (exact 3/16 scaling)."""
    return int((int(timestamp_us) * 3) // 16) & 0xFFFF


class DS4ReportStateBuilder:
    """Stateful builder turning InputPacket streams into 63-byte DS4_REPORT_EX."""

    def __init__(self) -> None:
        self._report_counter = 0
        self._touch_counter = 0
        self._prev_touch_0 = _make_inactive_touch(0)
        self._prev_touch_1 = _make_inactive_touch(0)

    def build_input_report(self, pkt: InputPacket) -> DS4_REPORT_EX:
        report_ex = DS4_REPORT_EX()
        body = report_ex.Report

        # Sticks & triggers
        body.bThumbLX = pkt.lx & 0xFF
        body.bThumbLY = pkt.ly & 0xFF
        body.bThumbRX = pkt.rx & 0xFF
        body.bThumbRY = pkt.ry & 0xFF
        body.bTriggerL = pkt.l2 & 0xFF
        body.bTriggerR = pkt.r2 & 0xFF

        # Buttons (ensure D-pad low nibble is valid 0..8)
        dpad = pkt.buttons & 0x0F
        if dpad > DS4_DPAD_NONE:
            dpad = DS4_DPAD_NONE
        body.wButtons = (pkt.buttons & 0xFFF0) | dpad

        # Special buttons (bits 0..1) + 6-bit rolling report counter (bits 2..7)
        body.bSpecial = (pkt.special & 0x03) | ((self._report_counter & 0x3F) << 2)
        self._report_counter = (self._report_counter + 1) & 0x3F

        # Timestamp (5.3333 us per tick -> *3 // 16) and wired full battery status
        body.wTimestamp = compute_ds4_timestamp_ticks(pkt.timestamp_us)
        body.bBatteryLvl = 0xFF
        body.bBatteryLvlSpecial = 0x1B

        # 6-axis IMU (DS4 native scales)
        body.wGyroX = pkt.gyro_x
        body.wGyroY = pkt.gyro_y
        body.wGyroZ = pkt.gyro_z
        body.wAccelX = pkt.accel_x
        body.wAccelY = pkt.accel_y
        body.wAccelZ = pkt.accel_z

        # Touchpad: build current touch and shift previous touches for velocity
        current_touch = DS4_TOUCH()
        current_touch.bPacketCounter = self._touch_counter & 0xFF
        self._touch_counter = (self._touch_counter + 1) & 0xFF

        f1_active = bool(pkt.touch_flags & TOUCH_FLAG_FINGER1)
        current_touch.bIsUpTrackingNum1 = (0x00 if f1_active else 0x80) | (pkt.f1_id & 0x7F)
        b0, b1, b2 = pack_ds4_touch_xy(pkt.f1_x, pkt.f1_y)
        current_touch.bTouchData1[0] = b0
        current_touch.bTouchData1[1] = b1
        current_touch.bTouchData1[2] = b2

        f2_active = bool(pkt.touch_flags & TOUCH_FLAG_FINGER2)
        current_touch.bIsUpTrackingNum2 = (0x00 if f2_active else 0x80) | (pkt.f2_id & 0x7F)
        c0, c1, c2 = pack_ds4_touch_xy(pkt.f2_x, pkt.f2_y)
        current_touch.bTouchData2[0] = c0
        current_touch.bTouchData2[1] = c1
        current_touch.bTouchData2[2] = c2

        body.bTouchPacketsN = 1
        body.sCurrentTouch = current_touch
        body.sPreviousTouch[0] = _copy_touch(self._prev_touch_0)
        body.sPreviousTouch[1] = _copy_touch(self._prev_touch_1)

        self._prev_touch_1 = _copy_touch(self._prev_touch_0)
        self._prev_touch_0 = _copy_touch(current_touch)
        return report_ex

    def build_neutral_report(self, timestamp_us: int = 0) -> DS4_REPORT_EX:
        return self.build_input_report(InputPacket.neutral(timestamp_us=timestamp_us))


def find_vigem_dll() -> Optional[str]:
    """Locate ViGEmClient.dll in pc_host/bin or the installed vgamepad package.

    Uses importlib.util.find_spec so vgamepad.__init__ is NOT imported
    (importing vgamepad immediately attempts to connect to ViGEmBus).
    """
    arch = "x64" if platform.architecture()[0] == "64bit" else "x86"
    candidates = []  # type: List[str]

    pkg_dir = os.path.dirname(os.path.abspath(__file__))
    candidates.append(os.path.join(pkg_dir, "bin", "ViGEmClient.dll"))
    candidates.append(os.path.join(pkg_dir, "bin", arch, "ViGEmClient.dll"))

    try:
        spec = importlib.util.find_spec("vgamepad")
        if spec is not None and spec.origin:
            vg_root = os.path.dirname(os.path.abspath(spec.origin))
            candidates.append(
                os.path.join(vg_root, "win", "vigem", "client", arch, "ViGEmClient.dll")
            )
            for root, _dirs, files in os.walk(vg_root):
                if "ViGEmClient.dll" in files and os.path.basename(root).lower() == arch:
                    path = os.path.join(root, "ViGEmClient.dll")
                    if path not in candidates:
                        candidates.append(path)
    except Exception:
        pass

    for path in candidates:
        if os.path.isfile(path):
            return path
    return None


class BaseDS4Controller:
    """Common interface for VirtualDS4Controller and MockDS4Controller."""

    def __init__(self, slot_index: int, feedback_cb: Optional[FeedbackCallback] = None) -> None:
        self.slot_index = slot_index
        self._feedback_cb = feedback_cb
        self._builder = DS4ReportStateBuilder()
        self.last_report = None  # type: Optional[DS4_REPORT_EX]
        self._closed = False

    def submit_input(self, pkt: InputPacket) -> None:
        raise NotImplementedError

    def reset_neutral(self) -> None:
        raise NotImplementedError

    def close(self) -> None:
        raise NotImplementedError


class BaseDS4Manager:
    """Common interface for ViGEmDS4Manager and MockDS4Manager."""

    mode = "unknown"

    def create_controller(
        self, slot_index: int, feedback_cb: Optional[FeedbackCallback] = None
    ) -> BaseDS4Controller:
        raise NotImplementedError

    def close(self) -> None:
        raise NotImplementedError


class _ViGEmBindings:
    """Thin ctypes binding wrapper around a loaded ViGEmClient.dll."""

    def __init__(self, dll_path: str) -> None:
        self.dll_path = dll_path
        self.lib = CDLL(dll_path)

        self.vigem_alloc = self.lib.vigem_alloc
        self.vigem_alloc.argtypes = ()
        self.vigem_alloc.restype = c_void_p

        self.vigem_free = self.lib.vigem_free
        self.vigem_free.argtypes = (c_void_p,)
        self.vigem_free.restype = None

        self.vigem_connect = self.lib.vigem_connect
        self.vigem_connect.argtypes = (c_void_p,)
        self.vigem_connect.restype = c_uint

        self.vigem_disconnect = self.lib.vigem_disconnect
        self.vigem_disconnect.argtypes = (c_void_p,)
        self.vigem_disconnect.restype = None

        self.vigem_target_ds4_alloc = self.lib.vigem_target_ds4_alloc
        self.vigem_target_ds4_alloc.argtypes = ()
        self.vigem_target_ds4_alloc.restype = c_void_p

        self.vigem_target_free = self.lib.vigem_target_free
        self.vigem_target_free.argtypes = (c_void_p,)
        self.vigem_target_free.restype = None

        self.vigem_target_add = self.lib.vigem_target_add
        self.vigem_target_add.argtypes = (c_void_p, c_void_p)
        self.vigem_target_add.restype = c_uint

        self.vigem_target_remove = self.lib.vigem_target_remove
        self.vigem_target_remove.argtypes = (c_void_p, c_void_p)
        self.vigem_target_remove.restype = c_uint

        self.vigem_target_ds4_register_notification = (
            self.lib.vigem_target_ds4_register_notification
        )
        self.vigem_target_ds4_register_notification.argtypes = (
            c_void_p,
            c_void_p,
            c_void_p,
            c_void_p,
        )
        self.vigem_target_ds4_register_notification.restype = c_uint

        self.vigem_target_ds4_unregister_notification = (
            self.lib.vigem_target_ds4_unregister_notification
        )
        self.vigem_target_ds4_unregister_notification.argtypes = (c_void_p,)
        self.vigem_target_ds4_unregister_notification.restype = None

        if hasattr(self.lib, "vigem_target_ds4_update_ex_ptr"):
            self._use_ex_ptr = True
            self.vigem_target_ds4_update_ex_ptr = self.lib.vigem_target_ds4_update_ex_ptr
            self.vigem_target_ds4_update_ex_ptr.argtypes = (
                c_void_p,
                c_void_p,
                POINTER(DS4_REPORT_EX),
            )
            self.vigem_target_ds4_update_ex_ptr.restype = c_uint
            self.vigem_target_ds4_update_ex = None
        else:
            self._use_ex_ptr = False
            self.vigem_target_ds4_update_ex_ptr = None
            self.vigem_target_ds4_update_ex = self.lib.vigem_target_ds4_update_ex
            self.vigem_target_ds4_update_ex.argtypes = (
                c_void_p,
                c_void_p,
                _DS4_REPORT_EX_BYVAL,
            )
            self.vigem_target_ds4_update_ex.restype = c_uint

    def update_ds4_ex(self, client: c_void_p, target: c_void_p, report_ex: DS4_REPORT_EX) -> int:
        if self._use_ex_ptr:
            return int(self.vigem_target_ds4_update_ex_ptr(client, target, ctypes.byref(report_ex)))
        raw = _DS4_REPORT_EX_BYVAL.from_buffer_copy(report_ex)
        return int(self.vigem_target_ds4_update_ex(client, target, raw))


if hasattr(ctypes, "WINFUNCTYPE"):
    _DS4_NOTIFICATION_FUNC = ctypes.WINFUNCTYPE(
        None, c_void_p, c_void_p, c_ubyte, c_ubyte, DS4_LIGHTBAR_COLOR, c_void_p
    )
else:
    _DS4_NOTIFICATION_FUNC = ctypes.CFUNCTYPE(
        None, c_void_p, c_void_p, c_ubyte, c_ubyte, DS4_LIGHTBAR_COLOR, c_void_p
    )


class VirtualDS4Controller(BaseDS4Controller):
    """Live DualShock 4 virtual controller attached to ViGEmBus."""

    def __init__(
        self,
        bindings: _ViGEmBindings,
        client: c_void_p,
        slot_index: int,
        feedback_cb: Optional[FeedbackCallback] = None,
    ) -> None:
        super().__init__(slot_index=slot_index, feedback_cb=feedback_cb)
        self._bindings = bindings
        self._client = client
        self._lock = threading.Lock()
        self._c_callback = None

        self._target = self._bindings.vigem_target_ds4_alloc()
        if not self._target:
            raise ViGEmNotAvailableError("vigem_target_ds4_alloc returned NULL")

        err = self._bindings.vigem_target_add(self._client, self._target)
        if err != VIGEM_ERROR_NONE:
            self._bindings.vigem_target_free(self._target)
            self._target = None
            raise ViGEmNotAvailableError(
                "vigem_target_add failed with error 0x{:08X}".format(err)
            )

        if self._feedback_cb is not None:
            self._register_notification()

        self.reset_neutral()

    def _register_notification(self) -> None:
        def _on_notification(_client, _target, large_motor, small_motor, lightbar_color, _user):
            try:
                cb = self._feedback_cb
                if cb is not None and not self._closed:
                    cb(
                        self.slot_index,
                        int(large_motor),
                        int(small_motor),
                        int(lightbar_color.Red),
                        int(lightbar_color.Green),
                        int(lightbar_color.Blue),
                    )
            except Exception:
                LOGGER.exception("Unhandled exception inside DS4 notification callback")

        # Keep strong reference on self so GC never frees the C trampoline
        self._c_callback = _DS4_NOTIFICATION_FUNC(_on_notification)
        err = self._bindings.vigem_target_ds4_register_notification(
            self._client, self._target, self._c_callback, None
        )
        if err != VIGEM_ERROR_NONE:
            LOGGER.warning(
                "vigem_target_ds4_register_notification failed for slot %d: 0x%08X",
                self.slot_index,
                err,
            )
            self._c_callback = None

    def submit_input(self, pkt: InputPacket) -> None:
        with self._lock:
            if self._closed or not self._target:
                return
            report_ex = self._builder.build_input_report(pkt)
            self.last_report = report_ex
            err = self._bindings.update_ds4_ex(self._client, self._target, report_ex)
            if err != VIGEM_ERROR_NONE:
                LOGGER.warning(
                    "vigem_target_ds4_update_ex failed for slot %d: 0x%08X",
                    self.slot_index,
                    err,
                )

    def reset_neutral(self) -> None:
        with self._lock:
            if self._closed or not self._target:
                return
            report_ex = self._builder.build_neutral_report()
            self.last_report = report_ex
            self._bindings.update_ds4_ex(self._client, self._target, report_ex)

    def close(self) -> None:
        with self._lock:
            if self._closed:
                return
            self._closed = True
            target = self._target
            self._target = None
            if target:
                try:
                    if self._c_callback is not None:
                        self._bindings.vigem_target_ds4_unregister_notification(target)
                except Exception:
                    LOGGER.exception("Failed to unregister DS4 notification")
                self._c_callback = None
                try:
                    self._bindings.vigem_target_remove(self._client, target)
                except Exception:
                    LOGGER.exception("Failed to remove DS4 target")
                try:
                    self._bindings.vigem_target_free(target)
                except Exception:
                    LOGGER.exception("Failed to free DS4 target")


class ViGEmDS4Manager(BaseDS4Manager):
    """Manages the ViGEmBus client connection and virtual DS4 controllers."""

    mode = "vigem"

    def __init__(self, dll_path: Optional[str] = None) -> None:
        if os.name != "nt":
            raise ViGEmNotAvailableError("ViGEmBus is only supported on Windows.")

        resolved = dll_path or find_vigem_dll()
        if not resolved or not os.path.isfile(resolved):
            raise ViGEmNotAvailableError(
                "ViGEmClient.dll was not found. Install vgamepad or place ViGEmClient.dll in pc_host/bin/."
            )

        try:
            self._bindings = _ViGEmBindings(resolved)
        except OSError as exc:
            raise ViGEmNotAvailableError(
                "Failed to load ViGEmClient.dll ({}): {}".format(resolved, exc)
            ) from exc

        self._client = self._bindings.vigem_alloc()
        if not self._client:
            raise ViGEmNotAvailableError("vigem_alloc() failed.")

        err = self._bindings.vigem_connect(self._client)
        if err != VIGEM_ERROR_NONE:
            self._bindings.vigem_free(self._client)
            self._client = None
            if err == VIGEM_ERROR_BUS_NOT_FOUND:
                raise ViGEmNotAvailableError(
                    "ViGEmBus kernel driver is not installed (VIGEM_ERROR_BUS_NOT_FOUND). "
                    "Run scripts/setup_windows.ps1 as Administrator to install ViGEmBus."
                )
            raise ViGEmNotAvailableError(
                "vigem_connect() failed with ViGEm error 0x{:08X}.".format(err)
            )

        self._lock = threading.Lock()
        self._controllers = []  # type: List[VirtualDS4Controller]
        self._closed = False
        LOGGER.info("Connected to ViGEmBus using %s", resolved)

    def create_controller(
        self, slot_index: int, feedback_cb: Optional[FeedbackCallback] = None
    ) -> VirtualDS4Controller:
        with self._lock:
            if self._closed or not self._client:
                raise ViGEmNotAvailableError("ViGEmDS4Manager is closed.")
            ctrl = VirtualDS4Controller(
                bindings=self._bindings,
                client=self._client,
                slot_index=slot_index,
                feedback_cb=feedback_cb,
            )
            self._controllers.append(ctrl)
            return ctrl

    def close(self) -> None:
        with self._lock:
            if self._closed:
                return
            self._closed = True
            controllers = list(self._controllers)
            self._controllers.clear()
        for ctrl in controllers:
            try:
                ctrl.close()
            except Exception:
                LOGGER.exception("Error closing virtual DS4 controller")
        if self._client:
            try:
                self._bindings.vigem_disconnect(self._client)
            except Exception:
                LOGGER.exception("Error disconnecting from ViGEmBus")
            try:
                self._bindings.vigem_free(self._client)
            except Exception:
                LOGGER.exception("Error freeing ViGEm client")
            self._client = None


class MockDS4Controller(BaseDS4Controller):
    """In-memory mock DS4 controller producing exact 63-byte DS4_REPORT_EX reports."""

    def __init__(self, slot_index: int, feedback_cb: Optional[FeedbackCallback] = None) -> None:
        super().__init__(slot_index=slot_index, feedback_cb=feedback_cb)
        self._lock = threading.Lock()
        self.submit_count = 0
        self.neutral_count = 0
        self.reset_neutral()

    def submit_input(self, pkt: InputPacket) -> None:
        with self._lock:
            if self._closed:
                return
            self.last_report = self._builder.build_input_report(pkt)
            self.submit_count += 1

    def reset_neutral(self) -> None:
        with self._lock:
            if self._closed:
                return
            self.last_report = self._builder.build_neutral_report()
            self.neutral_count += 1

    def simulate_feedback(
        self, large: int, small: int, r: int, g: int, b: int
    ) -> None:
        """Simulate a game sending rumble & lightbar feedback from ViGEmBus."""
        if self._closed:
            return
        cb = self._feedback_cb
        if cb is not None:
            cb(
                self.slot_index,
                int(large) & 0xFF,
                int(small) & 0xFF,
                int(r) & 0xFF,
                int(g) & 0xFF,
                int(b) & 0xFF,
            )

    def close(self) -> None:
        with self._lock:
            self._closed = True


class MockDS4Manager(BaseDS4Manager):
    """Drop-in mock controller manager for automated testing and driverless fallback."""

    mode = "mock"

    def __init__(self) -> None:
        self._lock = threading.Lock()
        self.controllers = {}  # type: dict

    def create_controller(
        self, slot_index: int, feedback_cb: Optional[FeedbackCallback] = None
    ) -> MockDS4Controller:
        with self._lock:
            ctrl = MockDS4Controller(slot_index=slot_index, feedback_cb=feedback_cb)
            self.controllers[slot_index] = ctrl
            return ctrl

    def close(self) -> None:
        with self._lock:
            ctrls = list(self.controllers.values())
            self.controllers.clear()
        for ctrl in ctrls:
            ctrl.close()
