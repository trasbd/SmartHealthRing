"""Search each OTA inner image for the measurement frame headers seen on the wire.
Specific multi-byte headers are far less noisy than the 2-byte IDs.
Usage: python search_frames.py
"""
import re

JL = "C:/Users/thoma/OneDrive/Desktop/code/SmartHealthRing/jl_tools"
ota = open(f"{JL}/extracted_2.32/ota.bin", "rb").read()
images = [
    ("ble_ota.bin", 0xa0, 0xbf54),
    ("edr_ota2.bin", 0xbff4, 0x9abc),
    ("ble_app_ota.bin", 0x15ab0, 0x10958),
    ("uart_user.bin", 0x26408, 0x4090),
    ("usb_hid_ota.bin", 0x2a498, 0x6514),
]
patterns = {
    "HR hdr   06 01 07 00": "06010700",
    "SpO2 hdr 06 02 07 00": "06020700",
    "BP hdr   06 03 14 00": "06031400",
    "startcmd 03 2F 08 00": "032f0800",
    "startrsp 03 2F 07 00": "032f0700",
    "liveres  04 0E 08 00": "040e0800",
}
for name, off, size in images:
    body = ota[off + 0x20:off + size]
    print(f"\n===== {name}  body {len(body)} bytes =====")
    any_hit = False
    for pname, hexpat in patterns.items():
        pat = bytes.fromhex(hexpat)
        hits = [m.start() for m in re.finditer(re.escape(pat), body)]
        if hits:
            any_hit = True
            print(f"  {pname:22} x{len(hits):<3} @ {[hex(h) for h in hits[:12]]}")
    if not any_hit:
        print("  (no measurement frame headers found)")
