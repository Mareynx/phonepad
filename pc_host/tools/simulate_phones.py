"""Standalone multi-phone UDP test simulator for PhonePad PC Host.

Usage:
    python pc_host/tools/simulate_phones.py --host 127.0.0.1 --port 42420 --count 2 --hz 125 --duration 10

Compatible with Python 3.7+.
"""

import argparse
import json
import math
import os
import random
import socket
import sys
import threading
import time
from typing import List, Optional

# Allow running directly as `python pc_host/tools/simulate_phones.py`
_PROJECT_ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
if _PROJECT_ROOT not in sys.path:
    sys.path.insert(0, _PROJECT_ROOT)

from pc_host.protocol import (  # noqa: E402
    DEFAULT_DISCOVERY_PORT,
    DEFAULT_UDP_PORT,
    DISCOVERY_PROBE,
    DS4_BUTTON_CIRCLE,
    DS4_BUTTON_CROSS,
    DS4_BUTTON_L1,
    DS4_BUTTON_L2,
    DS4_BUTTON_R1,
    DS4_BUTTON_R2,
    DS4_BUTTON_SQUARE,
    DS4_BUTTON_TRIANGLE,
    DS4_DPAD_NONE,
    DS4_TOUCH_MAX_X,
    DS4_TOUCH_MAX_Y,
    FEEDBACK_FLAG_KICKED,
    FEEDBACK_FLAG_PING_REPLY,
    FEEDBACK_FLAG_SLOTS_FULL,
    TOUCH_FLAG_FINGER1,
    TOUCH_FLAG_FINGER2,
    ByePacket,
    HelloPacket,
    InputPacket,
    PingPacket,
    ProtocolError,
    decode_feedback,
    encode_bye,
    encode_hello,
    encode_input,
    encode_ping,
)

_SAMPLE_NAMES = [
    "Pixel 9 Pro",
    "Galaxy S24 Ultra",
    "OnePlus 13",
    "Nothing Phone (2)",
    "Xperia 1 VI",
    "ROG Phone 8",
    "Pixel 8a",
    "Xiaomi 14 Pro",
]


def discover_host(discovery_port: int, timeout_s: float = 1.5) -> Optional[dict]:
    """Send a LAN UDP broadcast discovery probe and return the first host response."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.settimeout(timeout_s)
        sock.sendto(DISCOVERY_PROBE, ("255.255.255.255", discovery_port))
        data, addr = sock.recvfrom(1024)
        info = json.loads(data.decode("utf-8"))
        info["host_ip"] = addr[0]
        return info
    except OSError:
        return None
    finally:
        sock.close()


class SimulatedPhone:
    """Simulates a single Android phone streaming DS4 input and receiving feedback."""

    def __init__(
        self,
        index: int,
        host: str,
        port: int,
        hz: float,
        stop_event: threading.Event,
    ) -> None:
        self.index = index
        self.host = host
        self.port = port
        self.hz = max(10.0, float(hz))
        self.stop_event = stop_event

        self.client_id = random.randint(0x10000, 0x7FFFFFFF)
        self.device_name = _SAMPLE_NAMES[index % len(_SAMPLE_NAMES)]
        self.battery_pct = max(25, 96 - index * 9)
        self.assigned_slot = None  # type: Optional[int]
        self.last_rtt_ms = None  # type: Optional[float]
        self.rtt_samples = []  # type: List[float]
        self.feedback_count = 0
        self.packets_sent = 0
        self.kicked = False

        self._sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self._sock.settimeout(0.05)
        self._start_perf = time.perf_counter()

    def _now_us(self) -> int:
        return int((time.perf_counter() - self._start_perf) * 1_000_000) & 0xFFFFFFFF

    def _rx_loop(self) -> None:
        last_rumble = (0, 0)
        last_led = (-1, -1, -1)
        while not self.stop_event.is_set() and not self.kicked:
            try:
                data, _addr = self._sock.recvfrom(512)
            except socket.timeout:
                continue
            except OSError:
                break

            try:
                fb = decode_feedback(data)
            except ProtocolError:
                continue

            self.feedback_count += 1
            if fb.flags & FEEDBACK_FLAG_SLOTS_FULL:
                print("[{}] Server slots full (rejected)".format(self.device_name))
                self.kicked = True
                break

            if fb.flags & FEEDBACK_FLAG_KICKED:
                print("[{}] Kicked from slot {}".format(self.device_name, fb.slot_index))
                self.kicked = True
                break

            if self.assigned_slot != fb.slot_index and fb.slot_index != 255:
                self.assigned_slot = fb.slot_index
                print(
                    "[{}] Assigned slot P{} | LED=({},{},{})".format(
                        self.device_name,
                        fb.slot_index + 1,
                        fb.led_r,
                        fb.led_g,
                        fb.led_b,
                    )
                )

            if fb.flags & FEEDBACK_FLAG_PING_REPLY:
                now_us = self._now_us()
                delta_us = (now_us - fb.echo_time_us) & 0xFFFFFFFF
                if delta_us < 10_000_000:
                    rtt_ms = delta_us / 1000.0
                    self.last_rtt_ms = rtt_ms
                    self.rtt_samples.append(rtt_ms)

            rumble = (fb.large_motor, fb.small_motor)
            led = (fb.led_r, fb.led_g, fb.led_b)
            if rumble != last_rumble or led != last_led:
                print(
                    "[{} P{}] Feedback: rumble=({},{}) led=({},{},{})".format(
                        self.device_name,
                        (fb.slot_index + 1) if fb.slot_index < 8 else 0,
                        fb.large_motor,
                        fb.small_motor,
                        fb.led_r,
                        fb.led_g,
                        fb.led_b,
                    )
                )
                last_rumble = rumble
                last_led = led

    def run(self, duration_s: float) -> None:
        rx_thread = threading.Thread(target=self._rx_loop, daemon=True)
        rx_thread.start()

        target = (self.host, self.port)
        hello = HelloPacket(
            client_id=self.client_id,
            battery_pct=self.battery_pct,
            device_name=self.device_name,
        )
        self._sock.sendto(encode_hello(hello), target)

        interval = 1.0 / self.hz
        start_time = time.monotonic()
        end_time = start_time + duration_s
        next_tick = start_time
        last_ping = 0.0
        seq = 1
        ping_seq = 1
        phase_offset = self.index * 1.15

        try:
            while not self.stop_event.is_set() and not self.kicked:
                now = time.monotonic()
                if now >= end_time:
                    break
                t = now - start_time + phase_offset

                # Smooth circular left/right sticks
                lx = int(round(128 + 115 * math.cos(t * 2.1)))
                ly = int(round(128 + 115 * math.sin(t * 2.1)))
                rx = int(round(128 + 110 * math.cos(-t * 1.6)))
                ry = int(round(128 + 110 * math.sin(-t * 1.6)))

                # Sweeping triggers
                l2 = int(round(127.5 * (1.0 + math.sin(t * 1.9))))
                r2 = int(round(127.5 * (1.0 + math.cos(t * 2.3))))

                # Cycling buttons & D-pad
                cycle = int(t * 3.0) % 10
                dpad = cycle if cycle < 8 else DS4_DPAD_NONE
                buttons = dpad
                if cycle == 0:
                    buttons |= DS4_BUTTON_CROSS
                elif cycle == 1:
                    buttons |= DS4_BUTTON_CIRCLE
                elif cycle == 2:
                    buttons |= DS4_BUTTON_TRIANGLE
                elif cycle == 3:
                    buttons |= DS4_BUTTON_SQUARE
                elif cycle == 4:
                    buttons |= DS4_BUTTON_L1
                elif cycle == 5:
                    buttons |= DS4_BUTTON_R1
                if l2 > 20:
                    buttons |= DS4_BUTTON_L2
                if r2 > 20:
                    buttons |= DS4_BUTTON_R2

                # 2-finger touchpad figure-8 trajectories
                f1_x = int(round((DS4_TOUCH_MAX_X * 0.5) + (DS4_TOUCH_MAX_X * 0.38) * math.sin(t * 1.8)))
                f1_y = int(round((DS4_TOUCH_MAX_Y * 0.5) + (DS4_TOUCH_MAX_Y * 0.36) * math.sin(t * 3.6)))
                f2_x = int(round((DS4_TOUCH_MAX_X * 0.5) - (DS4_TOUCH_MAX_X * 0.34) * math.cos(t * 1.4)))
                f2_y = int(round((DS4_TOUCH_MAX_Y * 0.5) + (DS4_TOUCH_MAX_Y * 0.34) * math.sin(t * 2.8)))

                # Sinusoidal 6-axis IMU
                gyro_x = int(round(math.sin(t * 3.0) * 720))
                gyro_y = int(round(math.cos(t * 2.4) * 540))
                gyro_z = int(round(math.sin(t * 1.7) * 400))
                tilt = 0.25 * math.sin(t * 1.3)
                accel_x = int(round(math.sin(tilt) * 8192))
                accel_y = int(round(math.sin(tilt * 0.7) * 8192))
                accel_z = int(round(math.cos(tilt) * 8192))

                pkt = InputPacket(
                    client_id=self.client_id,
                    seq=seq,
                    timestamp_us=self._now_us(),
                    buttons=buttons,
                    special=0,
                    lx=lx,
                    ly=ly,
                    rx=rx,
                    ry=ry,
                    l2=l2,
                    r2=r2,
                    gyro_x=gyro_x,
                    gyro_y=gyro_y,
                    gyro_z=gyro_z,
                    accel_x=accel_x,
                    accel_y=accel_y,
                    accel_z=accel_z,
                    touch_flags=TOUCH_FLAG_FINGER1 | TOUCH_FLAG_FINGER2,
                    f1_id=1,
                    f1_x=f1_x,
                    f1_y=f1_y,
                    f2_id=2,
                    f2_x=f2_x,
                    f2_y=f2_y,
                )
                self._sock.sendto(encode_input(pkt), target)
                seq = (seq + 1) & 0xFFFFFFFF
                self.packets_sent += 1

                if now - last_ping >= 0.5:
                    ping = PingPacket(
                        client_id=self.client_id,
                        seq=ping_seq,
                        client_time_us=self._now_us(),
                    )
                    self._sock.sendto(encode_ping(ping), target)
                    ping_seq = (ping_seq + 1) & 0xFFFFFFFF
                    last_ping = now

                next_tick += interval
                sleep_s = next_tick - time.monotonic()
                if sleep_s > 0:
                    time.sleep(sleep_s)
                else:
                    next_tick = time.monotonic()
        finally:
            if not self.kicked:
                try:
                    self._sock.sendto(encode_bye(ByePacket(client_id=self.client_id)), target)
                except OSError:
                    pass
            rx_thread.join(timeout=0.2)
            self._sock.close()


def main(argv: Optional[List[str]] = None) -> int:
    parser = argparse.ArgumentParser(description="PhonePad multi-phone UDP controller simulator")
    parser.add_argument("--host", default="127.0.0.1", help="PC Host IP address (default: 127.0.0.1)")
    parser.add_argument("--port", type=int, default=DEFAULT_UDP_PORT, help="Gamepad UDP port")
    parser.add_argument(
        "--discovery-port", type=int, default=DEFAULT_DISCOVERY_PORT, help="Discovery UDP port"
    )
    parser.add_argument("--discover", action="store_true", help="Discover host over LAN broadcast first")
    parser.add_argument("--count", type=int, default=2, help="Number of simulated phones (1..8)")
    parser.add_argument("--hz", type=float, default=125.0, help="Input report rate in Hz")
    parser.add_argument("--duration", type=float, default=10.0, help="Run duration in seconds")
    args = parser.parse_args(argv)

    host = args.host
    port = args.port

    if args.discover:
        print("Probing LAN discovery on UDP :{}...".format(args.discovery_port))
        found = discover_host(args.discovery_port)
        if found:
            host = found["host_ip"]
            port = int(found["udp_port"])
            print("Discovered host '{}' at {}:{} ({}/{})".format(
                found.get("name"), host, port, found.get("slots_used"), found.get("slots_max")
            ))
        else:
            print("No host responded to broadcast probe; falling back to {}:{}".format(host, port))

    count = max(1, min(8, args.count))
    stop_event = threading.Event()
    phones = [
        SimulatedPhone(i, host=host, port=port, hz=args.hz, stop_event=stop_event)
        for i in range(count)
    ]

    print(
        "Streaming {} simulated phone(s) to {}:{} at {:.1f} Hz for {:.1f}s...".format(
            count, host, port, args.hz, args.duration
        )
    )

    threads = []  # type: List[threading.Thread]
    for phone in phones:
        t = threading.Thread(target=phone.run, args=(args.duration,), daemon=True)
        t.start()
        threads.append(t)

    try:
        for t in threads:
            while t.is_alive():
                t.join(timeout=0.2)
    except KeyboardInterrupt:
        print("\nStopping simulator...")
        stop_event.set()
        for t in threads:
            t.join(timeout=1.0)

    print("\nSummary:")
    for phone in phones:
        avg_rtt = (
            sum(phone.rtt_samples) / len(phone.rtt_samples)
            if phone.rtt_samples
            else 0.0
        )
        print(
            "  {} (slot={}): sent={} packets, feedback={} packets, avg_rtt={:.2f}ms".format(
                phone.device_name,
                "P{}".format(phone.assigned_slot + 1) if phone.assigned_slot is not None else "none",
                phone.packets_sent,
                phone.feedback_count,
                avg_rtt,
            )
        )
    return 0


if __name__ == "__main__":
    sys.exit(main())
