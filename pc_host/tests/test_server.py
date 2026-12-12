"""Integration tests for SlotManager, GamepadUDPServer, Discovery, and Tornado Dashboard."""

import asyncio
import json
import os
import socket
import tempfile
import threading
import time
import urllib.error
import urllib.request

import pytest
import tornado.ioloop
import tornado.websocket

from pc_host.dashboard_server import DashboardContext, DashboardServer
from pc_host.protocol import (
    DISCOVERY_PROBE,
    DS4_BUTTON_CROSS,
    DS4_DPAD_NONE,
    FEEDBACK_FLAG_KICKED,
    FEEDBACK_FLAG_PING_REPLY,
    FEEDBACK_FLAG_SLOTS_FULL,
    PROTOCOL_VERSION,
    ByePacket,
    HelloPacket,
    InputPacket,
    PingPacket,
    decode_feedback,
    encode_bye,
    encode_hello,
    encode_input,
    encode_ping,
)
from pc_host.slot_manager import DEFAULT_PLAYER_COLORS, SlotManager
from pc_host.udp_server import GamepadUDPServer
from pc_host.vigem_ds4 import MockDS4Manager


def _recv_feedback(sock: socket.socket, timeout: float = 1.5):
    sock.settimeout(timeout)
    data, _addr = sock.recvfrom(512)
    return decode_feedback(data)


def _wait_until(predicate, timeout: float = 2.0, interval: float = 0.02):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if predicate():
            return True
        time.sleep(interval)
    return predicate()


def test_slot_manager_seq_wrap_and_watchdogs():
    mgr = MockDS4Manager()
    sent = []
    sm = SlotManager(
        controller_manager=mgr,
        max_slots=4,
        feedback_sender=lambda addr, pkt: sent.append((addr, pkt)),
        idle_timeout_s=0.25,
        disconnect_timeout_s=15.0,
    )
    try:
        t0 = 100.0
        addr = ("127.0.0.1", 55001)
        slot = sm.handle_hello(HelloPacket(client_id=101, battery_pct=90, device_name="Phone A"), addr, now_mono=t0)
        assert slot == 0
        assert len(sent) == 1
        assert sent[-1][1].slot_index == 0
        assert (sent[-1][1].led_r, sent[-1][1].led_g, sent[-1][1].led_b) == DEFAULT_PLAYER_COLORS[0]

        # Accept seq 0xFFFFFFFE, 0xFFFFFFFF, then wrap to 0
        assert sm.handle_input(
            InputPacket(client_id=101, seq=0xFFFFFFFE, timestamp_us=1000, lx=250), addr, now_mono=t0 + 0.01
        ) is True
        assert sm.handle_input(
            InputPacket(client_id=101, seq=0xFFFFFFFF, timestamp_us=9000, lx=240), addr, now_mono=t0 + 0.02
        ) is True
        # Out-of-order / duplicate rejected
        assert sm.handle_input(
            InputPacket(client_id=101, seq=0xFFFFFFFE, timestamp_us=1000, lx=10), addr, now_mono=t0 + 0.025
        ) is False
        assert sm.handle_input(
            InputPacket(client_id=101, seq=0xFFFFFFFF, timestamp_us=9000, lx=10), addr, now_mono=t0 + 0.026
        ) is False
        # Wrap to 0 accepted
        assert sm.handle_input(
            InputPacket(client_id=101, seq=0, timestamp_us=17000, lx=220, buttons=DS4_DPAD_NONE | DS4_BUTTON_CROSS),
            addr,
            now_mono=t0 + 0.03,
        ) is True

        ctrl = sm.get_controller(0)
        assert ctrl is not None
        assert ctrl.last_report.Report.bThumbLX == 220

        # 250ms idle neutralizer
        sm.tick_watchdogs(now_mono=t0 + 0.30)
        snap = sm.get_slots_snapshot(now_mono=t0 + 0.30)
        assert snap[0]["connected"] is True
        assert snap[0]["idle"] is True
        assert ctrl.last_report.Report.bThumbLX == 128
        assert ctrl.last_report.Report.wButtons == DS4_DPAD_NONE

        # 15s disconnect timeout
        sm.tick_watchdogs(now_mono=t0 + 16.0)
        snap2 = sm.get_slots_snapshot(now_mono=t0 + 16.0)
        assert snap2[0]["connected"] is False
        assert sm.slots_used() == 0
    finally:
        sm.close_all()
        mgr.close()


def test_udp_multi_phone_reconnect_kick_rumble_and_discovery():
    mgr = MockDS4Manager()
    sm = SlotManager(controller_manager=mgr, max_slots=4, idle_timeout_s=0.25)
    server = GamepadUDPServer(
        slot_manager=sm,
        host="127.0.0.1",
        udp_port=0,
        discovery_port=0,
        http_port=8080,
        host_name="TEST-PC",
    )
    server.start()
    socks = []
    try:
        target = ("127.0.0.1", server.udp_port)

        # 1. Connect 4 concurrent simulated phones
        for i in range(4):
            s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
            socks.append(s)
            cid = 1000 + i
            s.sendto(
                encode_hello(HelloPacket(client_id=cid, battery_pct=80 + i, device_name="Phone {}".format(i))),
                target,
            )
            fb = _recv_feedback(s)
            assert fb.slot_index == i
            assert (fb.led_r, fb.led_g, fb.led_b) == DEFAULT_PLAYER_COLORS[i]

            s.sendto(
                encode_input(
                    InputPacket(
                        client_id=cid,
                        seq=1,
                        timestamp_us=16000,
                        lx=20 + i * 50,
                        ly=128,
                        buttons=DS4_DPAD_NONE | DS4_BUTTON_CROSS,
                    )
                ),
                target,
            )

        assert _wait_until(
            lambda: all(
                sm.get_slots_snapshot()[i]["state"]["lx"] == 20 + i * 50 for i in range(4)
            )
        )
        snap = sm.get_slots_snapshot()
        for i in range(4):
            assert snap[i]["connected"] is True
            assert snap[i]["device_name"] == "Phone {}".format(i)
            assert snap[i]["state"]["lx"] == 20 + i * 50

        # 2. 5th phone rejected with SLOTS_FULL
        s5 = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        socks.append(s5)
        s5.sendto(encode_hello(HelloPacket(client_id=9999, battery_pct=50, device_name="Extra")), target)
        fb5 = _recv_feedback(s5)
        assert fb5.slot_index == 255
        assert bool(fb5.flags & FEEDBACK_FLAG_SLOTS_FULL) is True

        # 3. Reconnect phone 1 from a BRAND NEW UDP port -> reuses slot 1!
        s1_reconn = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        socks.append(s1_reconn)
        s1_reconn.sendto(
            encode_hello(HelloPacket(client_id=1001, battery_pct=77, device_name="Phone 1 Reconnected")),
            target,
        )
        fb_reconn = _recv_feedback(s1_reconn)
        assert fb_reconn.slot_index == 1
        assert sm.slots_used() == 4
        assert sm.get_slots_snapshot()[1]["device_name"] == "Phone 1 Reconnected"

        # 4. Ping echo test
        s1_reconn.sendto(encode_ping(PingPacket(client_id=1001, seq=1, client_time_us=987654)), target)
        fb_ping = _recv_feedback(s1_reconn)
        assert fb_ping.slot_index == 1
        assert bool(fb_ping.flags & FEEDBACK_FLAG_PING_REPLY) is True
        assert fb_ping.echo_time_us == 987654

        # 5. Simulated game rumble + lightbar callback delivered over UDP
        ctrl1 = sm.get_controller(1)
        assert ctrl1 is not None
        ctrl1.simulate_feedback(large=220, small=110, r=255, g=87, b=34)
        fb_game = _recv_feedback(s1_reconn)
        assert fb_game.slot_index == 1
        assert fb_game.large_motor == 220
        assert fb_game.small_motor == 110
        assert (fb_game.led_r, fb_game.led_g, fb_game.led_b) == (255, 87, 34)

        # 6. Test rumble triggers start AND automatic 0,0 stop after duration_ms
        assert sm.trigger_test_rumble(1, large=180, small=90, duration_ms=120) is True
        fb_start = _recv_feedback(s1_reconn)
        assert (fb_start.large_motor, fb_start.small_motor) == (180, 90)
        fb_stop = _recv_feedback(s1_reconn, timeout=1.5)
        assert (fb_stop.large_motor, fb_stop.small_motor) == (0, 0)

        # 7. Real 250ms watchdog neutralizer
        time.sleep(0.35)
        assert sm.get_slots_snapshot()[0]["idle"] is True
        assert sm.get_controller(0).last_report.Report.bThumbLX == 128

        # 8. Kick slot 2 sends KICKED flag and frees slot
        assert sm.kick_slot(2) is True
        fb_kick = _recv_feedback(socks[2])
        assert fb_kick.slot_index == 2
        assert bool(fb_kick.flags & FEEDBACK_FLAG_KICKED) is True
        assert sm.get_slots_snapshot()[2]["connected"] is False
        assert sm.slots_used() == 3

        # 9. Clean BYE frees slot 0
        socks[0].sendto(encode_bye(ByePacket(client_id=1000)), target)
        assert _wait_until(lambda: sm.slots_used() == 2)

        # 10. LAN discovery probe returns expected JSON
        dsock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        socks.append(dsock)
        dsock.settimeout(1.5)
        dsock.sendto(DISCOVERY_PROBE, ("127.0.0.1", server.discovery_port))
        ddata, _daddr = dsock.recvfrom(1024)
        djson = json.loads(ddata.decode("utf-8"))
        assert djson["name"] == "TEST-PC"
        assert djson["udp_port"] == server.udp_port
        assert djson["http_port"] == 8080
        assert djson["slots_used"] == 2
        assert djson["slots_max"] == 4
        assert djson["protocol"] == PROTOCOL_VERSION
    finally:
        for s in socks:
            s.close()
        server.stop()
        sm.close_all()
        mgr.close()


def _http_request(url: str, method: str = "GET", body: bytes = None, headers: dict = None):
    req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=3.0) as resp:
            return resp.status, dict(resp.headers.items()), resp.read()
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers.items()), err.read()


def test_dashboard_http_and_websocket_endpoints():
    mgr = MockDS4Manager()
    sm = SlotManager(controller_manager=mgr, max_slots=4)
    udp_server = GamepadUDPServer(
        slot_manager=sm,
        host="127.0.0.1",
        udp_port=0,
        discovery_port=0,
        http_port=0,
        host_name="DASH-TEST",
    )
    udp_server.start()

    tmpdir = tempfile.mkdtemp(prefix="phonepad_test_")
    fake_apk = os.path.join(tmpdir, "phonepad.apk")

    ready_evt = threading.Event()
    server_holder = {}

    def _run_tornado():
        asyncio.set_event_loop(asyncio.new_event_loop())
        loop = tornado.ioloop.IOLoop.current()
        ctx = DashboardContext(
            slot_manager=sm,
            host_name="DASH-TEST",
            udp_port=udp_server.udp_port,
            discovery_port=udp_server.discovery_port,
            http_port=0,
            vigem_ready=False,
            vigem_mode="mock",
            vigem_error="Test mock mode",
            apk_path=fake_apk,
        )
        dash = DashboardServer(ctx=ctx, host="127.0.0.1", port=0)
        dash.start()
        server_holder["loop"] = loop
        server_holder["dash"] = dash
        server_holder["ctx"] = ctx
        ready_evt.set()
        loop.start()

    t = threading.Thread(target=_run_tornado, daemon=True)
    t.start()
    assert ready_evt.wait(timeout=3.0)

    dash = server_holder["dash"]
    loop = server_holder["loop"]
    base = "http://127.0.0.1:{}".format(dash.port)
    phone_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)

    try:
        # Connect one phone over UDP
        phone_sock.sendto(
            encode_hello(HelloPacket(client_id=4242, battery_pct=65, device_name="Pixel Test")),
            ("127.0.0.1", udp_server.udp_port),
        )
        fb = _recv_feedback(phone_sock)
        assert fb.slot_index == 0

        # GET /api/status
        code, headers, body = _http_request(base + "/api/status")
        assert code == 200
        status = json.loads(body.decode("utf-8"))
        assert status["host_name"] == "DASH-TEST"
        assert status["udp_port"] == udp_server.udp_port
        assert status["vigem_ready"] is False
        assert status["vigem_mode"] == "mock"
        assert status["vigem_error"] == "Test mock mode"
        assert status["apk_available"] is False
        assert status["apk_size_bytes"] == 0
        assert status["max_slots"] == 4
        assert isinstance(status["ips"], list) and len(status["ips"]) >= 1
        assert isinstance(status["selected_ip"], str)
        assert len(status["slots"]) == 4
        assert status["slots"][0]["connected"] is True
        assert status["slots"][0]["device_name"] == "Pixel Test"

        # GET /api/qr.svg
        code, headers, body = _http_request(
            base + "/api/qr.svg?data=phonepad%3A%2F%2F192.168.1.50%3A42420"
        )
        assert code == 200
        assert "image/svg+xml" in headers.get("Content-Type", "")
        svg_text = body.decode("utf-8")
        assert "<svg" in svg_text and "<path" in svg_text

        # Missing data param -> 400
        code, _headers, _body = _http_request(base + "/api/qr.svg")
        assert code == 400

        # POST /api/slot/0/rumble delivers real UDP feedback
        code, _headers, body = _http_request(
            base + "/api/slot/0/rumble",
            method="POST",
            body=json.dumps({"large": 200, "small": 140, "duration_ms": 100}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        assert code == 200
        assert json.loads(body.decode("utf-8"))["ok"] is True
        fb_rumble = _recv_feedback(phone_sock)
        assert (fb_rumble.large_motor, fb_rumble.small_motor) == (200, 140)
        fb_stop = _recv_feedback(phone_sock)
        assert (fb_stop.large_motor, fb_stop.small_motor) == (0, 0)

        # Out of range slot -> 404
        code, _headers, _body = _http_request(base + "/api/slot/9/rumble", method="POST", body=b"{}")
        assert code == 404

        # GET /download/phonepad.apk when missing -> 404 JSON
        code, _headers, _body = _http_request(base + "/download/phonepad.apk")
        assert code == 404

        # Create temp APK and verify download
        apk_payload = b"PK\x03\x04FAKE_PHONEPAD_APK_BYTES"
        with open(fake_apk, "wb") as fh:
            fh.write(apk_payload)
        code, headers, body = _http_request(base + "/download/phonepad.apk")
        assert code == 200
        assert body == apk_payload
        assert "phonepad.apk" in headers.get("Content-Disposition", "")
        assert "application/vnd.android.package-archive" in headers.get("Content-Type", "")

        # WS /ws receives telemetry frame matching contract
        ws_messages = []
        ws_done = threading.Event()

        async def _ws_client():
            conn = await tornado.websocket.websocket_connect(
                "ws://127.0.0.1:{}/ws".format(dash.port)
            )
            msg = await conn.read_message()
            ws_messages.append(json.loads(msg))
            conn.close()
            ws_done.set()

        loop.add_callback(_ws_client)
        assert ws_done.wait(timeout=3.0)
        assert len(ws_messages) == 1
        tmsg = ws_messages[0]
        assert tmsg["type"] == "telemetry"
        assert tmsg["vigem_mode"] == "mock"
        assert tmsg["apk_available"] is True
        assert len(tmsg["slots"]) == 4
        assert tmsg["slots"][0]["connected"] is True

        # POST /api/slot/0/kick kicks phone over UDP
        code, _headers, body = _http_request(base + "/api/slot/0/kick", method="POST", body=b"")
        assert code == 200
        assert json.loads(body.decode("utf-8"))["ok"] is True
        fb_kick = _recv_feedback(phone_sock)
        assert bool(fb_kick.flags & FEEDBACK_FLAG_KICKED) is True
        assert sm.slots_used() == 0
    finally:
        phone_sock.close()
        loop.add_callback(lambda: (dash.stop(), loop.stop()))
        t.join(timeout=2.0)
        udp_server.stop()
        sm.close_all()
        mgr.close()
        if os.path.exists(fake_apk):
            os.remove(fake_apk)
        if os.path.isdir(tmpdir):
            os.rmdir(tmpdir)
