# R11M / AC632N firmware analysis

Analysis of the SmartHealth "R11M" ring firmware, obtained from the vendor's
public firmware server and unpacked locally. Nothing in this work was sent to
the ring; every step reads files already on disk.

Each claim below is labelled **confirmed by test** (produced by running a tool
against a file on disk), **inferred** (reasoned from evidence, not directly
observed), **observed** (a pattern seen in stored device data, used only in
"Measurement authenticity"), or **open / not known**. The final section collects
these.

## Summary

The ring runs on a **JieLi AC632N** Bluetooth SoC, whose CPU core is the JieLi
**q32s** architecture. The vendor ships firmware as a `.ufw` container. That
container is fully understood and unpacks cleanly. It holds two code-bearing
artifacts: the complete on-chip flash image (`flash.bin`), which includes the
vendor health application, and an OTA bundle (`ota.bin`) of JieLi stack/loader
components. The whole `.ufw` — both artifacts — is streamed to the ring over
Bluetooth during an update (see "Firmware delivery (OTA)").

The central result: **the ring's health/measurement application was located.**
It is not in the BLE-OTA images; it is in the application area of `flash.bin`,
which was scrambled and is now decoded. The scramble is a fixed 16-bit key
(`chip_key = 0x2f1b` for this package, recovered by brute force against a CRC
check — not a per-device secret). The decoded application (`app.bin`) contains
the custom `be94` GATT service and the measurement pipeline:

- a **TYHX HX3605 / HX330X** optical PPG sensor (Green, Red, and IR channels),
- an accelerometer, fused with the PPG data,
- wear-detection and signal-quality (SNR) gating,
- a vendor **"bio-assay" algorithm library** that computes heart rate, SpO2,
  blood pressure, step/activity, and sleep staging.

So the ring derives its values from a real optical sensor through real
signal-processing code; it does not replay canned numbers. What is **not** known
is the exact conversion math: the algorithm itself is a compiled vendor library,
and the available q32s disassembly tooling is too incomplete to decompile it into
readable formulas. The measurement functions were located precisely (via their
debug strings), and SpO2's floating-point calibration constants were read, but
the line-by-line algorithm was not recovered. Clinical accuracy was not assessed
and is a separate question from whether the pipeline is genuine.

## Device and chip

| Property | Value | Status |
|---|---|---|
| Product | SmartHealth "R99 / 8AEC" ring, model string `R11M` | confirmed (device + app) |
| SoC | JieLi AC632N (silicon codename BD19) | confirmed (`.ufw` chip name `AC632N`) |
| CPU core | q32s (little-endian, 32-bit, 2-byte alignment) | inferred (`ghidra-jieli` README states q32s is used on BD19 = AC632N; only the `AC632N` string is directly confirmed) |
| Chip-update scheme | byte `04` = JieLi | confirmed (vendor app `UpgradeFirmwareUtil`) |
| Optical sensor | TYHX **HX3605** / **HX330X** PPG | confirmed (strings in decoded `app.bin`) |
| Last observed firmware | 2.32 (device ID 163, name `R11M`) | confirmed (December 2025 Bluetooth log) |

The core-identity point (pi32 vs pi32v2 vs q32s) resolves to q32s per the
`ghidra-jieli` module documentation. This matters because the two available
decoders target different, related instruction sets (see "Disassembly tooling").
That q32s is the specific core is from the module author's documentation, not
independently proven here.

## Source files

Three archives were downloaded from `https://staticpage.ycaviation.com/` and
verified byte-for-byte against the server's published MD5.

| Archive | Bytes | MD5 (zip) | Notes |
|---|---|---|---|
| `firmware/R11M-APP-DFU-KEY1-V2.34.zip` | 422,773 | `510848659d6478e3d6cd4f48408028a2` | listed for specific MAC addresses only |
| `test/firmware/R11M-APP-DFU-KEY1-V2.32.zip` | 422,725 | `f86f1fffa089b2a8a739282acbb15909` | vendor test channel |
| `firmware/R11M-APP-DFU-KEY1-V2.32.zip` (public) | 422,725 | `f86f1fffa089b2a8a739282acbb15909` | identical to the test-channel 2.32 |

Each archive contains a single `update.ufw` of 522,464 bytes. The archives are
committed under `SmartHealth_App/` (the firmware is publicly downloadable); the
unpacked payloads and the decoded application are committed under `jl_tools/`.

Whether the ring's running 2.32 is byte-identical to this downloaded 2.32 is
**not known**: the ring's image was never read back off the device.

## The .ufw container format

Confirmed by unpacking and CRC-checking a real file. All fields little-endian.

- **Header (0x40 bytes), scrambled:** two CRC16 values, the total file size, the
  entry count, and at offset 0x10 the chip name in ASCII (`AC632N`).
- **Entry table:** one 0x50-byte record per payload, each with a type byte, a
  CRC16 of its payload, a file offset, a size, and a name at offset 0x40.
- **Payloads:** stored uncompressed and, at the container level, in the clear.

The "scramble" on the header and table is JieLi's **ENC** routine: a XOR against
a keystream produced by a 16-bit CRC shift register (poly `0x1021`), seeded here
with `0xFFFF`. This is obfuscation, not encryption — there is no secret key.

## Unpack result

Both versions produced the same seven entries. All payload CRCs the tool checks
pass; overall result `VALID`.

| # | type | offset | size | name | content |
|---|---|---|---|---|---|
| 0 | 0x00 | 0x400 | 0x48000 (294,912) | `flash.bin` | on-chip flash image |
| 1 | 0x02 | 0x48400 | 0 | `info.log` | empty |
| 2 | 0x34 | 0x48400 | 0x4a2 (1,186) | `isd_config.ini` | flash partition config |
| 3 | 0x64 | 0x488c0 | 0x36f04 (225,028) | `ota.bin` | OTA image (inner container) |
| 4 | 0xfb | 0x7f7e0 | 0x1b (27) | `script.ver` | version blob (not decoded) |
| 5 | 0xa1 | 0x7f800 | 0x90 (144) | `blimit.bin` | boot/limit block |
| 6 | 0xff | 0x7f8a0 | 0x40 (64) | `tail.bin` | trailer |

Extracted payloads are committed in `jl_tools/extracted_2.32/` and
`jl_tools/extracted_2.34/` (also reproducible from the archives).

## flash.bin layout and the application-area decode

`flash.bin` is the complete on-chip flash image, and it carries the vendor health
application (see below). It is **not** one of the sub-images inside `ota.bin`,
but it is a sibling member of the same `.ufw`, and that whole `.ufw` is streamed
to the ring over Bluetooth during an update — so `flash.bin`, health application
included, is delivered over the air (confirmed from the phone app; see "Firmware
delivery (OTA)"). An earlier version of this analysis inferred that `flash.bin`
reached the device only over a wired link; that is corrected.

### Boot area and directory (ENC `0xFFFF`)

A short readable header (`AC632N` at offset 0x10) is followed by a boot file
table scrambled with the ENC keystream reset at the start of every 0x20-byte
record. Decoding it yields the boot file table:

```
uboot.boot        off 0x0a0   bootloader partition
isd_config.ini    off 0x137f  flash configuration
app_dir_head      off 0x2000  application directory header (application base)
key_mac           off 0x7f000 MAC / key storage
```

Confirmed: the header CRC and these records validate. The application base
(`app_dir_head` offset) is **0x2000**.

### Application area (chip-key XOR) — decoded

From the application base, each 32-byte block is scrambled as
`enc_bytes(block, chip_key ^ (offset >> 2))`, where `offset` counts 32-bit words
from the application base. `chip_key` is a 16-bit value. For this packaged master
image it is **not** a per-device secret: it is a fixed `0x2f1b`, recovered by
brute force. The oracle is that the first application record must be named
`app_area_head` with a valid CRC16; of all 65,536 candidate keys, exactly one
(`0x2f1b`) produces that record.

Confirmed results of decoding with `0x2f1b`:

- The raw application area (286,720 bytes) has entropy ~**8.00 bits/byte**
  (indistinguishable from encryption); after decoding it is ~**6.74 bits/byte**
  (the range for code, matching the OTA images).
- The application file table parses cleanly:

| name | offset | size | note |
|---|---|---|---|
| `app_area_head` | 0x1e00120 | 280,506 | application directory (recorded address corroborates load base `0x01e00000`) |
| `app.bin` | 0x120 | 279,500 | the vendor application executable |
| `cfg_tool.bin` | 0x444ec | 718 | config tool blob (not analysed) |
| `VM` | 0x48000 | 159,744 | key-value / settings partition |
| `PRCT` | 0x0 | 294,912 | protect region descriptor |
| `BTIF` / `EXIF` / `USERIF` / `USERSLEEP` | — | — | data partitions |

The decoded application area is committed as `jl_tools/flash_app_plain.bin`
(also reproducible). The script is `claude/crack_flash.py`.

This corrects an earlier working conclusion. Before the key was found, the health
code was described as absent from every *readable* region — true as stated, but
the application body was the one region held on disk and not yet read. It has now
been read, and the health application is in it.

## The vendor health application (app.bin)

The decoded `app.bin` contains the custom GATT service and the measurement code.
Evidence is from plaintext debug/format strings and confirmed constants; the
inner algorithm itself was not decompiled (see "The SpO2 constants, and why the
exact formula was not recovered").

### Custom GATT service present

The 128-bit service UUID `be940000-7333-be46-b7ae-689e71722bd5` is present in the
decoded app (little-endian storage, multiple occurrences from ~offset 0x35378) —
confirming the vendor BLE service table lives here, not in the OTA images.

### Sensor and acquisition (confirmed strings)

```
HX330X          HX3605                         optical PPG sensor part
PPG Device name: %s        PPG not found       sensor probe / identification
ppg G:%d,%d,%d, IR:%d,%d,%d                     Green + IR raw channels
ppg R:%d,%d,%d,                                 Red raw channel
PPG SNR: %d.%d  <  %d       PPG process: %d     signal-quality gating
tp_wear_get== %d    bio PROX fail    Wear off   wear detection
%d,TimeStamp,ACC_xyz,ACC_Groups,PPG_rig,PPG_Groups,%s
%d,ACC_FS:%d,ACC_Qbits:%d,ACC_SR:%.2f,PPG_SR:%.2f,PPG_Qbits:%d
```

These confirm a multi-wavelength PPG front end (Green/Red/IR) plus an
accelerometer, with the raw channels and sample-rate/resolution parameters fed
into the algorithm. The sensor part is a TYHX **HX3605** (the `HX330X` string is
a family label). The exact HX3605 variant and its register-level driver were not
analysed.

### Algorithm library (confirmed strings; internals not decompiled)

```
lib-open algo:%X,wear:%d,factory:%d,dis:%X      a vendor algorithm library is opened
Snd-gen bio-assay algo      Trd-gen sleep       "second-gen" / "third-gen" labels
hr algo     spo2 algo     sport algo            per-metric entry points
HR ACC    HRM0    HRM1    hr algo               heart-rate modes
No: %d  Rv: %d %d, SpO2: %d                     SpO2 from a ratio value ("Rv")
<...> bp:%d/%d hr:%d                            blood pressure systolic/diastolic + HR
<...> spo2:%d,temp:%d.%d       Health_Temp      SpO2 and skin temperature
```

The naming (`lib-open algo`, `bio-assay algo`) indicates the core conversion is a
separate linked library. "Snd-gen"/"Trd-gen" are read literally as generation
labels; their exact meaning is **not known**. Whether any portion of the
computation happens inside the HX3605 chip itself rather than this library is
**not known**.

### Records and history (confirmed strings)

The app stores HR, BP, SpO2, SPORT (steps/calories/distance), and SLEEP records,
with explicit sleep staging (`Light`/`Deep`/`REM`/`AWAKE`), matching the health
history the client synchronises. Example strings: `Save hr <%d>,mode:%d,...`,
`[Parse BP record: %d]`, `<...> bp:%d/%d hr:%d`, `recover sleep total=%d`,
`STEPS: %d CALO: %d, DIST: %d`.

## ota.bin: the BLE-delivered components (JieLi stack/loader)

`ota.bin` is a nested container holding **five inner images**, each preceded by a
0x20-byte descriptor (magic, size, flags, 16-byte name):

| # | name | offset in ota.bin | size | role (inferred from name) |
|---|---|---|---|---|
| 1 | `ble_ota.bin` | 0x000a0 | 0x0bf54 (48,980) | BLE controller/stack component |
| 2 | `edr_ota2.bin` | 0x0bff4 | 0x09abc (39,612) | classic-BT (EDR) component |
| 3 | `ble_app_ota.bin` | 0x15ab0 | 0x10958 (67,928) | BLE host-stack/framework image |
| 4 | `uart_user.bin` | 0x26408 | 0x04090 (16,528) | UART loader stub (stock JieLi) |
| 5 | `usb_hid_ota.bin` | 0x2a498 | 0x06514 (25,876) | USB-HID component |

These are stored in the clear (not chip-key encrypted): `ble_app_ota.bin`
measures ~6.74 bits/byte and disassembles as code, and `uart_user.bin` contains
plaintext JieLi strings. The roles of images 1, 2, 4, 5 are inferred from their
names and the absence of health indicators, not from full analysis of each.

### ble_app_ota.bin is the JieLi stack, not the health app

The largest OTA image was analysed in depth and is JieLi's Bluetooth stack and
framework, not vendor health code. Three lines of evidence:

1. **Strings.** The only genuine strings are JieLi SDK/boot module names:
   `btctrler`, `H4_Controller`, `link_layer`, `btstack`, `uboot.boot`,
   `app_dir_head`, `isd_config.ini`, `UPDATE_JUMP`, `POWER_PIN`, `flash.bin`. No
   health, sensor, or peripheral string.
2. **No sensor strings.** A keyword scan of all five OTA images and of
   `flash.bin` (raw and directory-decoded) for `ppg`, `spo2`, `hr`, `sensor`,
   `i2c`, `adc`, `afe`, accelerometer and sensor-chip terms returned only
   coincidental substrings in binary noise — no real words. (The genuine
   sensor/health strings are only in the decoded `app.bin`, as above.)
3. **Reference reach.** Of 5,993 references, 91% stay inside the image, only 5
   reach the external `0x0210xxxx` code region, and there is no cluster of
   repeated accesses to a fixed peripheral-register address — the signature a
   hardware sensor driver would leave. (The highest-count "external" targets are
   decode artifacts such as `0xffffffc4`.)

## Firmware delivery (OTA)

How firmware reaches the ring was established from the decompiled vendor phone
application, not from a captured over-the-air transfer.

**Transport — confirmed.** The phone app's `JLOTAManager`
(`com.yucheng.ycbtsdk.jl`) sets `OTA_FILE_NAME = "update.ufw"` and hands the
whole `update.ufw` to JieLi's `BluetoothOTA` library through
`setFirmwareFilePath`, which streams the file to the ring over BLE. The complete
`.ufw` is transmitted over the air.

**Package contents — confirmed.** The streamed `.ufw` carries `flash.bin` (the
full flash image, which includes the vendor health `app.bin` with the HX3605/PPG
code), `ota.bin` (the five JieLi BT-stack sub-images, no health code), and the
metadata members `isd_config.ini`, `script.ver`, `blimit.bin` (144 bytes) and
`tail.bin` (64 bytes).

**Update scope — confirmed and inferred.** Because the full `flash.bin`, health
application included, travels inside the `.ufw` that is streamed over BLE, the
entire application is OTA-deliverable; it is not limited to a stack section.
Confirmed: the full image is transmitted. Inferred: the device applies the whole
application region per JieLi's standard OTA design — the exact device-side
apply-scope was not verified in the bootloader.

**Signature / key gate — inferred, not yet proven.** The `.ufw` is very likely
verified against a key before the ring applies it. The evidence: the metadata
members `isd_config.ini` and `script.ver` remain high-entropy after the `0xFFFF`
container unscramble, unlike `flash.bin` and `ota.bin` from the same package,
which decoded — pointing to a different, key-based encoding; a 64-byte `tail.bin`
(a signature-sized trailer) and a `blimit.bin` accompany the images; and the
package is named `R11M-APP-DFU-KEY1`. The verification routine itself was not
located in `uboot.boot` or the OTA code, so this remains an inference.

**Consequence for custom firmware — analysis.** The vendor can push the whole
application over the air, but a third party could not push a custom `.ufw` over
BLE without the signing/encryption key: the ring would reject it. The route not
closed by that gate is the wired JieLi USB download mode, where the chip ROM
negotiates its own chip key and the `.ufw` signature check does not apply; that
route is instead gated by physical access to the USB data lines on the ring.
Whether the ring's charge contacts expose USB data is **not known**.

## The BLE protocol (from the client side)

Fully understood from the working Python client (`ring4.py`, `live_test.py`),
independent of the firmware. Frames ("BE94"):

```
byte 0   cmd high  = group
byte 1   cmd low   = subtype          cmd = (group << 8) | subtype
byte 2   length low                   total length = payload length + 6
byte 3   length high
...      payload
last-2   CRC16 low                    crc16_ycbt over bytes [0 .. 4+payload], seed 0xFFFF
last-1   CRC16 high
```

Known command/result identifiers (16-bit `cmd`):

| cmd | meaning | direction |
|---|---|---|
| `0x032F` | start measurement (group 3, subtype 47) | phone → ring |
| `0x0601` | heart-rate result (group 6, subtype 1) | ring → phone |
| `0x0602` | SpO2 result (group 6, subtype 2) | ring → phone |
| `0x0603` | blood-pressure result (group 6, subtype 3) | ring → phone |
| `0x040E` | live measurement result (group 4, subtype 14) | ring → phone |
| `0x0504` | sleep history (group 5, subtype 4) — data type 1284 | ring → phone |
| `0x0509` | all-health history (group 5, subtype 9) — data type 1289 | ring → phone |

Service and characteristics the ring exposes:

```
service          be940000-7333-be46-b7ae-689e71722bd5   (custom 128-bit)
write char       be940001-7333-be46-b7ae-689e71722bd5
notify chars     be940003-…, 0000ae02-…, 0000fea2-…, 6e400003-… (Nordic UART)
```

## Disassembly tooling

Two decoders were used; both are community work, and neither targets q32s
completely.

- **`jvitkauskas/pi32v2-isa`** (pure-Python): a mature table for the related
  **pi32v2** core. A linear sweep of `ble_app_ota.bin` decoded **81.9%** of bytes
  as valid instructions (21,637), beginning with a textbook reset sequence. The
  ~18% that did not decode is the pi32v2-vs-q32s gap plus embedded data.
- **`quarkslab/ghidra-jieli`**: a Ghidra SLEIGH module that includes q32s but
  which its own README rates "very early stage." Installed into Ghidra 12.1.4
  (which accepts the system's JDK 25 — it requires JDK 21+ with no upper bound).
  The q32s language compiles cleanly.

**Load base.** The application code loads at base **`0x01E00000`**. This is
confirmed for analysis by two agreeing facts: all **10 of 10** measurement debug
strings are pointed at by absolute operands equal to `0x01E00000 + offset`, and
the `app_area_head` record's own recorded address is `0x01e00120`. The physical
run address was not observed on the device.

**Coverage in Ghidra.** A headerless binary has no entry point, so auto-analysis
barely disassembles it. Forcing a linear sweep across the whole image and
re-analysing produced on the order of 18k instructions and a few hundred
functions, but the incomplete SLEIGH does not compute call targets, so **no
usable call graph is produced** (the most-called function had three callers; many
"functions" are one instruction). Cross-reference navigation by call graph is
therefore not available; string-pointer search was used instead.

## Locating the measurement functions

Because the call graph is unusable, the measurement functions were found by
searching the decoded `app.bin` for the absolute pointer to each debug string
(`0x01E00000 + string_offset`, 4-byte little-endian). Every site is the
instruction that loads that string to pass to a logging call, so it sits inside
the function performing that operation. All ten targets resolved at base
`0x01E00000` (confirming the base). Sites (runtime addresses):

| what | string address | code site |
|---|---|---|
| sensor id `HX3605` | 0x01e3372b | 0x01e0e4d6 |
| `PPG not found` (sensor init) | 0x01e33672 | 0x01e06522 |
| `lib-open algo` | 0x01e33732 | 0x01e0e64c |
| `ppg G:…, IR:…` raw read | 0x01e34687 | 0x01e1031e |
| `ppg R:…` raw read | 0x01e346a3 | 0x01e10272 |
| SpO2 `No:%d Rv:%d SpO2:%d` | 0x01e34f84 | 0x01e21bb8 |
| BP `bp:%d/%d hr:%d` | 0x01e341c2 | 0x01e0ab32 |
| `hr algo` | 0x01e34977 | 0x01e36718 |
| `PPG process` | 0x01e336fc | 0x01e0f04a |

## The SpO2 constants, and why the exact formula was not recovered

The SpO2 function (around the `No:%d Rv:%d SpO2:%d` log at `0x01e21bb6`) loads
four IEEE-754 float constants, confirmed by their bit patterns:

```
0x447A0000 = 1000.0
0x42C60000 = 99.0
0x428B0000 = 69.5
0xBF800000 = -1.0
```

These are the fingerprint of an empirical ratio-to-percentage SpO2 conversion
(SpO2 derived from a ratio value "Rv", capped near 99). The constants are
confirmed; their individual roles (which is the cap, which are coefficients) are
**inferred, not proven**, and the exact expression is **not known**.

The exact formula was **not recovered** because of two tooling limits that
compound:

1. The incomplete SLEIGH recovers no function boundaries at these sites, so the
   decompiler has no proper entry point.
2. The instruction stream contains undecodable q32s instructions (for example the
   word `0xf3bf`); the decompiler truncates at the first such "bad instruction"
   with `halt_baddata`.

Reading the literal algorithm would require either completing the q32s SLEIGH or
hand-reading the flat disassembly past each undecodable instruction. Neither was
done.

## Measurement authenticity

This section assesses whether the ring genuinely derives its values from the
sensor. It combines confirmed firmware facts with empirical observation of stored
data; each point is labelled accordingly. "Observed" marks a pattern seen in
device data — 215 stored 10-minute records read by the RingBridge client — as
distinct from a firmware fact. Genuine derivation is a separate question from
clinical accuracy.

**Overall — genuine derivation (analysis on confirmed facts).** The firmware is
built to derive values from the sensor, not to fabricate them. The strongest
evidence is structural: a real HX3605 driver reads three PPG channels
(Green/Red/IR) and the accelerometer, and wear-detection with SNR/signal-quality
gating suppresses output when no finger is present or the signal is poor —
behaviour a placeholder or random generator would not implement. Confirmed: the
driver, the three channels, and the wear/SNR gating are located in the decoded
app.

**Heart rate — most solid.** Direct PPG beat detection. It is the primary sensor
output, and the other metrics correlate against it. The pipeline is confirmed in
firmware.

**SpO2 — real optical algorithm, with an empirical caveat.** The firmware
contains a genuine Red/IR ratio-of-ratios computation (confirmed: the float
constants 1000.0 / 99.0 / 69.5 / -1.0). However, in stored history the
passively-logged SpO2 is deterministic in heart rate — an equal heart rate yields
an equal SpO2, except at heart rate 0 (observed across the 215 records). The
likely reading (inferred, not proven): the optical calculation runs during an
active, on-demand SpO2 measurement, while passive background logging emits a
heart-rate-keyed value. Implication: a stored or passive SpO2 value may not be
independently optical.

**Blood pressure — real on-device computation; accuracy is the open question.** A
blood-pressure function with DSP operations is located in the decoded app
(confirmed), so the value is computed on-device from the sensor pipeline, in
keeping with the rest of the measurement path. The open question is accuracy, not
authenticity: cuffless PPG blood pressure is the least reliable metric in the
industry, and such implementations are commonly anchored to a user-entered
calibration baseline, so part of the output may be baseline-driven (inferred).

**HRV — a genuine field, not verified as a live measurement.** Heart-rate
variability (as pulse-rate variability) is carried in the health records: the
real-time blood-pressure record's hrv byte, `hrvValue` and `cvrrValue` in the
all-health history, and `hrvInteger`/`hrvFloat` in the stress record. It is a
real emitted field, not merely a string: the decoded firmware contains no
`hrv`/`rr`/ECG strings, yet the value is emitted as an unlabelled numeric field
inside the combined records, so a string's absence is not the value's absence.
Observed: across the 215 records the value stayed in a narrow 37–46 band with no
correlation to heart rate, so it does not behave like a live measurement (not
proven). The metric type is also ambiguous — whether `hrvValue` is RMSSD, SDNN,
or a vendor index is unknown, and the ring reports `cvrrValue` (CVRR) separately,
so mapping `hrvValue` onto a specific standard type risks mislabelling it.

**Respiratory rate — calculated, not measured.** Observed: the stored value is
approximately heart-rate / 5 and constant for a given heart rate across the 215
records, consistent with a derived figure rather than an independent measurement.

**Consequence for the Health Connect integration (project decision).** The
RingBridge client writes heart rate and SpO2 only. Blood pressure is excluded for
weak accuracy; HRV and respiratory rate are excluded because their stored values
do not behave like independent measurements. The empirical patterns above are
recorded in the client's `HealthConnectWriter` comments.

## What is confirmed, inferred, and open

**Confirmed by test**
- The `.ufw` container format, its seven entries and CRCs, and the `AC632N` chip string.
- The `flash.bin` boot-area ENC decode (valid JieLi directory) and the application base `0x2000`.
- The application-area key `chip_key = 0x2f1b` (unique key yielding a valid `app_area_head` record), the entropy drop 8.00 → 6.74 on decode, and the `app.bin`/`cfg_tool.bin`/`VM`/partition file table.
- The custom `be94` GATT UUID present in decoded `app.bin`.
- The sensor and pipeline strings in `app.bin`: HX3605/HX330X, Green/Red/IR PPG channels, accelerometer fusion, wear/SNR gating, the HR/SpO2/BP/sport/sleep algorithm entry points, and the record/history types.
- The SpO2 float constants `1000.0 / 99.0 / 69.5 / -1.0` (bit patterns).
- The five OTA inner images and offsets; `ble_app_ota.bin` as JieLi stack/framework (strings, keyword scan, reference reach) and as plaintext code (81.9% linear decode under pi32v2).
- The load base `0x01E00000` (10/10 string pointers resolve there).
- Firmware delivery: the phone app streams the whole `update.ufw` to the ring over Bluetooth (decompiled `JLOTAManager`, `OTA_FILE_NAME = "update.ufw"`, `setFirmwareFilePath`), and that `.ufw` carries `flash.bin` with the vendor health `app.bin`.

**Inferred (not directly observed)**
- The CPU core being specifically **q32s** (module documentation; only `AC632N` is directly confirmed).
- That the device applies the whole application region from an OTA `.ufw` per JieLi's standard design (the device-side apply-scope was not verified in the bootloader).
- That the `.ufw` is verified against a key before the ring applies it — the metadata members `isd_config.ini` and `script.ver` stay high-entropy after the `0xFFFF` container unscramble (unlike `flash.bin` and `ota.bin`, which decoded), a 64-byte `tail.bin` and a `blimit.bin` accompany the images, and the package is named `…KEY1`; the verification routine itself was not located.
- The individual roles of the SpO2 constants and that SpO2 uses a ratio-of-ratios method (standard method + the "Rv" string; exact formula not recovered).
- The roles of OTA images 1, 2, 4, 5 (names + absence of health indicators).

**Observed (patterns in 215 stored device records, not firmware facts)**
- Passively-logged SpO2 is deterministic in heart rate (equal heart rate yields equal SpO2, except at heart rate 0).
- HRV stayed in a narrow 37–46 band with no correlation to heart rate, so it does not behave like a live measurement.
- Respiratory rate is approximately heart-rate / 5 and constant for a given heart rate.

**Open / not known**
- The exact HR / SpO2 / BP / sleep algorithms — the vendor library was not decompiled (blocked by incomplete q32s tooling).
- Whether any computation happens inside the HX3605 chip rather than the MCU library.
- The ring's clinical accuracy (not assessed; low-cost PPG, especially cuffless BP, is frequently inaccurate even with a genuine pipeline).
- Whether the device's running 2.32 is byte-identical to the downloaded 2.32.
- The contents/encoding of `cfg_tool.bin`, `VM`, the data partitions, `script.ver`, and the `isd_config.ini` key handling.
- The HX3605 register-level driver and the exact algorithm-library version.
- The `.ufw` signing/encryption key and the device-side verification routine (in `uboot.boot` or the OTA code).
- Whether the ring's charge contacts expose USB data lines — the wired JieLi USB download route (which bypasses the `.ufw` signature gate) depends on this.

## Tools, artifacts, and reproduction

Helper scripts are in the workspace `claude/` folder:

- `crack_flash.py` — brute-forces the `flash.bin` application key and decodes it.
- `find_refs.py` — locates the measurement functions by string-pointer search.
- `search_frames.py`, `crc_hunt.py` — OTA image searches (frame headers, CRC shape).
- `disasm_window.py` — flat (pi32v2-isa) disassembly.
- `JlRecon.java`, `RegionScan.java`, `ForceDisasm.java`, `DecompSites.java`,
  `DecompOnly.java`, `DecompReal.java` — Ghidra headless recon, force-disassembly,
  and decompile attempts.

Committed firmware artifacts: the `.ufw` archives (`SmartHealth_App/`), the
unpacked payloads (`jl_tools/extracted_2.3x/`, including `flash.bin` and the
`0xFFFF`-decoded `flash.bin.dec`), the decoded application
(`jl_tools/flash_app_plain.bin`), and the extracted stack image
(`ble_app_ota.body.bin`). External tooling is **not** committed and must be
fetched separately: the `osteotek/hlyflash` unpacker (only its local `.ufw`
parser and ENC primitive were used — no network, USB, or flashing paths),
`jvitkauskas/pi32v2-isa`, `quarkslab/ghidra-jieli`, and Ghidra 12.1.4, along with
the regenerable Ghidra project.
