"""Disassemble windows around the measurement string-reference sites with pi32v2-isa."""
import sys
sys.path.insert(0, "C:/Users/thoma/OneDrive/Desktop/code/SmartHealthRing/jl_tools/pi32v2-isa")
from pi32v2isa import table, objdump  # noqa: E402

BASE = 0x01e00000
plain = open("jl_tools/flash_app_plain.bin", "rb").read()
t = table.load()
dec = objdump.decoder_for(t, mcpu="generic")

# (label, ref-site offset, string-ptr value) to show
sites = [
    ("SpO2  (No:%d Rv:%d SpO2:%d)", 0x21bb8, 0x01e34f84),
    ("PPG raw read (ppg G/IR)",     0x1031e, 0x01e34687),
    ("BP record (bp:%d/%d hr:%d)",  0xab32,  0x01e341c2),
]

for label, ref, ptr in sites:
    start = (ref - 0x30) & ~1
    end = ref + 0x40
    print(f"\n===== {label}  ref-site 0x{BASE+ref:08x} =====")
    off = start
    while off < end:
        r = dec.decode(plain, off)
        if r is None:
            print(f"  {BASE+off:08x}:  {plain[off]:02x} {plain[off+1]:02x}           (bad)")
            off += 2
            continue
        _, _, size, text = r
        raw = plain[off:off+size].hex(' ')
        mark = "  <-- loads string ptr" if (off <= ref < off+size) else ""
        print(f"  {BASE+off:08x}:  {raw:<18} {text}{mark}")
        off += size
