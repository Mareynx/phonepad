"""Comprehensive tests for YAML LayoutStore, disk hot-reload, UDP layout_rev signaling,
and Tornado /api/layouts* REST + WebSocket endpoints."""

import asyncio
import json
import os
import shutil
import socket
import tempfile
import threading
import time
import urllib.error
import urllib.request

import pytest
import tornado.ioloop
import tornado.websocket
import yaml

from pc_host.dashboard_server import DashboardContext, DashboardServer
from pc_host.layout_store import (
    BUILTIN_IDS,
    COORD_MAX,
    COORD_MIN,
    SIZE_MAX,
    SIZE_MIN,
    LayoutStore,
    sanitize_id,
    validate_layout,
)
from pc_host.protocol import (
    FeedbackPacket,
    HelloPacket,
    PingPacket,
    decode_feedback,
    encode_feedback,
    encode_hello,
    encode_ping,
)
from pc_host.slot_manager import SlotManager
from pc_host.udp_server import GamepadUDPServer
from pc_host.vigem_ds4 import MockDS4Manager


def _http_request(url, method="GET", body=None, headers=None):
    req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=3.0) as resp:
            return resp.status, dict(resp.headers.items()), resp.read()
    except urllib.error.HTTPError as err:
        return err.code, dict(err.headers.items()), err.read()


def _recv_feedback(sock, timeout=2.0):
    sock.settimeout(timeout)
    data, _addr = sock.recvfrom(512)
    return decode_feedback(data)


def _sample_custom_layout(layout_id="retro_nes", name="Retro NES Pad"):
    return {
        "id": layout_id,
        "name": name,
        "orientation": "landscape",
        "imu_profile": "ds4_landscape",
        "description": "Minimal 2-button retro layout",
        "controls": [
            {
                "id": "dpad",
                "type": "dpad",
                "binding": "dpad",
                "label": "D-PAD",
                "glyph": "none",
                "x": 0.16,
                "y": 0.55,
                "size": 0.34,
                "height": 0.34,
                "shape": "cross",
                "accent": "default",
            },
            {
                "id": "btn_b",
                "type": "button",
                "binding": "square",
                "label": "B",
                "glyph": "none",
                "x": 0.74,
                "y": 0.58,
                "size": 0.20,
                "height": 0.20,
                "shape": "circle",
                "accent": "coral",
            },
            {
                "id": "btn_a",
                "type": "button",
                "binding": "cross",
                "label": "A",
                "glyph": "none",
                "x": 0.88,
                "y": 0.52,
                "size": 0.20,
                "height": 0.20,
                "shape": "circle",
                "accent": "vermilion",
            },
        ],
    }


def test_builtin_presets_seed_and_validate():
    tmpdir = tempfile.mkdtemp(prefix="phonepad_layouts_")
    try:
        store = LayoutStore(tmpdir)
        assert store.rev == 1
        assert store.active_id == "ds4_default"

        layouts = store.list_layouts()
        ids = [item["id"] for item in layouts]
        assert ids == ["ds4_default", "wii_dolphin", "wii_nunchuk", "racing_arcade"]
        for item in layouts:
            assert item["builtin"] is True
            assert os.path.isfile(os.path.join(tmpdir, "{}.yaml".format(item["id"])))
            parsed_yaml = yaml.safe_load(item["yaml"])
            assert parsed_yaml["id"] == item["id"]
            assert len(parsed_yaml["controls"]) == len(item["controls"])

        ds4 = store.get_layout("ds4_default")
        assert ds4["orientation"] == "landscape"
        assert ds4["imu_profile"] == "ds4_landscape"
        ds4_bindings = set(c["binding"] for c in ds4["controls"])
        for req in (
            "l2", "r2", "l1", "r1", "touchpad", "touchpad_click",
            "share", "ps", "options", "dpad", "left_stick", "l3",
            "triangle", "circle", "cross", "square", "right_stick", "r3",
        ):
            assert req in ds4_bindings

        wii = store.get_layout("wii_dolphin")
        assert wii["orientation"] == "portrait"
        assert wii["imu_profile"] == "wii_portrait"
        r2_wings = [c for c in wii["controls"] if c["binding"] == "r2"]
        assert len(r2_wings) == 2

        nunchuk = store.get_layout("wii_nunchuk")
        assert nunchuk["orientation"] == "portrait"
        assert nunchuk["imu_profile"] == "wii_portrait"
        nunchuk_bindings = set(c["binding"] for c in nunchuk["controls"])
        assert {"left_stick", "l1", "l2", "r2", "r3", "cross", "dpad"}.issubset(nunchuk_bindings)

        racing = store.get_layout("racing_arcade")
        assert racing["orientation"] == "landscape"
        assert racing["imu_profile"] == "ds4_landscape"
        racing_bindings = set(c["binding"] for c in racing["controls"])
        assert {"left_stick", "l2", "r2", "l1", "r1", "cross", "circle"}.issubset(racing_bindings)

        # Ensure pc_host/layouts in repo also has all 4 seeded YAML files
        repo_layouts_dir = os.path.join(
            os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "layouts"
        )
        for bid in BUILTIN_IDS:
            assert os.path.isfile(os.path.join(repo_layouts_dir, "{}.yaml".format(bid)))
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)


def test_schema_validation_sanitization_and_clamping():
    assert sanitize_id("  My Custom Pad!! 2026  ") == "my_custom_pad_2026"
    with pytest.raises(ValueError):
        sanitize_id("__global__")
    with pytest.raises(ValueError):
        sanitize_id("   ")

    raw = {
        "id": "Clamped Layout!!",
        "name": "Clamped Test",
        "orientation": "landscape",
        "imu_profile": "ds4_landscape",
        "controls": [
            {
                "id": "Btn 1!",
                "type": "button",
                "binding": "cross",
                "label": "A",
                "x": -5.0,
                "y": 99.0,
                "size": 0.001,
                "height": 5.0,
                "shape": "circle",
                "accent": "mint",
                "glyph": "cross",
            }
        ],
    }
    validated = validate_layout(raw)
    assert validated["id"] == "clamped_layout"
    ctrl = validated["controls"][0]
    assert ctrl["id"] == "btn_1"
    assert ctrl["x"] == COORD_MIN
    assert ctrl["y"] == COORD_MAX
    assert ctrl["size"] == SIZE_MIN
    assert ctrl["height"] == SIZE_MAX

    # Reject invalid enums and malformed controls
    bad_cases = [
        {"orientation": "upside_down"},
        {"imu_profile": "invalid_imu"},
        {"name": "   "},
        {"controls": []},
    ]
    for patch in bad_cases:
        candidate = _sample_custom_layout()
        candidate.update(patch)
        with pytest.raises(ValueError):
            validate_layout(candidate)

    ctrl_bad_cases = [
        {"type": "slider"},
        {"binding": "invalid_btn"},
        {"shape": "triangle_star"},
        {"accent": "neon_purple"},
        {"glyph": "star"},
        {"x": True},
        {"y": float("nan")},
    ]
    for patch in ctrl_bad_cases:
        candidate = _sample_custom_layout()
        candidate["controls"][0].update(patch)
        with pytest.raises(ValueError):
            validate_layout(candidate)

    # Reject duplicate control IDs within a layout
    dup = _sample_custom_layout()
    dup["controls"][1]["id"] = dup["controls"][0]["id"]
    with pytest.raises(ValueError):
        validate_layout(dup)


def test_store_save_activate_overrides_delete_and_rev_wrap():
    tmpdir = tempfile.mkdtemp(prefix="phonepad_layouts_")
    try:
        store = LayoutStore(tmpdir)
        assert store.rev == 1

        # Save custom from dict
        saved = store.save_from_dict(_sample_custom_layout("custom_pad", "Custom Pad"))
        assert saved["id"] == "custom_pad"
        assert store.rev == 2
        assert os.path.isfile(os.path.join(tmpdir, "custom_pad.yaml"))

        # Save custom from YAML with override id + activate for slot 1
        yaml_src = store.get_layout_yaml("custom_pad")
        saved2 = store.save_from_yaml(yaml_src, layout_id="slot_one_pad", activate=True, slot=1)
        assert saved2["id"] == "slot_one_pad"
        assert store.rev == 3
        assert store.active_id == "ds4_default"
        assert store.get_active_layout()["id"] == "ds4_default"
        assert store.get_active_layout(slot=0)["id"] == "ds4_default"
        assert store.get_active_layout(slot=1)["id"] == "slot_one_pad"
        assert store.get_slot_overrides() == {"1": "slot_one_pad"}

        # Global activate
        store.activate("wii_dolphin")
        assert store.active_id == "wii_dolphin"
        assert store.get_active_layout(slot=0)["id"] == "wii_dolphin"
        assert store.get_active_layout(slot=1)["id"] == "slot_one_pad"

        # Clear slot 1 override with __global__
        res = store.activate("__global__", slot=1)
        assert res["slot_overrides"] == {}
        assert store.get_active_layout(slot=1)["id"] == "wii_dolphin"

        # Reject deleting built-in layouts
        for bid in BUILTIN_IDS:
            with pytest.raises(ValueError):
                store.delete_layout(bid)

        # Deleting active custom layout falls back cleanly to ds4_default
        store.activate("custom_pad")
        store.activate("custom_pad", slot=2)
        assert store.active_id == "custom_pad"
        del_res = store.delete_layout("custom_pad")
        assert del_res["active_id"] == "ds4_default"
        assert store.get_slot_overrides() == {}
        assert not os.path.exists(os.path.join(tmpdir, "custom_pad.yaml"))

        # Verify rev wraps 255 -> 1 (never 0)
        store._rev = 255
        store.activate("ds4_default")
        assert store.rev == 1
        store.activate("wii_dolphin")
        assert store.rev == 2
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)


def test_disk_hot_reload_detects_add_edit_invalid_and_delete():
    tmpdir = tempfile.mkdtemp(prefix="phonepad_layouts_")
    changes = []
    try:
        store = LayoutStore(tmpdir, on_change=lambda: changes.append(store.rev))
        assert store.check_disk_changes() is False
        assert changes == []

        # 1. Manually drop a new YAML file onto disk
        custom_path = os.path.join(tmpdir, "manual_fighter.yaml")
        fighter = _sample_custom_layout("manual_fighter", "6-Button Fighter")
        with open(custom_path, "w", encoding="utf-8") as fh:
            yaml.safe_dump(fighter, fh, sort_keys=False)

        assert store.check_disk_changes() is True
        assert len(changes) == 1
        assert store.get_layout("manual_fighter")["name"] == "6-Button Fighter"
        assert store.check_disk_changes() is False

        # 2. Manually edit that YAML file on disk
        fighter["name"] = "Arcade Fighter V2"
        with open(custom_path, "w", encoding="utf-8") as fh:
            yaml.safe_dump(fighter, fh, sort_keys=False)

        assert store.check_disk_changes() is True
        assert len(changes) == 2
        assert store.get_layout("manual_fighter")["name"] == "Arcade Fighter V2"

        # 3. Write invalid YAML mid-edit -> ignored safely, keeps previous layout
        prev_rev = store.rev
        with open(custom_path, "w", encoding="utf-8") as fh:
            fh.write("id: manual_fighter\norientation: [broken\n")

        assert store.check_disk_changes() is False
        assert store.rev == prev_rev
        assert store.get_layout("manual_fighter")["name"] == "Arcade Fighter V2"

        # 4. Fix file on disk -> reloads cleanly
        fighter["name"] = "Arcade Fighter V3"
        with open(custom_path, "w", encoding="utf-8") as fh:
            yaml.safe_dump(fighter, fh, sort_keys=False)

        assert store.check_disk_changes() is True
        assert store.get_layout("manual_fighter")["name"] == "Arcade Fighter V3"

        # 5. Delete custom YAML file on disk -> removed and bumps rev
        os.remove(custom_path)
        assert store.check_disk_changes() is True
        with pytest.raises(KeyError):
            store.get_layout("manual_fighter")
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)


def test_udp_feedback_stamps_layout_rev_and_push_layout_update():
    tmpdir = tempfile.mkdtemp(prefix="phonepad_layouts_")
    mgr = MockDS4Manager()
    sm = SlotManager(controller_manager=mgr, max_slots=4)
    store = LayoutStore(tmpdir, on_change=sm.push_layout_update)
    sm.set_layout_rev_provider(store.get_rev)

    udp_server = GamepadUDPServer(
        slot_manager=sm,
        host="127.0.0.1",
        udp_port=0,
        discovery_port=0,
        http_port=8080,
        host_name="LAYOUT-UDP-TEST",
    )
    udp_server.start()
    s0 = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s1 = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        target = ("127.0.0.1", udp_server.udp_port)

        # HELLO receives layout_rev == 1 in byte 11
        s0.sendto(encode_hello(HelloPacket(client_id=2001, battery_pct=90, device_name="P1")), target)
        fb0 = _recv_feedback(s0)
        assert fb0.slot_index == 0
        assert fb0.layout_rev == 1

        s1.sendto(encode_hello(HelloPacket(client_id=2002, battery_pct=85, device_name="P2")), target)
        fb1 = _recv_feedback(s1)
        assert fb1.slot_index == 1
        assert fb1.layout_rev == 1

        # PING reply stamps layout_rev
        s0.sendto(encode_ping(PingPacket(client_id=2001, seq=1, client_time_us=11111)), target)
        fb_ping = _recv_feedback(s0)
        assert fb_ping.layout_rev == 1

        # Game feedback stamps layout_rev
        sm.get_controller(0).simulate_feedback(large=120, small=60, r=10, g=20, b=30)
        fb_game = _recv_feedback(s0)
        assert fb_game.layout_rev == 1

        # Bump layout and push targeted update to slot 1 only
        store.activate("wii_dolphin", slot=1)
        assert store.rev == 2
        pushed = sm.push_layout_update(slot_index=1)
        assert pushed == 1
        fb1_upd = _recv_feedback(s1)
        assert fb1_upd.slot_index == 1
        assert fb1_upd.layout_rev == 2

        # Slot 0 should not have received the targeted slot-1 push
        s0.settimeout(0.15)
        with pytest.raises(socket.timeout):
            s0.recvfrom(512)

        # Broadcast push_layout_update(None) hits both connected phones
        store.activate("racing_arcade")
        assert store.rev == 3
        pushed_all = sm.push_layout_update()
        assert pushed_all == 2
        assert _recv_feedback(s0).layout_rev == 3
        assert _recv_feedback(s1).layout_rev == 3

        # Trigger test rumble also stamps current layout_rev
        assert sm.trigger_test_rumble(0, large=150, small=80, duration_ms=60) is True
        assert _recv_feedback(s0).layout_rev == 3
        assert _recv_feedback(s0).layout_rev == 3
    finally:
        s0.close()
        s1.close()
        udp_server.stop()
        sm.close_all()
        mgr.close()
        shutil.rmtree(tmpdir, ignore_errors=True)


def test_tornado_layout_endpoints_ws_and_live_disk_hot_reload():
    tmpdir = tempfile.mkdtemp(prefix="phonepad_http_layouts_")
    mgr = MockDS4Manager()
    sm = SlotManager(controller_manager=mgr, max_slots=4)
    store = LayoutStore(tmpdir, on_change=sm.push_layout_update)
    sm.set_layout_rev_provider(store.get_rev)

    udp_server = GamepadUDPServer(
        slot_manager=sm,
        host="127.0.0.1",
        udp_port=0,
        discovery_port=0,
        http_port=0,
        host_name="LAYOUT-HTTP-TEST",
    )
    udp_server.start()

    ready_evt = threading.Event()
    holder = {}

    def _run_tornado():
        asyncio.set_event_loop(asyncio.new_event_loop())
        loop = tornado.ioloop.IOLoop.current()
        ctx = DashboardContext(
            slot_manager=sm,
            host_name="LAYOUT-HTTP-TEST",
            udp_port=udp_server.udp_port,
            discovery_port=udp_server.discovery_port,
            http_port=0,
            vigem_ready=False,
            vigem_mode="mock",
            layout_store=store,
        )
        dash = DashboardServer(ctx=ctx, host="127.0.0.1", port=0)
        dash.start()
        holder["loop"] = loop
        holder["dash"] = dash
        ready_evt.set()
        loop.start()

    t = threading.Thread(target=_run_tornado, daemon=True)
    t.start()
    assert ready_evt.wait(timeout=3.0)

    dash = holder["dash"]
    loop = holder["loop"]
    base = "http://127.0.0.1:{}".format(dash.port)
    phone_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)

    try:
        # Connect phone on slot 0
        phone_sock.sendto(
            encode_hello(HelloPacket(client_id=7777, battery_pct=88, device_name="Pixel Layout")),
            ("127.0.0.1", udp_server.udp_port),
        )
        fb_hello = _recv_feedback(phone_sock)
        assert fb_hello.slot_index == 0
        assert fb_hello.layout_rev == 1

        # 1. GET /api/layouts
        code, _h, body = _http_request(base + "/api/layouts")
        assert code == 200
        data = json.loads(body.decode("utf-8"))
        assert data["active_id"] == "ds4_default"
        assert data["rev"] == 1
        assert data["slot_overrides"] == {}
        assert len(data["layouts"]) == 4

        # 2. GET /api/layouts/active
        code, _h, body = _http_request(base + "/api/layouts/active?slot=0")
        assert code == 200
        act = json.loads(body.decode("utf-8"))
        assert act["rev"] == 1
        assert act["layout"]["id"] == "ds4_default"

        # 3. GET /api/layouts/<id>/yaml
        code, headers, body = _http_request(base + "/api/layouts/wii_dolphin/yaml")
        assert code == 200
        assert "text/yaml" in headers.get("Content-Type", "")
        parsed_yaml = yaml.safe_load(body.decode("utf-8"))
        assert parsed_yaml["id"] == "wii_dolphin"

        # 404 for unknown yaml
        code, _h, _b = _http_request(base + "/api/layouts/does_not_exist/yaml")
        assert code == 404

        # 4. POST /api/layouts (from dict + activate=True) -> pushes UDP MSG_FEEDBACK
        code, _h, body = _http_request(
            base + "/api/layouts",
            method="POST",
            body=json.dumps(
                {"layout": _sample_custom_layout("my_retro", "My Retro"), "activate": True, "slot": None}
            ).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        assert code == 200
        resp = json.loads(body.decode("utf-8"))
        assert resp["ok"] is True
        assert resp["rev"] == 2
        assert resp["layout"]["id"] == "my_retro"
        assert "my_retro" in resp["yaml"]

        fb_push = _recv_feedback(phone_sock)
        assert fb_push.layout_rev == 2

        # 5. POST /api/layouts (from YAML + per-slot override)
        yaml_payload = yaml.safe_dump(_sample_custom_layout("yaml_pad", "YAML Pad"), sort_keys=False)
        code, _h, body = _http_request(
            base + "/api/layouts",
            method="POST",
            body=json.dumps({"yaml": yaml_payload, "id": "yaml_pad_v2", "activate": True, "slot": 0}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        assert code == 200
        resp2 = json.loads(body.decode("utf-8"))
        assert resp2["ok"] is True
        assert resp2["layout"]["id"] == "yaml_pad_v2"
        assert resp2["rev"] == 3
        assert _recv_feedback(phone_sock).layout_rev == 3

        # Verify slot 0 resolves to override while global stays my_retro
        code, _h, body = _http_request(base + "/api/layouts/active?slot=0")
        assert json.loads(body.decode("utf-8"))["layout"]["id"] == "yaml_pad_v2"
        code, _h, body = _http_request(base + "/api/layouts/active")
        assert json.loads(body.decode("utf-8"))["layout"]["id"] == "my_retro"

        # Invalid POST returns 400
        code, _h, _b = _http_request(
            base + "/api/layouts",
            method="POST",
            body=json.dumps({"layout": {"id": "bad", "name": "Bad", "orientation": "invalid", "controls": []}}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        assert code == 400

        # 6. POST /api/layouts/__global__/activate with slot=0 clears override
        code, _h, body = _http_request(
            base + "/api/layouts/__global__/activate",
            method="POST",
            body=json.dumps({"slot": 0}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        assert code == 200
        act_res = json.loads(body.decode("utf-8"))
        assert act_res["ok"] is True
        assert act_res["rev"] == 4
        assert act_res["slot_overrides"] == {}
        assert _recv_feedback(phone_sock).layout_rev == 4

        # 7. POST /api/layouts/wii_nunchuk/activate globally
        code, _h, body = _http_request(
            base + "/api/layouts/wii_nunchuk/activate",
            method="POST",
            body=json.dumps({"slot": None}).encode("utf-8"),
            headers={"Content-Type": "application/json"},
        )
        assert code == 200
        act_res2 = json.loads(body.decode("utf-8"))
        assert act_res2["active_id"] == "wii_nunchuk"
        assert act_res2["rev"] == 5
        assert _recv_feedback(phone_sock).layout_rev == 5

        # 8. DELETE built-in -> 400; DELETE custom -> 200
        code, _h, _b = _http_request(base + "/api/layouts/ds4_default", method="DELETE")
        assert code == 400

        code, _h, body = _http_request(base + "/api/layouts/my_retro", method="DELETE")
        assert code == 200
        del_res = json.loads(body.decode("utf-8"))
        assert del_res["ok"] is True
        assert del_res["rev"] == 6
        assert _recv_feedback(phone_sock).layout_rev == 6

        # 9. /api/status and WS /ws include layout metadata
        code, _h, body = _http_request(base + "/api/status")
        assert code == 200
        st = json.loads(body.decode("utf-8"))
        assert st["active_layout_id"] == "wii_nunchuk"
        assert st["active_layout_name"] == "Wii Remote + Nunchuk"
        assert st["layout_rev"] == 6
        assert st["slot_layout_overrides"] == {}

        ws_msgs = []
        ws_done = threading.Event()

        async def _ws_read():
            conn = await tornado.websocket.websocket_connect(
                "ws://127.0.0.1:{}/ws".format(dash.port)
            )
            raw = await conn.read_message()
            ws_msgs.append(json.loads(raw))
            conn.close()
            ws_done.set()

        loop.add_callback(_ws_read)
        assert ws_done.wait(timeout=3.0)
        assert ws_msgs[0]["active_layout_id"] == "wii_nunchuk"
        assert ws_msgs[0]["active_layout_name"] == "Wii Remote + Nunchuk"
        assert ws_msgs[0]["layout_rev"] == 6
        assert ws_msgs[0]["slot_layout_overrides"] == {}

        # 10. Manual edit of .yaml on disk triggers 1.0s PeriodicCallback -> auto-pushes UDP MSG_FEEDBACK!
        nunchuk_path = os.path.join(tmpdir, "wii_nunchuk.yaml")
        with open(nunchuk_path, "r", encoding="utf-8") as fh:
            doc = yaml.safe_load(fh)
        doc["name"] = "Wii Nunchuk HotReloaded"
        with open(nunchuk_path, "w", encoding="utf-8") as fh:
            yaml.safe_dump(doc, fh, sort_keys=False)

        fb_hot = _recv_feedback(phone_sock, timeout=2.5)
        assert fb_hot.layout_rev == 7
        code, _h, body = _http_request(base + "/api/layouts/active")
        assert json.loads(body.decode("utf-8"))["layout"]["name"] == "Wii Nunchuk HotReloaded"
    finally:
        phone_sock.close()
        loop.add_callback(lambda: (dash.stop(), loop.stop()))
        t.join(timeout=2.0)
        udp_server.stop()
        sm.close_all()
        mgr.close()
        shutil.rmtree(tmpdir, ignore_errors=True)


def test_trigger_independent_invert_axis_and_invert_fill_roundtrip():
    tmpdir = tempfile.mkdtemp(prefix="phonepad_trig_invert_")
    try:
        store = LayoutStore(tmpdir)
        saved = store.save_from_dict(
            {
                "id": "split_triggers",
                "name": "Split Triggers",
                "orientation": "landscape",
                "imu_profile": "ds4_landscape",
                "controls": [
                    {
                        "id": "l2",
                        "type": "trigger",
                        "binding": "l2",
                        "label": "L2",
                        "x": 0.1,
                        "y": 0.2,
                        "size": 0.14,
                        "height": 0.28,
                        "invert_axis": True,
                        "invert_fill": False,
                    },
                    {
                        "id": "r2",
                        "type": "trigger",
                        "binding": "r2",
                        "label": "R2",
                        "x": 0.9,
                        "y": 0.2,
                        "size": 0.14,
                        "height": 0.28,
                        "invert_axis": False,
                        "invert_fill": True,
                    },
                ],
            },
            activate=True,
        )
        ctrls = saved["controls"]
        assert ctrls[0]["invert_axis"] is True
        assert ctrls[0]["invert_fill"] is False
        assert ctrls[1]["invert_axis"] is False
        assert ctrls[1]["invert_fill"] is True

        # Reload from YAML text on disk and confirm exact independent flags survive
        reloaded = LayoutStore(tmpdir).get_layout("split_triggers")
        assert reloaded["controls"][0]["invert_axis"] is True
        assert reloaded["controls"][0]["invert_fill"] is False
        assert reloaded["controls"][1]["invert_axis"] is False
        assert reloaded["controls"][1]["invert_fill"] is True
    finally:
        shutil.rmtree(tmpdir, ignore_errors=True)
