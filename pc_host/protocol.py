"""PhonePad binary UDP wire protocol (Version 1, Little-Endian).

Strictly follows PROTOCOL_CONTRACT.md byte offsets and struct formats.
Compatible with Python 3.7+.
"""

from dataclasses import dataclass
from enum import IntEnum
import struct
from typing import Tuple, Union

# Protocol constants
MAGIC = b"PP"
PROTOCOL_VERSION = 1

DEFAULT_UDP_PORT = 42420
DEFAULT_DISCOVERY_PORT = 42421
DEFAULT_HTTP_PORT = 8080

# Message types
MSG_INPUT = 0x01
MSG_PING = 0x02
MSG_HELLO = 0x03
MSG_BYE = 0x04
MSG_FEEDBACK = 0x10

DISCOVERY_PROBE = b"PP?1"

# Feedback flags
FEEDBACK_FLAG_PING_REPLY = 1 << 0
FEEDBACK_FLAG_KICKED = 1 << 1
FEEDBACK_FLAG_SLOTS_FULL = 1 << 2

# Touch flags
TOUCH_FLAG_FINGER1 = 1 << 0
TOUCH_FLAG_FINGER2 = 1 << 1

# DualShock 4 touchpad resolution
DS4_TOUCH_MAX_X = 1919
DS4_TOUCH_MAX_Y = 942
MAX_DEVICE_NAME_BYTES = 64

# DualShock 4 D-pad HAT values (bits 0..3 of wButtons)
DS4_DPAD_NORTH = 0
DS4_DPAD_NORTHEAST = 1
DS4_DPAD_EAST = 2
DS4_DPAD_SOUTHEAST = 3
DS4_DPAD_SOUTH = 4
DS4_DPAD_SOUTHWEST = 5
DS4_DPAD_WEST = 6
DS4_DPAD_NORTHWEST = 7
DS4_DPAD_NONE = 8


class DS4Dpad(IntEnum):
    NORTH = 0
    NORTHEAST = 1
    EAST = 2
    SOUTHEAST = 3
    SOUTH = 4
    SOUTHWEST = 5
    WEST = 6
    NORTHWEST = 7
    NONE = 8


# DualShock 4 button bitmasks (wButtons bits 4..15)
DS4_BUTTON_SQUARE = 1 << 4
DS4_BUTTON_CROSS = 1 << 5
DS4_BUTTON_CIRCLE = 1 << 6
DS4_BUTTON_TRIANGLE = 1 << 7
DS4_BUTTON_L1 = 1 << 8
DS4_BUTTON_R1 = 1 << 9
DS4_BUTTON_L2 = 1 << 10
DS4_BUTTON_R2 = 1 << 11
DS4_BUTTON_SHARE = 1 << 12
DS4_BUTTON_OPTIONS = 1 << 13
DS4_BUTTON_L3 = 1 << 14
DS4_BUTTON_R3 = 1 << 15

# DualShock 4 special button bitmasks (special u8 bits 0..1)
DS4_SPECIAL_PS = 1 << 0
DS4_SPECIAL_TOUCHPAD = 1 << 1

# Precompiled little-endian binary structs
INPUT_STRUCT = struct.Struct("<2sBBIIIHB6B6hBBHHBHH")
PING_STRUCT = struct.Struct("<2sBBIII")
HELLO_HEADER_STRUCT = struct.Struct("<2sBBIBB")
BYE_STRUCT = struct.Struct("<2sBBI")
FEEDBACK_STRUCT = struct.Struct("<2sBBBBBBBBBBII")

assert INPUT_STRUCT.size == 48, "MSG_INPUT must be exactly 48 bytes"
assert PING_STRUCT.size == 16, "MSG_PING must be exactly 16 bytes"
assert HELLO_HEADER_STRUCT.size == 10, "MSG_HELLO header must be exactly 10 bytes"
assert BYE_STRUCT.size == 8, "MSG_BYE must be exactly 8 bytes"
assert FEEDBACK_STRUCT.size == 20, "MSG_FEEDBACK must be exactly 20 bytes"


class ProtocolError(ValueError):
    """Raised when a received UDP packet violates the PhonePad wire contract."""


@dataclass
class InputPacket:
    client_id: int
    seq: int
    timestamp_us: int
    buttons: int = DS4_DPAD_NONE
    special: int = 0
    lx: int = 128
    ly: int = 128
    rx: int = 128
    ry: int = 128
    l2: int = 0
    r2: int = 0
    gyro_x: int = 0
    gyro_y: int = 0
    gyro_z: int = 0
    accel_x: int = 0
    accel_y: int = 0
    accel_z: int = 8192
    touch_flags: int = 0
    f1_id: int = 0
    f1_x: int = 0
    f1_y: int = 0
    f2_id: int = 0
    f2_x: int = 0
    f2_y: int = 0

    @classmethod
    def neutral(cls, client_id: int = 0, seq: int = 0, timestamp_us: int = 0) -> "InputPacket":
        return cls(client_id=client_id, seq=seq, timestamp_us=timestamp_us)

    @property
    def dpad(self) -> int:
        hat = self.buttons & 0x0F
        return hat if hat <= DS4_DPAD_NONE else DS4_DPAD_NONE


@dataclass
class PingPacket:
    client_id: int
    seq: int
    client_time_us: int


@dataclass
class HelloPacket:
    client_id: int
    battery_pct: int = 255
    device_name: str = "Android Phone"


@dataclass
class ByePacket:
    client_id: int


@dataclass
class FeedbackPacket:
    slot_index: int
    large_motor: int = 0
    small_motor: int = 0
    led_r: int = 0
    led_g: int = 0
    led_b: int = 0
    flags: int = 0
    layout_rev: int = 0
    echo_time_us: int = 0
    server_seq: int = 0


AnyClientPacket = Union[InputPacket, PingPacket, HelloPacket, ByePacket]


def is_newer_seq(new_seq: int, old_seq: int) -> bool:
    """Wrap-safe unsigned 32-bit sequence comparison.

    Returns True iff new_seq is strictly ahead of old_seq modulo 2^32
    within the forward half-space (0 < (new - old) mod 2^32 < 2^31).
    """
    diff = (new_seq - old_seq) & 0xFFFFFFFF
    return 0 < diff < 0x80000000


def clamp_int(value: int, low: int, high: int) -> int:
    if value < low:
        return low
    if value > high:
        return high
    return value


def pack_ds4_touch_xy(x: int, y: int) -> Tuple[int, int, int]:
    """Pack 12-bit DS4 touchpad X [0..1919] and Y [0..942] into 3 HID bytes.

    Byte 0: X[7:0]
    Byte 1: Y[3:0] << 4 | X[11:8]
    Byte 2: Y[11:4]
    """
    cx = clamp_int(int(x), 0, DS4_TOUCH_MAX_X)
    cy = clamp_int(int(y), 0, DS4_TOUCH_MAX_Y)
    b0 = cx & 0xFF
    b1 = ((cx >> 8) & 0x0F) | ((cy & 0x0F) << 4)
    b2 = (cy >> 4) & 0xFF
    return (b0, b1, b2)


def unpack_ds4_touch_xy(b0: int, b1: int, b2: int) -> Tuple[int, int]:
    """Unpack 3 DS4 HID touchpad bytes into (x, y)."""
    x = (b0 & 0xFF) | ((b1 & 0x0F) << 8)
    y = ((b1 >> 4) & 0x0F) | ((b2 & 0xFF) << 4)
    return (x, y)


def _clamp_i16(val: int) -> int:
    return clamp_int(int(val), -32768, 32767)


def encode_input(pkt: InputPacket) -> bytes:
    return INPUT_STRUCT.pack(
        MAGIC,
        MSG_INPUT,
        PROTOCOL_VERSION,
        pkt.client_id & 0xFFFFFFFF,
        pkt.seq & 0xFFFFFFFF,
        pkt.timestamp_us & 0xFFFFFFFF,
        pkt.buttons & 0xFFFF,
        pkt.special & 0x03,
        clamp_int(pkt.lx, 0, 255),
        clamp_int(pkt.ly, 0, 255),
        clamp_int(pkt.rx, 0, 255),
        clamp_int(pkt.ry, 0, 255),
        clamp_int(pkt.l2, 0, 255),
        clamp_int(pkt.r2, 0, 255),
        _clamp_i16(pkt.gyro_x),
        _clamp_i16(pkt.gyro_y),
        _clamp_i16(pkt.gyro_z),
        _clamp_i16(pkt.accel_x),
        _clamp_i16(pkt.accel_y),
        _clamp_i16(pkt.accel_z),
        pkt.touch_flags & 0x03,
        pkt.f1_id & 0x7F,
        clamp_int(pkt.f1_x, 0, DS4_TOUCH_MAX_X),
        clamp_int(pkt.f1_y, 0, DS4_TOUCH_MAX_Y),
        pkt.f2_id & 0x7F,
        clamp_int(pkt.f2_x, 0, DS4_TOUCH_MAX_X),
        clamp_int(pkt.f2_y, 0, DS4_TOUCH_MAX_Y),
    )


def decode_input(data: bytes) -> InputPacket:
    if len(data) != INPUT_STRUCT.size:
        raise ProtocolError(
            "Invalid MSG_INPUT length: expected {}, got {}".format(INPUT_STRUCT.size, len(data))
        )
    fields = INPUT_STRUCT.unpack(data)
    magic, msg_type, version = fields[0], fields[1], fields[2]
    if magic != MAGIC:
        raise ProtocolError("Invalid magic bytes")
    if version != PROTOCOL_VERSION:
        raise ProtocolError("Unsupported protocol version: {}".format(version))
    if msg_type != MSG_INPUT:
        raise ProtocolError("Unexpected msg_type for input: 0x{:02x}".format(msg_type))
    client_id = fields[3]
    if client_id == 0:
        raise ProtocolError("client_id must be non-zero")
    return InputPacket(
        client_id=client_id,
        seq=fields[4],
        timestamp_us=fields[5],
        buttons=fields[6],
        special=fields[7],
        lx=fields[8],
        ly=fields[9],
        rx=fields[10],
        ry=fields[11],
        l2=fields[12],
        r2=fields[13],
        gyro_x=fields[14],
        gyro_y=fields[15],
        gyro_z=fields[16],
        accel_x=fields[17],
        accel_y=fields[18],
        accel_z=fields[19],
        touch_flags=fields[20],
        f1_id=fields[21] & 0x7F,
        f1_x=clamp_int(fields[22], 0, DS4_TOUCH_MAX_X),
        f1_y=clamp_int(fields[23], 0, DS4_TOUCH_MAX_Y),
        f2_id=fields[24] & 0x7F,
        f2_x=clamp_int(fields[25], 0, DS4_TOUCH_MAX_X),
        f2_y=clamp_int(fields[26], 0, DS4_TOUCH_MAX_Y),
    )


def encode_ping(pkt: PingPacket) -> bytes:
    return PING_STRUCT.pack(
        MAGIC,
        MSG_PING,
        PROTOCOL_VERSION,
        pkt.client_id & 0xFFFFFFFF,
        pkt.seq & 0xFFFFFFFF,
        pkt.client_time_us & 0xFFFFFFFF,
    )


def decode_ping(data: bytes) -> PingPacket:
    if len(data) != PING_STRUCT.size:
        raise ProtocolError(
            "Invalid MSG_PING length: expected {}, got {}".format(PING_STRUCT.size, len(data))
        )
    magic, msg_type, version, client_id, seq, client_time_us = PING_STRUCT.unpack(data)
    if magic != MAGIC:
        raise ProtocolError("Invalid magic bytes")
    if version != PROTOCOL_VERSION:
        raise ProtocolError("Unsupported protocol version: {}".format(version))
    if msg_type != MSG_PING:
        raise ProtocolError("Unexpected msg_type for ping: 0x{:02x}".format(msg_type))
    if client_id == 0:
        raise ProtocolError("client_id must be non-zero")
    return PingPacket(client_id=client_id, seq=seq, client_time_us=client_time_us)


def encode_hello(pkt: HelloPacket) -> bytes:
    name_bytes = pkt.device_name.encode("utf-8")[:MAX_DEVICE_NAME_BYTES]
    # Ensure truncation did not split a multi-byte UTF-8 character
    name_bytes = name_bytes.decode("utf-8", errors="ignore").encode("utf-8")
    battery = pkt.battery_pct if pkt.battery_pct == 255 else clamp_int(pkt.battery_pct, 0, 100)
    header = HELLO_HEADER_STRUCT.pack(
        MAGIC,
        MSG_HELLO,
        PROTOCOL_VERSION,
        pkt.client_id & 0xFFFFFFFF,
        battery & 0xFF,
        len(name_bytes),
    )
    return header + name_bytes


def decode_hello(data: bytes) -> HelloPacket:
    if len(data) < HELLO_HEADER_STRUCT.size:
        raise ProtocolError("MSG_HELLO packet truncated")
    magic, msg_type, version, client_id, battery_pct, name_len = HELLO_HEADER_STRUCT.unpack_from(
        data, 0
    )
    if magic != MAGIC:
        raise ProtocolError("Invalid magic bytes")
    if version != PROTOCOL_VERSION:
        raise ProtocolError("Unsupported protocol version: {}".format(version))
    if msg_type != MSG_HELLO:
        raise ProtocolError("Unexpected msg_type for hello: 0x{:02x}".format(msg_type))
    if client_id == 0:
        raise ProtocolError("client_id must be non-zero")
    if name_len > MAX_DEVICE_NAME_BYTES:
        raise ProtocolError("MSG_HELLO name_len exceeds maximum ({})".format(MAX_DEVICE_NAME_BYTES))
    expected_len = HELLO_HEADER_STRUCT.size + name_len
    if len(data) != expected_len:
        raise ProtocolError(
            "Invalid MSG_HELLO length: expected {}, got {}".format(expected_len, len(data))
        )
    raw_name = data[HELLO_HEADER_STRUCT.size:expected_len]
    try:
        device_name = raw_name.decode("utf-8").strip()
    except UnicodeDecodeError as exc:
        raise ProtocolError("Invalid UTF-8 in MSG_HELLO device_name") from exc
    if not device_name:
        device_name = "Phone {:04X}".format(client_id & 0xFFFF)
    if battery_pct > 100 and battery_pct != 255:
        battery_pct = 255
    return HelloPacket(client_id=client_id, battery_pct=battery_pct, device_name=device_name)


def encode_bye(pkt: ByePacket) -> bytes:
    return BYE_STRUCT.pack(
        MAGIC,
        MSG_BYE,
        PROTOCOL_VERSION,
        pkt.client_id & 0xFFFFFFFF,
    )


def decode_bye(data: bytes) -> ByePacket:
    if len(data) != BYE_STRUCT.size:
        raise ProtocolError(
            "Invalid MSG_BYE length: expected {}, got {}".format(BYE_STRUCT.size, len(data))
        )
    magic, msg_type, version, client_id = BYE_STRUCT.unpack(data)
    if magic != MAGIC:
        raise ProtocolError("Invalid magic bytes")
    if version != PROTOCOL_VERSION:
        raise ProtocolError("Unsupported protocol version: {}".format(version))
    if msg_type != MSG_BYE:
        raise ProtocolError("Unexpected msg_type for bye: 0x{:02x}".format(msg_type))
    if client_id == 0:
        raise ProtocolError("client_id must be non-zero")
    return ByePacket(client_id=client_id)


def encode_feedback(pkt: FeedbackPacket) -> bytes:
    return FEEDBACK_STRUCT.pack(
        MAGIC,
        MSG_FEEDBACK,
        PROTOCOL_VERSION,
        pkt.slot_index & 0xFF,
        clamp_int(pkt.large_motor, 0, 255),
        clamp_int(pkt.small_motor, 0, 255),
        clamp_int(pkt.led_r, 0, 255),
        clamp_int(pkt.led_g, 0, 255),
        clamp_int(pkt.led_b, 0, 255),
        pkt.flags & 0xFF,
        pkt.layout_rev & 0xFF,
        pkt.echo_time_us & 0xFFFFFFFF,
        pkt.server_seq & 0xFFFFFFFF,
    )


def decode_feedback(data: bytes) -> FeedbackPacket:
    if len(data) != FEEDBACK_STRUCT.size:
        raise ProtocolError(
            "Invalid MSG_FEEDBACK length: expected {}, got {}".format(
                FEEDBACK_STRUCT.size, len(data)
            )
        )
    (
        magic,
        msg_type,
        version,
        slot_index,
        large_motor,
        small_motor,
        led_r,
        led_g,
        led_b,
        flags,
        layout_rev,
        echo_time_us,
        server_seq,
    ) = FEEDBACK_STRUCT.unpack(data)
    if magic != MAGIC:
        raise ProtocolError("Invalid magic bytes")
    if version != PROTOCOL_VERSION:
        raise ProtocolError("Unsupported protocol version: {}".format(version))
    if msg_type != MSG_FEEDBACK:
        raise ProtocolError("Unexpected msg_type for feedback: 0x{:02x}".format(msg_type))
    return FeedbackPacket(
        slot_index=slot_index,
        large_motor=large_motor,
        small_motor=small_motor,
        led_r=led_r,
        led_g=led_g,
        led_b=led_b,
        flags=flags,
        layout_rev=layout_rev,
        echo_time_us=echo_time_us,
        server_seq=server_seq,
    )


def decode_client_packet(data: bytes) -> AnyClientPacket:
    """Decode any Phone -> PC packet based on its 4-byte header."""
    if len(data) < 4:
        raise ProtocolError("Packet too short ({} bytes)".format(len(data)))
    if data[0:2] != MAGIC:
        raise ProtocolError("Invalid magic bytes")
    msg_type = data[2]
    version = data[3]
    if version != PROTOCOL_VERSION:
        raise ProtocolError("Unsupported protocol version: {}".format(version))
    if msg_type == MSG_INPUT:
        return decode_input(data)
    if msg_type == MSG_PING:
        return decode_ping(data)
    if msg_type == MSG_HELLO:
        return decode_hello(data)
    if msg_type == MSG_BYE:
        return decode_bye(data)
    raise ProtocolError("Unknown client msg_type: 0x{:02x}".format(msg_type))
