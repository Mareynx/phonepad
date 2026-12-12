# PhonePad Shared Protocol, API & Art Direction Contract

## 1. Project Root
`c:\Users\Administrator\Desktop\agent_sandbox\notepads\2026-12-12_phonepad-ds4`

## 2. Binary UDP Wire Protocol (Little-Endian, Version 1)
- Default Gamepad UDP Port: `42420`
- Default Discovery UDP Port: `42421`
- Default Dashboard HTTP/WS Port: `8080`
- Magic: 2 bytes `0x50, 0x50` (`"PP"`), `version = 1`

### Message Types
- `0x01` `MSG_INPUT` (Phone -> PC, **exact 48 bytes**, Python struct `<2sBBIIIHB6B6hBBHHBHH`):
  - `0..1`   `magic`: `b"PP"`
  - `2`      `msg_type`: `u8 = 0x01`
  - `3`      `version`: `u8 = 1`
  - `4..7`   `client_id`: `u32` (non-zero random per-install ID)
  - `8..11`  `seq`: `u32` (monotonic sequence number)
  - `12..15` `timestamp_us`: `u32` (phone monotonic microseconds mod 2^32)
  - `16..17` `buttons`: `u16` (DS4 `wButtons`: bits 0..3 = D-pad hat `0=N,1=NE,2=E,3=SE,4=S,5=SW,6=W,7=NW,8=NONE`; bit4=Square, bit5=Cross, bit6=Circle, bit7=Triangle, bit8=L1, bit9=R1, bit10=L2_digital, bit11=R2_digital, bit12=Share, bit13=Options, bit14=L3, bit15=R3)
  - `18`     `special`: `u8` (bit 0 = PS, bit 1 = Touchpad Click)
  - `19..22` `lx, ly, rx, ry`: `u8 x 4` (0..255, 128 = center; ly/ry: 0=up, 255=down)
  - `23..24` `l2, r2`: `u8 x 2` (0..255 analog triggers)
  - `25..30` `gyro_x, gyro_y, gyro_z`: `i16 x 3` (DS4 scale: `16` counts per deg/s, i.e. `round(rad_s * 57.2957795 * 16)`)
  - `31..36` `accel_x, accel_y, accel_z`: `i16 x 3` (DS4 scale: `8192` counts per g, i.e. `round((m_s2 / 9.80665) * 8192)`)
  - `37`     `touch_flags`: `u8` (bit 0 = finger 1 active, bit 1 = finger 2 active)
  - `38`     `f1_id`: `u8` (0..127 tracking id)
  - `39..40` `f1_x`: `u16` (0..1919)
  - `41..42` `f1_y`: `u16` (0..942)
  - `43`     `f2_id`: `u8` (0..127 tracking id)
  - `44..45` `f2_x`: `u16` (0..1919)
  - `46..47` `f2_y`: `u16` (0..942)

- `0x02` `MSG_PING` (Phone -> PC, **exact 16 bytes**, `<2sBBIII`):
  - `magic(2), msg_type(1=0x02), version(1=1), client_id(u32), seq(u32), client_time_us(u32)`

- `0x03` `MSG_HELLO` (Phone -> PC, variable `10 + name_len` bytes, header `<2sBBIBB`):
  - `magic(2), msg_type(1=0x03), version(1=1), client_id(u32), battery_pct(u8, 0..100 or 255 unknown), name_len(u8, <=64), utf8_name(name_len bytes)`

- `0x04` `MSG_BYE` (Phone -> PC, **exact 8 bytes**, `<2sBBI`):
  - `magic(2), msg_type(1=0x04), version(1=1), client_id(u32)`

- `0x10` `MSG_FEEDBACK` (PC -> Phone, **exact 20 bytes**, `<2sBBBBBBBBBBII`):
  - `0..1`   `magic`: `b"PP"`
  - `2`      `msg_type`: `u8 = 0x10`
  - `3`      `version`: `u8 = 1`
  - `4`      `slot_index`: `u8` (0..7; 255 if rejected/full)
  - `5`      `large_motor`: `u8` (0..255)
  - `6`      `small_motor`: `u8` (0..255)
  - `7..9`   `led_r, led_g, led_b`: `u8 x 3`
  - `10`     `flags`: `u8` (bit 0 = is_ping_reply, bit 1 = kicked, bit 2 = slots_full)
  - `11`     `reserved`: `u8 = 0`
  - `12..15` `echo_time_us`: `u32` (echoed `client_time_us` when ping reply, else 0)
  - `16..19` `server_seq`: `u32`

### LAN Auto-Discovery (UDP `:42421`)
- Request from Phone: `b"PP?1"` (4 bytes)
- Response from PC: UTF-8 JSON:
  `{"name":"<hostname>","udp_port":42420,"http_port":8080,"slots_used":1,"slots_max":4,"protocol":1}`

### QR Pairing URI Format
- Pairing QR: `phonepad://<ip>:<udp_port>`
- APK Download QR: `http://<ip>:<http_port>/download/phonepad.apk`

## 3. PC Dashboard HTTP + WebSocket API Contract (`:8080`)
- `GET /` -> `static/index.html`
- `GET /static/<path>` -> static assets (`styles.css`, `app.js`)
- `GET /api/status` -> JSON:
  ```json
  {
    "host_name": "DESKTOP-XYZ",
    "udp_port": 42420,
    "discovery_port": 42421,
    "http_port": 8080,
    "vigem_ready": true,
    "vigem_mode": "vigem" | "mock",
    "vigem_error": null,
    "apk_available": true,
    "apk_size_bytes": 4200000,
    "ips": [{"ip": "192.168.1.50", "label": "Wi-Fi", "preferred": true}],
    "selected_ip": "192.168.1.50",
    "max_slots": 4,
    "slots": [ /* same array as WS snapshot */ ]
  }
  ```
- `GET /api/qr.svg?data=<urlencoded>` -> `image/svg+xml` crisp QR SVG
- `POST /api/slot/<slot_index>/rumble` with JSON `{"large": 200, "small": 140, "duration_ms": 350}` -> `{"ok": true}`
- `POST /api/slot/<slot_index>/kick` -> `{"ok": true}`
- `GET /download/phonepad.apk` -> serves `pc_host/apk/phonepad.apk` (`application/vnd.android.package-archive`) or 404 JSON if not yet built
- `WS /ws` -> Pushes JSON at 30 Hz:
  ```json
  {
    "type": "telemetry",
    "ts": 1734020000.123,
    "vigem_ready": true,
    "vigem_mode": "vigem",
    "apk_available": true,
    "slots": [
      {
        "slot": 0,
        "connected": true,
        "idle": false,
        "client_id": 123456,
        "device_name": "Pixel 9 Pro",
        "ip": "192.168.1.88",
        "battery_pct": 84,
        "rtt_ms": 2.6,
        "hz": 198.4,
        "jitter_ms": 0.4,
        "packet_loss_pct": 0.0,
        "lightbar": [59, 130, 246],
        "rumble": [0, 0],
        "state": {
          "lx": 128, "ly": 128, "rx": 128, "ry": 128,
          "l2": 0, "r2": 0,
          "dpad": 8,
          "buttons": 8,
          "special": 0,
          "gyro": [0, 0, 0],
          "accel": [0, 0, 8192],
          "touch": [
            {"active": false, "id": 0, "x": 0, "y": 0},
            {"active": false, "id": 0, "x": 0, "y": 0}
          ]
        }
      }
    ]
  }
  ```

## 4. Art Direction & Color Theory ("Tactile Industrial Handheld")
Inspired by Braun Atelier, Teenage Engineering hardware, and DualSense Edge industrial craft. NO generic purple gradients or AI-dark neon blobs.
- **Surfaces**:
  - Primary Chassis: Warm Obsidian `#111214`
  - Machined Surface: `#181A1E`
  - Elevated Module: Brushed Graphite `#202328` with 1px specular top edge `rgba(255,255,255,0.08)`
  - Recessed Well (stick bowls / touchpad): `#0B0C0E`
  - Hairline Divider / Engraving: `#2A2E36`
- **Typography**:
  - Technical geometric sans (`'Space Grotesk', 'Segoe UI Variable', 'Inter', system-ui, sans-serif`)
  - Hardware telemetry monospace (`'JetBrains Mono', 'Cascadia Code', 'Consolas', monospace`) with `tabular-nums`
  - Text hierarchy: Primary `#EAECEF`, Secondary `#949BA8`, Engraved label `#5B6270`
- **Color Theory**:
  - Primary Accent: **Signal Vermilion `#FF5722`** (Braun orange-vermilion — high-legibility industrial telemetry accent)
  - Latency / Health Semantics: Mint Phosphor `#2DD4BF` (<12ms), Amber Signal `#F59E0B` (12–28ms), Crimson Coral `#F43F5E` (>28ms)
  - PlayStation Keycap Glyphs (refined geometric strokes):
    - Triangle `#34D399` | Circle `#FB7185` | Cross `#60A5FA` | Square `#E879F9`
  - Default Player Lightbar LEDs:
    - P1 `#3B82F6` | P2 `#EF4444` | P3 `#10B981` | P4 `#EC4899`


## 5. Custom YAML Layout & Auto-Sync Contract (v1.1)

### Backward-Compatible `MSG_FEEDBACK` Byte 11 (`layout_rev`)
- Byte `11` of `MSG_FEEDBACK` (previously `reserved = 0`) is now `layout_rev: u8` (`1..255` monotonic revision, `0` = no custom layout pushed).
- Packet size remains **exact 20 bytes** (`<2sBBBBBBBBBBII`).
- Whenever the active layout changes, is saved in the PC Hub Designer, or its `.yaml` file is edited on disk, the PC increments `layout_rev` (wrapping `255 -> 1`) and sends `MSG_FEEDBACK` to connected phones.
- Upon seeing a new `layout_rev != lastSyncedRev` (including right on connect), the phone asynchronously performs `GET http://<pc_ip>:<http_port>/api/layouts/active?slot=<slot_index>` and live-swaps its controller layout, fixed orientation, and IMU profile without dropping UDP!

### YAML Layout Schema (`pc_host/layouts/<id>.yaml`)
```yaml
id: ds4_default
name: "DualShock 4 Classic"
orientation: landscape          # "landscape" | "portrait"
imu_profile: ds4_landscape      # "ds4_landscape" | "wii_portrait"
description: "Full DualShock 4 controls in ergonomic landscape"
controls:
  - id: dpad                    # unique control id within layout
    type: dpad                  # "dpad" | "stick" | "button" | "trigger" | "touchpad"
    binding: dpad               # dpad | left_stick | right_stick | touchpad | cross | circle | square | triangle | l1 | r1 | l2 | r2 | l3 | r3 | share | options | ps | touchpad_click
    label: "D-PAD"              # display text
    glyph: none                 # "none" | "cross" | "circle" | "square" | "triangle" | "home"
    x: 0.14                     # normalized center X (0.0..1.0 of safe usable width)
    y: 0.44                     # normalized center Y (0.0..1.0 of safe usable height)
    size: 0.24                  # for circle/dpad/stick: fraction of min(W,H); for rect/pill/trigger/touchpad: width fraction of W
    height: 0.24                # for rect/pill/trigger/touchpad: height fraction of H (ignored for circles)
    shape: cross                # "cross" | "circle" | "rect" | "pill"
    accent: default             # "default" | "vermilion" | "mint" | "emerald" | "coral" | "cobalt" | "orchid"
```
- Multiple controls may share the same `binding` (e.g. dual L/R `B` wings both bound to `r2`); their inputs OR together cleanly.

### Layout REST APIs (`:8080`)
- `GET /api/layouts` ->
  `{"active_id": "ds4_default", "rev": 1, "slot_overrides": {"0": "wii_dolphin"}, "layouts": [{"id", "name", "orientation", "imu_profile", "description", "builtin", "controls", "yaml"}]}`
- `GET /api/layouts/active` (optional `?slot=0`) ->
  `{"rev": 1, "layout": {"id", "name", "orientation", "imu_profile", "description", "controls": [...]}}`
- `GET /api/layouts/<id>/yaml` -> `text/yaml` download
- `POST /api/layouts` -> body `{"layout": {...}, "activate": true, "slot": null}` OR `{"yaml": "...", "id": "optional", "activate": true, "slot": null}` -> validates, writes `pc_host/layouts/<id>.yaml`, bumps `rev`, pushes `MSG_FEEDBACK`, returns `{"ok": true, "rev": N, "layout": {...}, "yaml": "..."}`
- `POST /api/layouts/<id>/activate` -> body `{"slot": null | 0..7}` (if `id == "__global__"` with `slot != null`, clears that slot's override) -> bumps `rev`, pushes `MSG_FEEDBACK`, returns `{"ok": true, "rev": N, "active_id": "...", "slot_overrides": {...}}`
- `DELETE /api/layouts/<id>` -> deletes custom layout (400 if builtin), returns `{"ok": true, "active_id": "...", "rev": N}`
- `/api/status` and `WS /ws` also include `"active_layout_id"`, `"active_layout_name"`, `"layout_rev"`, `"slot_layout_overrides"`.
