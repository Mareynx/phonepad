"""Tests for binary UDP wire protocol and DS4_REPORT_EX ctypes packing."""

import ctypes
import struct
import pytest

from pc_host.protocol import (
    BYE_STRUCT,
    DS4_BUTTON_CIRCLE,
    DS4_BUTTON_CROSS,
    DS4_BUTTON_L1,
    DS4_BUTTON_R2,
    DS4_BUTTON_TRIANGLE,
    DS4_DPAD_EAST,
    DS4_DPAD_NONE,
    DS4_SPECIAL_PS,
    DS4_SPECIAL_TOUCHPAD,
    DS4_TOUCH_MAX_X,
    DS4_TOUCH_MAX_Y,
    FEEDBACK_FLAG_KICKED,
    FEEDBACK_FLAG_PING_REPLY,
    FEEDBACK_STRUCT,
    HELLO_HEADER_STRUCT,
    INPUT_STRUCT,
    MAGIC,
    MSG_BYE,
    MSG_FEEDBACK,
    MSG_HELLO,
    MSG_INPUT,
    MSG_PING,
    PING_STRUCT,
    PROTOCOL_VERSION,
    TOUCH_FLAG_FINGER1,
    TOUCH_FLAG_FINGER2,
    ByePacket,
    FeedbackPacket,
    HelloPacket,
    InputPacket,
    PingPacket,
    ProtocolError,
    decode_bye,
    decode_client_packet,
    decode_feedback,
    decode_hello,
    decode_input,
    decode_ping,
    encode_bye,
    encode_feedback,
    encode_hello,
    encode_input,
    encode_ping,
    is_newer_seq,
    pack_ds4_touch_xy,
    unpack_ds4_touch_xy,
)
from pc_host.vigem_ds4 import (
    DS4_LIGHTBAR_COLOR,
    DS4_REPORT_EX,
    DS4_REPORT_EX_BODY,
    DS4_TOUCH,
    MockDS4Controller,
    compute_ds4_timestamp_ticks,
)


def test_wire_struct_sizes():
    assert INPUT_STRUCT.size == 48
    assert PING_STRUCT.size == 16
    assert HELLO_HEADER_STRUCT.size == 10
    assert BYE_STRUCT.size == 8
    assert FEEDBACK_STRUCT.size == 20


def test_ds4_ctypes_sizes_and_offsets():
    assert ctypes.sizeof(DS4_LIGHTBAR_COLOR) == 3
    assert ctypes.sizeof(DS4_TOUCH) == 9
    assert ctypes.sizeof(DS4_REPORT_EX_BODY) == 60
    assert ctypes.sizeof(DS4_REPORT_EX) == 63

    # Verify exact DS4 USB HID byte offsets inside DS4_REPORT_EX_BODY
    assert DS4_REPORT_EX_BODY.bThumbLX.offset == 0
    assert DS4_REPORT_EX_BODY.bThumbLY.offset == 1
    assert DS4_REPORT_EX_BODY.bThumbRX.offset == 2
    assert DS4_REPORT_EX_BODY.bThumbRY.offset == 3
    assert DS4_REPORT_EX_BODY.wButtons.offset == 4
    assert DS4_REPORT_EX_BODY.bSpecial.offset == 6
    assert DS4_REPORT_EX_BODY.bTriggerL.offset == 7
    assert DS4_REPORT_EX_BODY.bTriggerR.offset == 8
    assert DS4_REPORT_EX_BODY.wTimestamp.offset == 9
    assert DS4_REPORT_EX_BODY.bBatteryLvl.offset == 11
    assert DS4_REPORT_EX_BODY.wGyroX.offset == 12
    assert DS4_REPORT_EX_BODY.wGyroY.offset == 14
    assert DS4_REPORT_EX_BODY.wGyroZ.offset == 16
    assert DS4_REPORT_EX_BODY.wAccelX.offset == 18
    assert DS4_REPORT_EX_BODY.wAccelY.offset == 20
    assert DS4_REPORT_EX_BODY.wAccelZ.offset == 22
    assert DS4_REPORT_EX_BODY.bBatteryLvlSpecial.offset == 29
    assert DS4_REPORT_EX_BODY.bTouchPacketsN.offset == 32
    assert DS4_REPORT_EX_BODY.sCurrentTouch.offset == 33
    assert DS4_REPORT_EX_BODY.sPreviousTouch.offset == 42


def test_pack_unpack_ds4_touch_xy():
    cases = [
        (0, 0),
        (1919, 942),
        (960, 471),
        (255, 15),
        (256, 16),
        (1024, 512),
        (1919, 0),
        (0, 942),
    ]
    for x, y in cases:
        b0, b1, b2 = pack_ds4_touch_xy(x, y)
        ux, uy = unpack_ds4_touch_xy(b0, b1, b2)
        assert (ux, uy) == (x, y)

    # Clamping out-of-range coordinates
    b0, b1, b2 = pack_ds4_touch_xy(-50, 9999)
    assert unpack_ds4_touch_xy(b0, b1, b2) == (0, DS4_TOUCH_MAX_Y)
    b0, b1, b2 = pack_ds4_touch_xy(5000, -10)
    assert unpack_ds4_touch_xy(b0, b1, b2) == (DS4_TOUCH_MAX_X, 0)


def test_ds4_timestamp_tick_scaling():
    assert compute_ds4_timestamp_ticks(0) == 0
    assert compute_ds4_timestamp_ticks(16) == 3
    assert compute_ds4_timestamp_ticks(16000) == 3000
    assert compute_ds4_timestamp_ticks(1000000) == ((1000000 * 3) // 16) & 0xFFFF


def test_ds4_report_builder_touch_history_and_counters():
    ctrl = MockDS4Controller(slot_index=0)
    assert ctrl.last_report is not None
    neutral = ctrl.last_report.Report
    assert neutral.bThumbLX == 0x80
    assert neutral.bThumbLY == 0x80
    assert neutral.bThumbRX == 0x80
    assert neutral.bThumbRY == 0x80
    assert neutral.wButtons == DS4_DPAD_NONE
    assert neutral.bBatteryLvl == 0xFF
    assert neutral.bBatteryLvlSpecial == 0x1B

    pkt1 = InputPacket(
        client_id=1001,
        seq=1,
        timestamp_us=16000,
        buttons=DS4_DPAD_EAST | DS4_BUTTON_CROSS | DS4_BUTTON_R2,
        special=DS4_SPECIAL_PS,
        lx=10,
        ly=240,
        rx=200,
        ry=50,
        l2=33,
        r2=255,
        gyro_x=-120,
        gyro_y=340,
        gyro_z=55,
        accel_x=100,
        accel_y=-200,
        accel_z=8192,
        touch_flags=TOUCH_FLAG_FINGER1,
        f1_id=7,
        f1_x=400,
        f1_y=200,
        f2_id=9,
        f2_x=0,
        f2_y=0,
    )
    ctrl.submit_input(pkt1)
    r1 = ctrl.last_report.Report
    assert r1.bThumbLX == 10
    assert r1.bThumbLY == 240
    assert r1.bThumbRX == 200
    assert r1.bThumbRY == 50
    assert r1.bTriggerL == 33
    assert r1.bTriggerR == 255
    assert r1.wButtons == (DS4_DPAD_EAST | DS4_BUTTON_CROSS | DS4_BUTTON_R2)
    assert (r1.bSpecial & 0x03) == DS4_SPECIAL_PS
    counter1 = (r1.bSpecial >> 2) & 0x3F
    assert r1.wTimestamp == 3000
    assert r1.wGyroX == -120
    assert r1.wAccelZ == 8192
    assert r1.bTouchPacketsN == 1
    assert r1.sCurrentTouch.bIsUpTrackingNum1 == 7  # active => bit 7 is 0
    assert r1.sCurrentTouch.bIsUpTrackingNum2 == (0x80 | 9)  # inactive => bit 7 is 1
    assert unpack_ds4_touch_xy(*r1.sCurrentTouch.bTouchData1) == (400, 200)
    t_counter1 = r1.sCurrentTouch.bPacketCounter

    # Submit a second touch packet and verify history shifts into sPreviousTouch[0]
    pkt2 = InputPacket(
        client_id=1001,
        seq=2,
        timestamp_us=32000,
        buttons=DS4_DPAD_NONE | DS4_BUTTON_TRIANGLE,
        special=DS4_SPECIAL_TOUCHPAD,
        touch_flags=TOUCH_FLAG_FINGER1 | TOUCH_FLAG_FINGER2,
        f1_id=7,
        f1_x=900,
        f1_y=450,
        f2_id=12,
        f2_x=1500,
        f2_y=800,
    )
    ctrl.submit_input(pkt2)
    r2 = ctrl.last_report.Report
    assert ((r2.bSpecial >> 2) & 0x3F) == ((counter1 + 1) & 0x3F)
    assert r2.sCurrentTouch.bPacketCounter == ((t_counter1 + 1) & 0xFF)
    assert unpack_ds4_touch_xy(*r2.sCurrentTouch.bTouchData1) == (900, 450)
    assert unpack_ds4_touch_xy(*r2.sCurrentTouch.bTouchData2) == (1500, 800)
    assert r2.sCurrentTouch.bIsUpTrackingNum2 == 12
    # Previous touch 0 should match pkt1
    assert r2.sPreviousTouch[0].bPacketCounter == t_counter1
    assert unpack_ds4_touch_xy(*r2.sPreviousTouch[0].bTouchData1) == (400, 200)


def test_input_packet_roundtrip():
    pkt = InputPacket(
        client_id=0x12345678,
        seq=42,
        timestamp_us=987654321,
        buttons=DS4_DPAD_NONE | DS4_BUTTON_CIRCLE | DS4_BUTTON_L1,
        special=DS4_SPECIAL_TOUCHPAD,
        lx=0,
        ly=255,
        rx=128,
        ry=64,
        l2=180,
        r2=90,
        gyro_x=-32000,
        gyro_y=32000,
        gyro_z=-1,
        accel_x=4096,
        accel_y=-4096,
        accel_z=8192,
        touch_flags=TOUCH_FLAG_FINGER1 | TOUCH_FLAG_FINGER2,
        f1_id=15,
        f1_x=1919,
        f1_y=942,
        f2_id=127,
        f2_x=123,
        f2_y=456,
    )
    raw = encode_input(pkt)
    assert len(raw) == 48
    assert raw[0:2] == MAGIC
    assert raw[2] == MSG_INPUT
    assert raw[3] == PROTOCOL_VERSION

    decoded = decode_input(raw)
    assert decoded == pkt
    assert decode_client_packet(raw) == pkt


def test_ping_hello_bye_feedback_roundtrip():
    ping = PingPacket(client_id=99, seq=7, client_time_us=12345678)
    raw_ping = encode_ping(ping)
    assert len(raw_ping) == 16
    assert decode_ping(raw_ping) == ping
    assert decode_client_packet(raw_ping) == ping

    hello = HelloPacket(client_id=555, battery_pct=84, device_name="Pixel 9 Pro 日本")
    raw_hello = encode_hello(hello)
    assert len(raw_hello) == 10 + len("Pixel 9 Pro 日本".encode("utf-8"))
    assert decode_hello(raw_hello) == hello
    assert decode_client_packet(raw_hello) == hello

    # Overlong name gets truncated safely to <= 64 UTF-8 bytes
    long_hello = HelloPacket(client_id=556, battery_pct=255, device_name="A" * 100)
    raw_long = encode_hello(long_hello)
    assert len(raw_long) == 10 + 64
    assert len(decode_hello(raw_long).device_name) == 64

    bye = ByePacket(client_id=777)
    raw_bye = encode_bye(bye)
    assert len(raw_bye) == 8
    assert decode_bye(raw_bye) == bye
    assert decode_client_packet(raw_bye) == bye

    fb = FeedbackPacket(
        slot_index=2,
        large_motor=210,
        small_motor=95,
        led_r=59,
        led_g=130,
        led_b=246,
        flags=FEEDBACK_FLAG_PING_REPLY | FEEDBACK_FLAG_KICKED,
        layout_rev=42,
        echo_time_us=444555,
        server_seq=12,
    )
    raw_fb = encode_feedback(fb)
    assert len(raw_fb) == 20
    assert raw_fb[2] == MSG_FEEDBACK
    assert raw_fb[11] == 42
    assert decode_feedback(raw_fb) == fb


def test_malformed_packet_rejection():
    valid_input = encode_input(InputPacket.neutral(client_id=1, seq=1))

    # Wrong magic
    with pytest.raises(ProtocolError):
        decode_client_packet(b"XX" + valid_input[2:])

    # Wrong version
    bad_ver = bytearray(valid_input)
    bad_ver[3] = 2
    with pytest.raises(ProtocolError):
        decode_client_packet(bytes(bad_ver))

    # Truncated
    with pytest.raises(ProtocolError):
        decode_client_packet(valid_input[:-1])
    with pytest.raises(ProtocolError):
        decode_client_packet(b"PP")

    # Zero client_id
    zero_cid = encode_input(InputPacket.neutral(client_id=0, seq=1))
    with pytest.raises(ProtocolError):
        decode_input(zero_cid)

    # Unknown message type
    unknown = struct.pack("<2sBBI", MAGIC, 0x7F, PROTOCOL_VERSION, 1)
    with pytest.raises(ProtocolError):
        decode_client_packet(unknown)

    # Hello with invalid name_len > 64
    bad_hello = HELLO_HEADER_STRUCT.pack(MAGIC, MSG_HELLO, PROTOCOL_VERSION, 10, 50, 65) + (b"x" * 65)
    with pytest.raises(ProtocolError):
        decode_hello(bad_hello)

    # Hello with invalid UTF-8
    bad_utf8 = HELLO_HEADER_STRUCT.pack(MAGIC, MSG_HELLO, PROTOCOL_VERSION, 10, 50, 2) + b"\xff\xfe"
    with pytest.raises(ProtocolError):
        decode_hello(bad_utf8)

    # Wrong feedback length
    with pytest.raises(ProtocolError):
        decode_feedback(b"PP\x10\x01short")


def test_sequence_wrap_and_out_of_order():
    assert is_newer_seq(2, 1) is True
    assert is_newer_seq(1, 1) is False
    assert is_newer_seq(1, 2) is False

    # Wrap-around across 2^32 boundary
    assert is_newer_seq(0, 0xFFFFFFFF) is True
    assert is_newer_seq(5, 0xFFFFFFF0) is True
    assert is_newer_seq(0xFFFFFFF0, 5) is False
    assert is_newer_seq(0xFFFFFFFF, 0) is False

    # Boundary half-space
    assert is_newer_seq(0x7FFFFFFF, 0) is True
    assert is_newer_seq(0x80000000, 0) is False
