"""Attempt to decode flash.bin's application area.
The app area is enc_bytes(block, chip_key ^ (offset>>2)) per 32-byte block, and
chip_key is 16-bit. The first app record must be 'app_area_head' with a valid
CRC16 -> brute-force all 65536 keys using that as an oracle.
"""
import sys, struct, math
sys.path.insert(0, "C:/Users/thoma/OneDrive/Desktop/code/SmartHealthRing/jl_tools/hlyflash")
from hlyflash.enc import crc16, enc_bytes  # noqa: E402

FB = "C:/Users/thoma/OneDrive/Desktop/code/SmartHealthRing/jl_tools/extracted_2.32/flash.bin"
flash = open(FB, "rb").read()

def rec(raw):
    if len(raw) != 32 or crc16(raw[2:]) != int.from_bytes(raw[:2], "little"):
        return None
    _, cs, off, size, attr, resv, idx, name = struct.unpack("<HHIIBBH16s", raw)
    return dict(name=name.split(b"\0", 1)[0].decode("ascii", "replace"),
                offset=off, size=size, attr=attr, crc=cs, index=idx)

def entropy(b):
    if not b: return 0.0
    c = [0]*256
    for x in b: c[x] += 1
    n = len(b); e = 0.0
    for v in c:
        if v: p = v/n; e -= p*math.log2(p)
    return e

# header + boot table
header = enc_bytes(flash[:32], 0xFFFF)
hdr_ok = crc16(header[2:]) == int.from_bytes(header[:2], "little")
capacity = int.from_bytes(header[8:12], "little")
print(f"header_ok={hdr_ok} layout_byte={header[12]} capacity={capacity} filelen={len(flash)}")

boot = []
for a in range(32, min(4096, len(flash)), 32):
    e = rec(enc_bytes(flash[a:a+32], 0xFFFF))
    if e is None:
        print(f"  (boot record invalid at 0x{a:x})"); break
    boot.append(e)
    if e["index"]: break
print("boot files:")
for e in boot:
    print(f"   {e['name']:16} off=0x{e['offset']:x} size={e['size']} attr=0x{e['attr']:02x}")
staged = any(e["name"] == "app_dir_head2" for e in boot)
app_base = next((e["offset"] for e in boot if e["name"] == "app_dir_head"), None)
print(f"staged(app_dir_head2)={staged}  app_base={hex(app_base) if app_base else None}")

if app_base:
    appraw = flash[app_base:]
    print(f"app area raw: {len(appraw)} bytes, entropy={entropy(appraw[:65536]):.2f} bits/byte")
    first = flash[app_base:app_base+32]
    hits = []
    for k in range(0x10000):
        d = enc_bytes(first, k)              # offset 0 -> key = chip_key
        if crc16(d[2:]) == int.from_bytes(d[:2], "little"):
            e = rec(d)
            hits.append((k, e["name"]))
    real = [(k, n) for k, n in hits if n == "app_area_head"]
    print(f"keys passing first-record CRC: {len(hits)}; named 'app_area_head': {real}")
    if real:
        key = real[0][0]
        print(f"\n*** chip_key = 0x{key:04x} ***  decoding app area...")
        plain = bytearray()
        for off in range(0, len(appraw), 32):
            plain += enc_bytes(appraw[off:off+32], key ^ (off >> 2))
        out = "C:/Users/thoma/OneDrive/Desktop/code/SmartHealthRing/jl_tools/flash_app_plain.bin"
        open(out, "wb").write(plain)
        print(f"wrote {out} ({len(plain)} bytes), entropy={entropy(plain[:65536]):.2f}")
        # parse app file table
        print("app file table:")
        for a in range(0, min(len(plain), 1024), 32):
            e = rec(plain[a:a+32])
            if e is None: break
            print(f"   {e['name']:16} off=0x{e['offset']:x} size={e['size']} attr=0x{e['attr']:02x}")
            if a and e["index"]: break
        # look for the BE94 UUID + health strings in the decoded app
        import re
        be = bytes.fromhex("7333be46b7ae689e71722bd5")
        le = bytes.fromhex("d52b72719e68aeb746be3373")
        for nm, pat in [("UUID BE", be), ("UUID LE", le)]:
            hh = [hex(m.start()) for m in re.finditer(re.escape(pat), plain)]
            print(f"   {nm}: {hh[:8]}")
        kw = re.compile(rb"(?i)(ppg|spo2|heart|sensor|accel|i2c|iic|adc|afe|sleep|bpm|hx3|vc3|goodix|tyhx|max30)")
        ks = set(m.group().decode("latin1").lower() for m in kw.finditer(plain))
        print(f"   health/sensor keywords present: {sorted(ks)}")
