"""PhonePad PC Host entry point.

Runs the high-priority UDP gamepad/discovery server alongside the Tornado
HTTP/WebSocket dashboard on Windows. Falls back gracefully to mock DS4 mode
when the ViGEmBus kernel driver is not installed.

Compatible with Python 3.7+.
"""

import argparse
import logging
import os
import signal
import socket
import sys
import threading
import webbrowser
from typing import List, Optional

import tornado.ioloop

# Support both `python -m pc_host.main` and `python pc_host/main.py`
if not __package__:
    _PARENT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
    if _PARENT not in sys.path:
        sys.path.insert(0, _PARENT)
    from pc_host.dashboard_server import DashboardContext, DashboardServer, discover_local_ips
    from pc_host.layout_store import LayoutStore
    from pc_host.protocol import (
        DEFAULT_DISCOVERY_PORT,
        DEFAULT_HTTP_PORT,
        DEFAULT_UDP_PORT,
        clamp_int,
    )
    from pc_host.slot_manager import SlotManager
    from pc_host.udp_server import GamepadUDPServer
    from pc_host.vigem_ds4 import (
        BaseDS4Manager,
        MockDS4Manager,
        ViGEmDS4Manager,
        ViGEmNotAvailableError,
    )
else:
    from .dashboard_server import DashboardContext, DashboardServer, discover_local_ips
    from .layout_store import LayoutStore
    from .protocol import (
        DEFAULT_DISCOVERY_PORT,
        DEFAULT_HTTP_PORT,
        DEFAULT_UDP_PORT,
        clamp_int,
    )
    from .slot_manager import SlotManager
    from .udp_server import GamepadUDPServer
    from .vigem_ds4 import (
        BaseDS4Manager,
        MockDS4Manager,
        ViGEmDS4Manager,
        ViGEmNotAvailableError,
    )


def parse_args(argv: Optional[List[str]] = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="PhonePad low-latency multi-phone Virtual DualShock 4 PC Host"
    )
    parser.add_argument(
        "--port",
        type=int,
        default=DEFAULT_UDP_PORT,
        help="Gamepad UDP listen port (default: {})".format(DEFAULT_UDP_PORT),
    )
    parser.add_argument(
        "--discovery-port",
        type=int,
        default=DEFAULT_DISCOVERY_PORT,
        help="LAN broadcast discovery UDP port (default: {})".format(DEFAULT_DISCOVERY_PORT),
    )
    parser.add_argument(
        "--http-port",
        type=int,
        default=DEFAULT_HTTP_PORT,
        help="Dashboard HTTP/WebSocket port (default: {})".format(DEFAULT_HTTP_PORT),
    )
    parser.add_argument(
        "--slots",
        type=int,
        default=4,
        help="Maximum concurrent virtual DS4 controllers, 1..8 (default: 4)",
    )
    parser.add_argument(
        "--mock",
        action="store_true",
        help="Run in mock DS4 mode without connecting to ViGEmBus",
    )
    parser.add_argument(
        "--no-browser",
        action="store_true",
        help="Do not automatically open the dashboard in the default browser",
    )
    parser.add_argument(
        "--log-level",
        default="INFO",
        choices=["DEBUG", "INFO", "WARNING", "ERROR"],
        help="Logging verbosity (default: INFO)",
    )
    return parser.parse_args(argv)


def main(argv: Optional[List[str]] = None) -> int:
    args = parse_args(argv)
    logging.basicConfig(
        level=getattr(logging, args.log_level),
        format="%(asctime)s [%(levelname)s] %(name)s: %(message)s",
        datefmt="%H:%M:%S",
    )
    logger = logging.getLogger("phonepad.main")

    max_slots = clamp_int(args.slots, 1, 8)
    host_name = socket.gethostname()

    # Initialize ViGEmBus or fall back gracefully to MockDS4Manager
    vigem_ready = False
    vigem_mode = "mock"
    vigem_error = None  # type: Optional[str]
    controller_manager = None  # type: Optional[BaseDS4Manager]

    if args.mock:
        controller_manager = MockDS4Manager()
        vigem_ready = False
        vigem_mode = "mock"
        vigem_error = "Running in mock mode (--mock enabled)."
        logger.warning("Mock DS4 mode active (--mock). Virtual controllers are simulated in memory.")
    else:
        try:
            controller_manager = ViGEmDS4Manager()
            vigem_ready = True
            vigem_mode = "vigem"
            vigem_error = None
        except ViGEmNotAvailableError as exc:
            controller_manager = MockDS4Manager()
            vigem_ready = False
            vigem_mode = "mock"
            vigem_error = str(exc)
            logger.warning("=" * 72)
            logger.warning("ViGEmBus unavailable: %s", vigem_error)
            logger.warning("Falling back to MOCK DS4 mode so the dashboard and UDP server still run.")
            logger.warning("To enable real DualShock 4 emulation, run: scripts\\setup_windows.ps1")
            logger.warning("=" * 72)

    slot_manager = SlotManager(
        controller_manager=controller_manager,
        max_slots=max_slots,
    )

    layouts_dir = os.path.join(os.path.dirname(os.path.abspath(__file__)), "layouts")
    layout_store = LayoutStore(
        layouts_dir=layouts_dir,
        on_change=slot_manager.push_layout_update,
    )
    slot_manager.set_layout_rev_provider(layout_store.get_rev)

    udp_server = GamepadUDPServer(
        slot_manager=slot_manager,
        host="0.0.0.0",
        udp_port=args.port,
        discovery_port=args.discovery_port,
        http_port=args.http_port,
        host_name=host_name,
    )

    ctx = DashboardContext(
        slot_manager=slot_manager,
        host_name=host_name,
        udp_port=args.port,
        discovery_port=args.discovery_port,
        http_port=args.http_port,
        vigem_ready=vigem_ready,
        vigem_mode=vigem_mode,
        vigem_error=vigem_error,
        layout_store=layout_store,
    )
    dashboard = DashboardServer(ctx=ctx, host="0.0.0.0", port=args.http_port)

    udp_server.start()
    ctx.udp_port = udp_server.udp_port
    ctx.discovery_port = udp_server.discovery_port

    dashboard.start()
    udp_server.http_port = dashboard.port
    ctx.http_port = dashboard.port

    _ips, selected_ip = discover_local_ips()
    dashboard_url = "http://127.0.0.1:{}/".format(dashboard.port)
    lan_url = "http://{}:{}/".format(selected_ip, dashboard.port)
    pair_uri = "phonepad://{}:{}".format(selected_ip, udp_server.udp_port)

    print("")
    print("  PhonePad DS4 PC Host")
    print("  ----------------------------------------------------")
    print("  Host Name     : {}".format(host_name))
    print("  ViGEm Mode    : {} ({})".format(vigem_mode.upper(), "READY" if vigem_ready else "MOCK FALLBACK"))
    print("  Max Slots     : {}".format(max_slots))
    print("  Gamepad UDP   : {}:{}".format(selected_ip, udp_server.udp_port))
    print("  Discovery UDP : :{}".format(udp_server.discovery_port))
    print("  Dashboard URL : {}  (LAN: {})".format(dashboard_url, lan_url))
    print("  Active Layout : {} (rev {})".format(layout_store.active_id, layout_store.rev))
    print("  Layouts Dir   : {}".format(layouts_dir))
    print("  Pairing URI   : {}".format(pair_uri))
    print("  ----------------------------------------------------")
    print("  Press Ctrl+C to stop cleanly.")
    print("")

    if not args.no_browser:
        def _open_browser() -> None:
            try:
                webbrowser.open(dashboard_url)
            except Exception:
                pass

        timer = threading.Timer(0.4, _open_browser)
        timer.daemon = True
        timer.start()

    ioloop = tornado.ioloop.IOLoop.current()
    stop_requested = {"flag": False}

    def _request_shutdown(*_sig_args) -> None:
        if not stop_requested["flag"]:
            stop_requested["flag"] = True
            ioloop.add_callback_from_signal(ioloop.stop)

    signal.signal(signal.SIGINT, _request_shutdown)
    if hasattr(signal, "SIGTERM"):
        signal.signal(signal.SIGTERM, _request_shutdown)

    # Periodic wakeup ensures Windows Python 3.7 catches Ctrl+C promptly
    sig_wakeup = tornado.ioloop.PeriodicCallback(lambda: None, 250)
    sig_wakeup.start()

    try:
        ioloop.start()
    except KeyboardInterrupt:
        pass
    finally:
        logger.info("Shutting down PhonePad PC Host...")
        sig_wakeup.stop()
        dashboard.stop()
        udp_server.stop()
        slot_manager.close_all()
        if controller_manager is not None:
            controller_manager.close()
        logger.info("Shutdown complete.")

    return 0


if __name__ == "__main__":
    sys.exit(main())
