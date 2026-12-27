"""Find code sites that reference the measurement debug strings, by searching the
decoded app for the absolute pointer (base + string_offset) as 4-byte LE.
Also auto-detects the load base by testing candidates.
"""
import re
plain = open("jl_tools/flash_app_plain.bin", "rb").read()

# (label, offset-in-plain) of distinctive measurement strings
targets = {
    "HX3605":        0x3372b,
    "PPG not found": 0x33672,
    "lib-open algo": 0x33732,
    "ppg G/IR":      0x34687,
    "ppg R":         0x346a3,
    "No Rv SpO2":    0x34f84,
    "bp:/hr":        0x341c2,
    "spo2 algo":     0x34ef1,
    "hr algo":       0x34977,
    "PPG process":   0x336fc,
}

def find_ptr(p):
    le = p.to_bytes(4, "little")
    return [m.start() for m in re.finditer(re.escape(le), plain)]

print("== base detection: how many target strings are pointed at, per candidate base ==")
best = None
for base in (0x01e00000, 0x01e00120, 0x01e00100, 0x00000000, 0x02100000, 0x01e10000):
    hit_strings = sum(1 for off in targets.values() if find_ptr(base + off))
    print(f"  base=0x{base:08x}: {hit_strings}/{len(targets)} strings referenced")
    if best is None or hit_strings > best[1]:
        best = (base, hit_strings)

base = best[0]
print(f"\n== using base=0x{base:08x} -> reference sites ==")
for label, off in targets.items():
    sites = find_ptr(base + off)
    print(f"  {label:16} str@0x{off:x} ptr=0x{base+off:08x}  ref-sites: "
          + (", ".join(f"0x{s:x}" for s in sites[:8]) if sites else "(none)"))
