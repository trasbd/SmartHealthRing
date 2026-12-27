"""Find the crc16_ycbt routine by its shift fingerprint (<<12 and <<5 close together,
with >>4 and a byte-swap nearby) across all OTA inner images, then print the region.
Usage: python crc_hunt.py
"""
import sys, re
sys.path.insert(0, "C:/Users/thoma/OneDrive/Desktop/code/SmartHealthRing/jl_tools/pi32v2-isa")
from pi32v2isa import table, objdump  # noqa: E402

JL = "C:/Users/thoma/OneDrive/Desktop/code/SmartHealthRing/jl_tools"
ota = open(f"{JL}/extracted_2.32/ota.bin", "rb").read()
images = [
    ("ble_ota.bin", 0xa0, 0xbf54),
    ("edr_ota2.bin", 0xbff4, 0x9abc),
    ("ble_app_ota.bin", 0x15ab0, 0x10958),
    ("uart_user.bin", 0x26408, 0x4090),
    ("usb_hid_ota.bin", 0x2a498, 0x6514),
]
t = table.load()
dec = objdump.decoder_for(t, mcpu="generic")


def shift_amt(text):
    """return set of (op, amount) shift operations found in the instruction text"""
    out = set()
    for op, amt in re.findall(r"(<<|>>)\s*(\d+)", text or ""):
        out.add((op, int(amt)))
    return out


def decode_all(body):
    insns, off = [], 0
    while off < len(body):
        r = dec.decode(body, off)
        if r is None:
            off += 2
            continue
        _, _, size, text = r
        insns.append((off, size, text, shift_amt(text)))
        off += size
    return insns


WIN = 14  # instructions within which <<12 and <<5 must co-occur
for name, off, size in images:
    body = ota[off + 0x20:off + size]
    insns = decode_all(body)
    sh = lambda amt: [i for i, (o, s, tx, ss) in enumerate(insns)
                      if any(a == amt for _, a in ss)]
    i12, i5, i4 = sh(12), sh(5), sh(4)
    print(f"\n===== {name}: shifts <<|>> 12:{len(i12)} 5:{len(i5)} 4:{len(i4)} =====")
    reported = 0
    for i in i12:
        near5 = [j for j in i5 if abs(j - i) <= WIN]
        if not near5:
            continue
        lo = max(0, i - 6)
        hi = min(len(insns), max(near5) + 6)
        has4 = any(lo <= j <= hi for j in i4)
        print(f"  -- candidate around insn #{i} (<<12 @0x{insns[i][0]:x}), "
              f">>4 nearby: {has4}")
        for k in range(lo, hi):
            o, s, tx, _ = insns[k]
            mark = ">>" if k == i else ("5 " if k in near5 else "  ")
            print(f"     {mark} {o:6x}:  {body[o:o+s].hex(' '):<18} {tx}")
        print()
        reported += 1
        if reported >= 4:
            break
    if reported == 0:
        print("  (no <<12-near-<<5 region)")
