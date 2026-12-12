"""Thread-safe YAML custom controller layout store and disk hot-reloader.

Manages built-in and user-defined YAML controller layouts in `pc_host/layouts/`,
validates every layout and control against PROTOCOL_CONTRACT.md Section 5,
tracks global and per-slot layout overrides, maintains a monotonic 1..255
`layout_rev`, and hot-reloads manual `.yaml` file edits on disk.

Compatible with Python 3.7+.
"""

import copy
import hashlib
import logging
import math
import os
import re
import threading
from typing import Any, Callable, Dict, FrozenSet, List, Optional, Set, Tuple

import yaml

LOGGER = logging.getLogger("phonepad.layouts")

GLOBAL_SENTINEL = "__global__"

BUILTIN_ORDER = (
    "ds4_default",
    "wii_dolphin",
    "wii_nunchuk",
    "racing_arcade",
)  # type: Tuple[str, ...]

BUILTIN_IDS = frozenset(BUILTIN_ORDER)  # type: FrozenSet[str]

VALID_ORIENTATIONS = frozenset({"landscape", "portrait"})  # type: FrozenSet[str]
VALID_IMU_PROFILES = frozenset({"ds4_landscape", "wii_portrait"})  # type: FrozenSet[str]
VALID_CONTROL_TYPES = frozenset(
    {"dpad", "stick", "button", "trigger", "touchpad"}
)  # type: FrozenSet[str]
VALID_BINDINGS = frozenset(
    {
        "dpad",
        "left_stick",
        "right_stick",
        "touchpad",
        "cross",
        "circle",
        "square",
        "triangle",
        "l1",
        "r1",
        "l2",
        "r2",
        "l3",
        "r3",
        "share",
        "options",
        "ps",
        "touchpad_click",
    }
)  # type: FrozenSet[str]
VALID_SHAPES = frozenset({"cross", "circle", "rect", "pill"})  # type: FrozenSet[str]
VALID_ACCENTS = frozenset(
    {"default", "vermilion", "mint", "emerald", "coral", "cobalt", "orchid"}
)  # type: FrozenSet[str]
VALID_GLYPHS = frozenset(
    {"none", "cross", "circle", "square", "triangle", "home"}
)  # type: FrozenSet[str]

DEFAULT_SHAPE_FOR_TYPE = {
    "dpad": "cross",
    "stick": "circle",
    "button": "circle",
    "trigger": "rect",
    "touchpad": "rect",
}  # type: Dict[str, str]

COORD_MIN = 0.02
COORD_MAX = 0.98
SIZE_MIN = 0.04
SIZE_MAX = 0.70
MAX_CONTROLS = 64
MAX_SLOTS = 8
MAX_ID_LEN = 64
MAX_NAME_LEN = 80
MAX_DESC_LEN = 240
MAX_LABEL_LEN = 32

_ID_STRICT_RE = re.compile(r"^[a-z0-9_-]+$")
_ID_INVALID_CHARS_RE = re.compile(r"[^a-z0-9_-]+")
_MULTI_UNDERSCORE_RE = re.compile(r"_+")


def _ctrl(
    ctrl_id: str,
    ctrl_type: str,
    binding: str,
    label: str,
    x: float,
    y: float,
    size: float,
    height: Optional[float] = None,
    shape: Optional[str] = None,
    accent: str = "default",
    glyph: str = "none",
) -> Dict[str, Any]:
    return {
        "id": ctrl_id,
        "type": ctrl_type,
        "binding": binding,
        "label": label,
        "glyph": glyph,
        "x": x,
        "y": y,
        "size": size,
        "height": size if height is None else height,
        "shape": DEFAULT_SHAPE_FOR_TYPE[ctrl_type] if shape is None else shape,
        "accent": accent,
    }


BUILTIN_PRESETS = {
    "ds4_default": {
        "id": "ds4_default",
        "name": "DualShock 4 Classic",
        "orientation": "landscape",
        "imu_profile": "ds4_landscape",
        "description": "Ergonomic landscape DualShock 4 with tall analog L2/R2 triggers and 2-finger touchpad",
        "controls": [
            # Tall side-by-side shoulder analog triggers (L2/R2) & bumpers (L1/R1)
            _ctrl("l2", "trigger", "l2", "L2", 0.085, 0.17, 0.14, 0.28, "rect", "vermilion"),
            _ctrl("l1", "button", "l1", "L1", 0.225, 0.10, 0.12, 0.14, "pill", "default"),
            _ctrl("r2", "trigger", "r2", "R2", 0.915, 0.17, 0.14, 0.28, "rect", "vermilion"),
            _ctrl("r1", "button", "r1", "R1", 0.775, 0.10, 0.12, 0.14, "pill", "default"),
            # Center touchpad, click pill & SHARE / PS / OPTIONS row
            _ctrl("touchpad", "touchpad", "touchpad", "TOUCHPAD", 0.50, 0.18, 0.28, 0.26, "rect", "default"),
            _ctrl("touchpad_click", "button", "touchpad_click", "PAD CLICK", 0.50, 0.36, 0.18, 0.075, "pill", "default"),
            _ctrl("share", "button", "share", "SHARE", 0.395, 0.48, 0.09, 0.085, "pill", "default"),
            _ctrl("ps", "button", "ps", "PS", 0.50, 0.48, 0.105, 0.105, "circle", "vermilion", "home"),
            _ctrl("options", "button", "options", "OPTIONS", 0.605, 0.48, 0.09, 0.085, "pill", "default"),
            # Left cluster: 8-way D-Pad, Left Analog Stick & L3
            _ctrl("dpad", "dpad", "dpad", "D-PAD", 0.115, 0.58, 0.35, 0.35, "cross", "default"),
            _ctrl("left_stick", "stick", "left_stick", "L", 0.305, 0.74, 0.34, 0.34, "circle", "default"),
            _ctrl("l3", "button", "l3", "L3", 0.115, 0.88, 0.095, 0.085, "pill", "default"),
            # Right cluster: 4 PlayStation face buttons, Right Analog Stick & R3
            _ctrl("triangle", "button", "triangle", "", 0.885, 0.43, 0.145, 0.145, "circle", "emerald", "triangle"),
            _ctrl("circle", "button", "circle", "", 0.95, 0.58, 0.145, 0.145, "circle", "coral", "circle"),
            _ctrl("cross", "button", "cross", "", 0.885, 0.73, 0.145, 0.145, "circle", "cobalt", "cross"),
            _ctrl("square", "button", "square", "", 0.82, 0.58, 0.145, 0.145, "circle", "orchid", "square"),
            _ctrl("right_stick", "stick", "right_stick", "R", 0.695, 0.74, 0.34, 0.34, "circle", "default"),
            _ctrl("r3", "button", "r3", "R3", 0.885, 0.88, 0.095, 0.085, "pill", "default"),
        ],
    },
    "wii_dolphin": {
        "id": "wii_dolphin",
        "name": "Wii Remote (Dolphin)",
        "orientation": "portrait",
        "imu_profile": "wii_portrait",
        "description": "Portrait Wii Remote with pointer gyro, dual L/R B trigger wings, and Dolphin bindings",
        "controls": [
            _ctrl("dpad", "dpad", "dpad", "D-PAD", 0.50, 0.17, 0.38, 0.38, "cross", "default"),
            _ctrl("a_btn", "button", "cross", "A", 0.50, 0.39, 0.30, 0.30, "circle", "mint"),
            _ctrl("b_left", "button", "r2", "B", 0.14, 0.39, 0.22, 0.18, "pill", "vermilion"),
            _ctrl("b_right", "button", "r2", "B", 0.86, 0.39, 0.22, 0.18, "pill", "vermilion"),
            _ctrl("minus", "button", "share", "-", 0.20, 0.56, 0.15, 0.15, "circle", "default"),
            _ctrl("home", "button", "ps", "HOME", 0.50, 0.56, 0.16, 0.16, "circle", "cobalt", "home"),
            _ctrl("plus", "button", "options", "+", 0.80, 0.56, 0.15, 0.15, "circle", "default"),
            _ctrl("btn_1", "button", "square", "1", 0.50, 0.70, 0.18, 0.18, "circle", "default"),
            _ctrl("btn_2", "button", "circle", "2", 0.50, 0.82, 0.18, 0.18, "circle", "default"),
            _ctrl("recenter", "button", "r3", "RECENTER · R3", 0.50, 0.93, 0.54, 0.065, "pill", "vermilion"),
        ],
    },
    "wii_nunchuk": {
        "id": "wii_nunchuk",
        "name": "Wii Remote + Nunchuk",
        "orientation": "portrait",
        "imu_profile": "wii_portrait",
        "description": "Portrait Wii Remote paired with lower Nunchuk analog stick, C button, and Z trigger",
        "controls": [
            # Upper Wii Remote controls
            _ctrl("dpad", "dpad", "dpad", "D-PAD", 0.50, 0.14, 0.32, 0.32, "cross", "default"),
            _ctrl("a_btn", "button", "cross", "A", 0.50, 0.33, 0.26, 0.26, "circle", "mint"),
            _ctrl("b_left", "button", "r2", "B", 0.14, 0.33, 0.22, 0.15, "pill", "vermilion"),
            _ctrl("b_right", "button", "r2", "B", 0.86, 0.33, 0.22, 0.15, "pill", "vermilion"),
            _ctrl("minus", "button", "share", "-", 0.20, 0.47, 0.14, 0.14, "circle", "default"),
            _ctrl("home", "button", "ps", "HOME", 0.50, 0.47, 0.15, 0.15, "circle", "cobalt", "home"),
            _ctrl("plus", "button", "options", "+", 0.80, 0.47, 0.14, 0.14, "circle", "default"),
            # Compact 1 / RECENTER / 2 row
            _ctrl("btn_1", "button", "square", "1", 0.18, 0.58, 0.14, 0.14, "circle", "default"),
            _ctrl("recenter", "button", "r3", "RECENTER · R3", 0.50, 0.58, 0.38, 0.06, "pill", "vermilion"),
            _ctrl("btn_2", "button", "circle", "2", 0.82, 0.58, 0.14, 0.14, "circle", "default"),
            # Lower Nunchuk cluster: Left Analog Stick + C (L1) + Z (L2)
            _ctrl("nunchuk_stick", "stick", "left_stick", "STICK", 0.34, 0.81, 0.44, 0.44, "circle", "default"),
            _ctrl("btn_c", "button", "l1", "C", 0.78, 0.73, 0.28, 0.09, "pill", "mint"),
            _ctrl("btn_z", "trigger", "l2", "Z", 0.78, 0.87, 0.28, 0.13, "rect", "vermilion"),
        ],
    },
    "racing_arcade": {
        "id": "racing_arcade",
        "name": "Racing / Arcade",
        "orientation": "landscape",
        "imu_profile": "ds4_landscape",
        "description": "Oversized steering stick, tall edge analog GAS/BRAKE triggers, drift/item bumpers, and boost pads",
        "controls": [
            # Tall left/right vertical analog pedals
            _ctrl("brake", "trigger", "l2", "BRAKE (L2)", 0.09, 0.58, 0.14, 0.58, "rect", "coral"),
            _ctrl("gas", "trigger", "r2", "GAS (R2)", 0.91, 0.58, 0.14, 0.58, "rect", "mint"),
            # Top bumpers & system row
            _ctrl("drift", "button", "l1", "DRIFT (L1)", 0.16, 0.13, 0.22, 0.12, "pill", "vermilion"),
            _ctrl("item", "button", "r1", "ITEM (R1)", 0.84, 0.13, 0.22, 0.12, "pill", "vermilion"),
            _ctrl("share", "button", "share", "VIEW", 0.40, 0.11, 0.10, 0.09, "pill", "default"),
            _ctrl("ps", "button", "ps", "PS", 0.50, 0.11, 0.11, 0.11, "circle", "vermilion", "home"),
            _ctrl("options", "button", "options", "PAUSE", 0.60, 0.11, 0.10, 0.09, "pill", "default"),
            # Oversized left steering stick
            _ctrl("steer_stick", "stick", "left_stick", "STEER", 0.31, 0.60, 0.48, 0.48, "circle", "default"),
            # Large right arcade face pads
            _ctrl("boost", "button", "cross", "BOOST", 0.69, 0.46, 0.24, 0.24, "circle", "cobalt", "cross"),
            _ctrl("look_back", "button", "circle", "LOOK BACK", 0.69, 0.76, 0.22, 0.22, "circle", "coral", "circle"),
        ],
    },
}  # type: Dict[str, Dict[str, Any]]


def sanitize_id(raw_id: Any, allow_global: bool = False) -> str:
    """Sanitize a layout or control identifier to lowercase `[a-z0-9_-]+`."""
    if not isinstance(raw_id, str):
        raise ValueError("Identifier must be a non-empty string")
    stripped = raw_id.strip().lower()
    if not stripped:
        raise ValueError("Identifier must not be empty")
    if stripped == GLOBAL_SENTINEL:
        if allow_global:
            return GLOBAL_SENTINEL
        raise ValueError("Identifier '{}' is reserved".format(GLOBAL_SENTINEL))
    cleaned = _ID_INVALID_CHARS_RE.sub("_", stripped)
    cleaned = _MULTI_UNDERSCORE_RE.sub("_", cleaned).strip("_-")
    if len(cleaned) > MAX_ID_LEN:
        cleaned = cleaned[:MAX_ID_LEN].rstrip("_-")
    if not cleaned or not _ID_STRICT_RE.match(cleaned):
        raise ValueError("Invalid identifier: {!r}".format(raw_id))
    if cleaned == GLOBAL_SENTINEL and not allow_global:
        raise ValueError("Identifier '{}' is reserved".format(GLOBAL_SENTINEL))
    return cleaned


def _clamp_float(value: Any, field_name: str, low: float, high: float) -> float:
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ValueError("Field '{}' must be a number".format(field_name))
    fval = float(value)
    if math.isnan(fval) or math.isinf(fval):
        raise ValueError("Field '{}' must be finite".format(field_name))
    if fval < low:
        fval = low
    elif fval > high:
        fval = high
    return round(fval, 4)


def validate_control(raw: Any, index: int = 0) -> Dict[str, Any]:
    """Validate and normalize a single control dictionary."""
    if not isinstance(raw, dict):
        raise ValueError("Control #{} must be an object".format(index))

    ctrl_id = sanitize_id(raw.get("id"))

    ctrl_type = raw.get("type")
    if not isinstance(ctrl_type, str) or ctrl_type not in VALID_CONTROL_TYPES:
        raise ValueError(
            "Control '{}' has invalid type {!r}; expected one of {}".format(
                ctrl_id, ctrl_type, sorted(VALID_CONTROL_TYPES)
            )
        )

    binding = raw.get("binding")
    if not isinstance(binding, str) or binding not in VALID_BINDINGS:
        raise ValueError(
            "Control '{}' has invalid binding {!r}; expected one of {}".format(
                ctrl_id, binding, sorted(VALID_BINDINGS)
            )
        )

    raw_label = raw.get("label", "")
    if raw_label is None:
        raw_label = ""
    if not isinstance(raw_label, str):
        raise ValueError("Control '{}' label must be a string".format(ctrl_id))
    label = raw_label.strip()[:MAX_LABEL_LEN]

    raw_glyph = raw.get("glyph", "none")
    if raw_glyph is None:
        raw_glyph = "none"
    if not isinstance(raw_glyph, str) or raw_glyph not in VALID_GLYPHS:
        raise ValueError(
            "Control '{}' has invalid glyph {!r}; expected one of {}".format(
                ctrl_id, raw_glyph, sorted(VALID_GLYPHS)
            )
        )

    x = _clamp_float(raw.get("x"), "x", COORD_MIN, COORD_MAX)
    y = _clamp_float(raw.get("y"), "y", COORD_MIN, COORD_MAX)
    size = _clamp_float(raw.get("size"), "size", SIZE_MIN, SIZE_MAX)

    raw_height = raw.get("height")
    if raw_height is None:
        height = size
    else:
        height = _clamp_float(raw_height, "height", SIZE_MIN, SIZE_MAX)

    raw_shape = raw.get("shape")
    if raw_shape is None:
        shape = DEFAULT_SHAPE_FOR_TYPE[ctrl_type]
    elif not isinstance(raw_shape, str) or raw_shape not in VALID_SHAPES:
        raise ValueError(
            "Control '{}' has invalid shape {!r}; expected one of {}".format(
                ctrl_id, raw_shape, sorted(VALID_SHAPES)
            )
        )
    else:
        shape = raw_shape

    raw_accent = raw.get("accent", "default")
    if raw_accent is None:
        raw_accent = "default"
    if not isinstance(raw_accent, str) or raw_accent not in VALID_ACCENTS:
        raise ValueError(
            "Control '{}' has invalid accent {!r}; expected one of {}".format(
                ctrl_id, raw_accent, sorted(VALID_ACCENTS)
            )
        )

    raw_invert_axis = raw.get("invert_axis", False)
    raw_invert_fill = raw.get("invert_fill", False)
    if not isinstance(raw_invert_axis, bool):
        raise ValueError("Control #{} 'invert_axis' must be a boolean".format(index))
    if not isinstance(raw_invert_fill, bool):
        raise ValueError("Control #{} 'invert_fill' must be a boolean".format(index))

    out_ctrl = {
        "id": ctrl_id,
        "type": ctrl_type,
        "binding": binding,
        "label": label,
        "glyph": raw_glyph,
        "x": x,
        "y": y,
        "size": size,
        "height": height,
        "shape": shape,
        "accent": raw_accent,
    }
    if ctrl_type == "trigger" or raw_invert_axis or raw_invert_fill:
        out_ctrl["invert_axis"] = raw_invert_axis
        out_ctrl["invert_fill"] = raw_invert_fill
    return out_ctrl


def validate_layout(raw: Any, fallback_id: Optional[str] = None) -> Dict[str, Any]:
    """Validate and normalize a full layout dictionary according to Section 5."""
    if not isinstance(raw, dict):
        raise ValueError("Layout must be a YAML/JSON object")

    raw_id = raw.get("id")
    if raw_id is None or (isinstance(raw_id, str) and not raw_id.strip()):
        raw_id = fallback_id
    layout_id = sanitize_id(raw_id)

    raw_name = raw.get("name")
    if not isinstance(raw_name, str) or not raw_name.strip():
        raise ValueError("Layout '{}' must have a non-empty 'name'".format(layout_id))
    name = raw_name.strip()[:MAX_NAME_LEN]

    orientation = raw.get("orientation")
    if not isinstance(orientation, str) or orientation not in VALID_ORIENTATIONS:
        raise ValueError(
            "Layout '{}' has invalid orientation {!r}; expected one of {}".format(
                layout_id, orientation, sorted(VALID_ORIENTATIONS)
            )
        )

    raw_imu = raw.get("imu_profile")
    if raw_imu is None:
        imu_profile = "wii_portrait" if orientation == "portrait" else "ds4_landscape"
    elif not isinstance(raw_imu, str) or raw_imu not in VALID_IMU_PROFILES:
        raise ValueError(
            "Layout '{}' has invalid imu_profile {!r}; expected one of {}".format(
                layout_id, raw_imu, sorted(VALID_IMU_PROFILES)
            )
        )
    else:
        imu_profile = raw_imu

    raw_desc = raw.get("description", "")
    if raw_desc is None:
        raw_desc = ""
    if not isinstance(raw_desc, str):
        raise ValueError("Layout '{}' description must be a string".format(layout_id))
    description = raw_desc.strip()[:MAX_DESC_LEN]

    raw_controls = raw.get("controls")
    if not isinstance(raw_controls, list) or len(raw_controls) == 0:
        raise ValueError("Layout '{}' must define a non-empty 'controls' list".format(layout_id))
    if len(raw_controls) > MAX_CONTROLS:
        raise ValueError(
            "Layout '{}' exceeds maximum of {} controls".format(layout_id, MAX_CONTROLS)
        )

    controls = []  # type: List[Dict[str, Any]]
    seen_ids = set()  # type: Set[str]
    for idx, item in enumerate(raw_controls):
        ctrl = validate_control(item, index=idx)
        if ctrl["id"] in seen_ids:
            raise ValueError(
                "Layout '{}' contains duplicate control id '{}'".format(layout_id, ctrl["id"])
            )
        seen_ids.add(ctrl["id"])
        controls.append(ctrl)

    return {
        "id": layout_id,
        "name": name,
        "orientation": orientation,
        "imu_profile": imu_profile,
        "description": description,
        "controls": controls,
    }


def dump_layout_yaml(layout: Dict[str, Any]) -> str:
    """Serialize a validated layout dict into clean human-readable YAML."""
    ordered = {
        "id": layout["id"],
        "name": layout["name"],
        "orientation": layout["orientation"],
        "imu_profile": layout["imu_profile"],
        "description": layout.get("description", ""),
        "controls": layout["controls"],
    }
    return yaml.safe_dump(
        ordered,
        sort_keys=False,
        allow_unicode=True,
        default_flow_style=False,
        width=120,
    )


def _validate_slot_index(slot: Optional[int]) -> Optional[int]:
    if slot is None:
        return None
    if isinstance(slot, bool):
        raise ValueError("Slot index must be an integer 0..{}".format(MAX_SLOTS - 1))
    try:
        idx = int(slot)
    except (TypeError, ValueError) as exc:
        raise ValueError("Slot index must be an integer 0..{}".format(MAX_SLOTS - 1)) from exc
    if not (0 <= idx < MAX_SLOTS):
        raise ValueError("Slot index {} out of range (0..{})".format(idx, MAX_SLOTS - 1))
    return idx


def _file_digest(path: str) -> Optional[Tuple[int, str]]:
    try:
        with open(path, "rb") as fh:
            raw = fh.read()
        return (len(raw), hashlib.sha1(raw).hexdigest())
    except OSError:
        return None


class LayoutStore:
    """Thread-safe store for built-in and custom YAML controller layouts."""

    BUILTIN_IDS = BUILTIN_IDS

    def __init__(
        self,
        layouts_dir: str,
        on_change: Optional[Callable[[], Any]] = None,
    ) -> None:
        self.layouts_dir = os.path.abspath(layouts_dir)
        self._on_change = on_change
        self._lock = threading.RLock()

        self._layouts = {}  # type: Dict[str, Dict[str, Any]]
        self._active_id = "ds4_default"
        self._slot_overrides = {}  # type: Dict[int, str]
        self._rev = 1

        # Track disk state: filename -> (byte_len, sha1_hex), filename -> layout_id
        self._file_snapshots = {}  # type: Dict[str, Tuple[int, str]]
        self._file_to_id = {}  # type: Dict[str, str]

        os.makedirs(self.layouts_dir, exist_ok=True)
        self._seed_builtins()
        self._load_all_from_disk()

    @property
    def rev(self) -> int:
        with self._lock:
            return self._rev

    def get_rev(self, slot: Optional[int] = None) -> int:
        """Return current monotonic 1..255 layout revision (callable for SlotManager)."""
        with self._lock:
            return self._rev

    @property
    def active_id(self) -> str:
        with self._lock:
            return self._active_id

    def get_slot_overrides(self) -> Dict[str, str]:
        with self._lock:
            return {str(slot): lid for slot, lid in sorted(self._slot_overrides.items())}

    def _bump_rev_locked(self) -> int:
        # Monotonic 1..255, skipping 0 on wrap
        self._rev = (self._rev % 255) + 1
        return self._rev

    def _yaml_path(self, layout_id: str) -> str:
        return os.path.join(self.layouts_dir, "{}.yaml".format(layout_id))

    def _write_yaml_file_atomic(self, layout_id: str, yaml_text: str) -> Tuple[int, str]:
        path = self._yaml_path(layout_id)
        tmp_path = path + ".tmp"
        raw = yaml_text.encode("utf-8")
        with open(tmp_path, "wb") as fh:
            fh.write(raw)
        os.replace(tmp_path, path)
        return (len(raw), hashlib.sha1(raw).hexdigest())

    def _seed_builtins(self) -> None:
        for preset_id in BUILTIN_ORDER:
            preset = validate_layout(BUILTIN_PRESETS[preset_id])
            path = self._yaml_path(preset_id)
            if not os.path.isfile(path):
                yaml_text = dump_layout_yaml(preset)
                self._write_yaml_file_atomic(preset_id, yaml_text)

    def _load_yaml_file(self, filename: str) -> Optional[Dict[str, Any]]:
        path = os.path.join(self.layouts_dir, filename)
        stem = filename[:-5] if filename.lower().endswith(".yaml") else filename
        try:
            with open(path, "r", encoding="utf-8") as fh:
                parsed = yaml.safe_load(fh)
            return validate_layout(parsed, fallback_id=stem)
        except Exception as exc:
            LOGGER.warning("Skipping invalid layout file '%s': %s", filename, exc)
            return None

    def _load_all_from_disk(self) -> None:
        with self._lock:
            self._layouts.clear()
            self._file_snapshots.clear()
            self._file_to_id.clear()

            try:
                entries = sorted(os.listdir(self.layouts_dir))
            except OSError:
                entries = []

            for fname in entries:
                if not fname.lower().endswith(".yaml"):
                    continue
                path = os.path.join(self.layouts_dir, fname)
                if not os.path.isfile(path):
                    continue
                digest = _file_digest(path)
                if digest is None:
                    continue
                self._file_snapshots[fname] = digest
                layout = self._load_yaml_file(fname)
                if layout is not None:
                    self._layouts[layout["id"]] = layout
                    self._file_to_id[fname] = layout["id"]

            # Ensure all built-ins exist in memory even if a disk file was malformed
            for preset_id in BUILTIN_ORDER:
                if preset_id not in self._layouts:
                    self._layouts[preset_id] = validate_layout(BUILTIN_PRESETS[preset_id])

            if self._active_id not in self._layouts:
                self._active_id = "ds4_default"

    def _sorted_layout_ids_locked(self) -> List[str]:
        ordered = [lid for lid in BUILTIN_ORDER if lid in self._layouts]
        custom = sorted(lid for lid in self._layouts if lid not in BUILTIN_IDS)
        return ordered + custom

    def list_layouts(self) -> List[Dict[str, Any]]:
        with self._lock:
            results = []  # type: List[Dict[str, Any]]
            for lid in self._sorted_layout_ids_locked():
                layout = copy.deepcopy(self._layouts[lid])
                layout["builtin"] = lid in BUILTIN_IDS
                layout["yaml"] = dump_layout_yaml(layout)
                results.append(layout)
            return results

    def get_layout(self, layout_id: str) -> Dict[str, Any]:
        with self._lock:
            if layout_id not in self._layouts:
                raise KeyError("Layout '{}' not found".format(layout_id))
            return copy.deepcopy(self._layouts[layout_id])

    def get_layout_yaml(self, layout_id: str) -> str:
        with self._lock:
            if layout_id not in self._layouts:
                raise KeyError("Layout '{}' not found".format(layout_id))
            return dump_layout_yaml(self._layouts[layout_id])

    def get_active_layout(self, slot: Optional[int] = None) -> Dict[str, Any]:
        slot_idx = _validate_slot_index(slot)
        with self._lock:
            target_id = self._active_id
            if slot_idx is not None:
                override_id = self._slot_overrides.get(slot_idx)
                if override_id is not None and override_id in self._layouts:
                    target_id = override_id
            if target_id not in self._layouts:
                target_id = "ds4_default"
            return copy.deepcopy(self._layouts[target_id])

    def save_from_dict(
        self,
        layout_dict: Dict[str, Any],
        activate: bool = False,
        slot: Optional[int] = None,
    ) -> Dict[str, Any]:
        slot_idx = _validate_slot_index(slot)
        validated = validate_layout(layout_dict)
        yaml_text = dump_layout_yaml(validated)
        layout_id = validated["id"]
        fname = "{}.yaml".format(layout_id)

        with self._lock:
            digest = self._write_yaml_file_atomic(layout_id, yaml_text)
            self._layouts[layout_id] = validated
            self._file_snapshots[fname] = digest
            self._file_to_id[fname] = layout_id

            if activate:
                if slot_idx is not None:
                    self._slot_overrides[slot_idx] = layout_id
                else:
                    self._active_id = layout_id

            self._bump_rev_locked()
            return copy.deepcopy(validated)

    def save_from_yaml(
        self,
        yaml_text: str,
        layout_id: Optional[str] = None,
        activate: bool = False,
        slot: Optional[int] = None,
    ) -> Dict[str, Any]:
        if not isinstance(yaml_text, str) or not yaml_text.strip():
            raise ValueError("YAML content must be a non-empty string")
        try:
            parsed = yaml.safe_load(yaml_text)
        except yaml.YAMLError as exc:
            raise ValueError("Invalid YAML syntax: {}".format(exc)) from exc
        if not isinstance(parsed, dict):
            raise ValueError("YAML root must be a mapping")
        if layout_id is not None and str(layout_id).strip():
            parsed = dict(parsed)
            parsed["id"] = str(layout_id).strip()
        return self.save_from_dict(parsed, activate=activate, slot=slot)

    def activate(
        self,
        layout_id: str,
        slot: Optional[int] = None,
    ) -> Dict[str, Any]:
        slot_idx = _validate_slot_index(slot)
        with self._lock:
            if layout_id == GLOBAL_SENTINEL:
                if slot_idx is None:
                    raise ValueError(
                        "Cannot activate '{}' without specifying a slot".format(GLOBAL_SENTINEL)
                    )
                self._slot_overrides.pop(slot_idx, None)
                rev = self._bump_rev_locked()
                return {
                    "rev": rev,
                    "active_id": self._active_id,
                    "slot_overrides": {
                        str(k): v for k, v in sorted(self._slot_overrides.items())
                    },
                }

            if layout_id not in self._layouts:
                raise KeyError("Layout '{}' not found".format(layout_id))

            if slot_idx is None:
                self._active_id = layout_id
            else:
                self._slot_overrides[slot_idx] = layout_id

            rev = self._bump_rev_locked()
            return {
                "rev": rev,
                "active_id": self._active_id,
                "slot_overrides": {
                    str(k): v for k, v in sorted(self._slot_overrides.items())
                },
            }

    def delete_layout(self, layout_id: str) -> Dict[str, Any]:
        with self._lock:
            if layout_id in BUILTIN_IDS:
                raise ValueError("Cannot delete built-in layout '{}'".format(layout_id))
            if layout_id not in self._layouts:
                raise KeyError("Layout '{}' not found".format(layout_id))

            # Remove matching disk file(s)
            fnames_to_remove = [
                fname for fname, lid in self._file_to_id.items() if lid == layout_id
            ]
            default_fname = "{}.yaml".format(layout_id)
            if default_fname not in fnames_to_remove:
                fnames_to_remove.append(default_fname)

            for fname in fnames_to_remove:
                path = os.path.join(self.layouts_dir, fname)
                try:
                    if os.path.isfile(path):
                        os.remove(path)
                except OSError as exc:
                    LOGGER.warning("Failed to delete layout file '%s': %s", path, exc)
                self._file_snapshots.pop(fname, None)
                self._file_to_id.pop(fname, None)

            del self._layouts[layout_id]

            if self._active_id == layout_id:
                self._active_id = "ds4_default"

            stale_slots = [
                slot for slot, lid in self._slot_overrides.items() if lid == layout_id
            ]
            for slot in stale_slots:
                del self._slot_overrides[slot]

            rev = self._bump_rev_locked()
            return {
                "rev": rev,
                "active_id": self._active_id,
                "slot_overrides": {
                    str(k): v for k, v in sorted(self._slot_overrides.items())
                },
            }

    def check_disk_changes(self) -> bool:
        """Detect manual additions, edits, or deletions of `*.yaml` files on disk.

        Returns True if any valid layout change was applied (which also bumps
        `rev` and invokes `on_change()` outside the lock).
        """
        changed = False
        callback = None  # type: Optional[Callable[[], Any]]

        with self._lock:
            try:
                entries = sorted(os.listdir(self.layouts_dir))
            except OSError:
                return False

            current_files = {}  # type: Dict[str, Tuple[int, str]]
            for fname in entries:
                if not fname.lower().endswith(".yaml"):
                    continue
                path = os.path.join(self.layouts_dir, fname)
                if not os.path.isfile(path):
                    continue
                digest = _file_digest(path)
                if digest is not None:
                    current_files[fname] = digest

            # 1. Handle deleted files
            deleted_files = [
                fname for fname in list(self._file_snapshots.keys()) if fname not in current_files
            ]
            for fname in deleted_files:
                self._file_snapshots.pop(fname, None)
                old_id = self._file_to_id.pop(fname, None)
                if old_id is None:
                    continue
                still_mapped = any(lid == old_id for lid in self._file_to_id.values())
                if still_mapped:
                    continue
                if old_id in BUILTIN_IDS:
                    self._layouts[old_id] = validate_layout(BUILTIN_PRESETS[old_id])
                    changed = True
                elif old_id in self._layouts:
                    del self._layouts[old_id]
                    if self._active_id == old_id:
                        self._active_id = "ds4_default"
                    for slot in [s for s, lid in self._slot_overrides.items() if lid == old_id]:
                        del self._slot_overrides[slot]
                    changed = True

            # 2. Handle added or modified files
            for fname, digest in current_files.items():
                if self._file_snapshots.get(fname) == digest:
                    continue
                self._file_snapshots[fname] = digest
                loaded = self._load_yaml_file(fname)
                if loaded is None:
                    continue
                new_id = loaded["id"]
                prev_id = self._file_to_id.get(fname)
                if prev_id is not None and prev_id != new_id:
                    still_mapped = any(
                        f != fname and lid == prev_id for f, lid in self._file_to_id.items()
                    )
                    if not still_mapped and prev_id not in BUILTIN_IDS:
                        self._layouts.pop(prev_id, None)
                        if self._active_id == prev_id:
                            self._active_id = "ds4_default"
                        for slot in [
                            s for s, lid in self._slot_overrides.items() if lid == prev_id
                        ]:
                            del self._slot_overrides[slot]
                self._layouts[new_id] = loaded
                self._file_to_id[fname] = new_id
                changed = True
                LOGGER.info("Hot-reloaded layout '%s' from %s", new_id, fname)

            if changed:
                self._bump_rev_locked()
                callback = self._on_change

        if changed and callback is not None:
            try:
                callback()
            except Exception:
                LOGGER.exception("Error in LayoutStore on_change callback")

        return changed
