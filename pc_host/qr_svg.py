"""Crisp inline SVG QR code generator for PhonePad pairing and APK URLs.

Compatible with Python 3.7+.
"""

from typing import List
import qrcode


def generate_qr_svg(
    data: str,
    fg: str = "#111214",
    bg: str = "#FFFFFF",
    border: int = 2,
) -> str:
    """Generate a sharp, scalable inline SVG QR code for the given payload."""
    if not isinstance(data, str) or not data:
        raise ValueError("QR data must be a non-empty string")

    qr = qrcode.QRCode(
        version=None,
        error_correction=qrcode.constants.ERROR_CORRECT_M,
        box_size=1,
        border=max(1, int(border)),
    )
    qr.add_data(data)
    qr.make(fit=True)

    matrix = qr.get_matrix()
    size = len(matrix)

    # Combine horizontal runs of dark modules into compact SVG path subpaths
    path_parts = []  # type: List[str]
    for y, row in enumerate(matrix):
        x = 0
        while x < size:
            if row[x]:
                start_x = x
                while x < size and row[x]:
                    x += 1
                run_w = x - start_x
                path_parts.append("M{},{}h{}v1h-{}z".format(start_x, y, run_w, run_w))
            else:
                x += 1

    path_d = "".join(path_parts)
    return (
        '<svg xmlns="http://www.w3.org/2000/svg" '
        'viewBox="0 0 {size} {size}" '
        'role="img" aria-label="QR Code" '
        'shape-rendering="crispEdges">'
        '<rect width="{size}" height="{size}" fill="{bg}"/>'
        '<path d="{path_d}" fill="{fg}"/>'
        "</svg>"
    ).format(size=size, bg=bg, path_d=path_d, fg=fg)
