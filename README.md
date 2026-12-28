# RingBridge – R99 Smart Ring Android App and Python Tools

This repository contains **reverse-engineered tools** for the **R99 smart ring** (firmware model **R11M**),
which is normally used with the *SmartHealth* app. The ring can be read over Bluetooth Low Energy (BLE)
without the vendor app.

It includes:
- 📱 **RingBridge**, an Android app (Kotlin / Jetpack Compose) that syncs sleep, heart rate and blood oxygen (SpO₂) from the ring to **Health Connect**
- 🐍 **Python code** for connecting to the ring over BLE, sending commands, and decoding raw health data
- 🔬 **Firmware notes** on the ring's JieLi AC632N chip and HX3605 / HX330X optical sensor, in [`firmware_analysis.md`](firmware_analysis.md)

> ⚠️ **Disclaimer**
>
> This project is **unofficial**, **unsupported**, and **not affiliated** with the device manufacturer or the SmartHealth app.  
> Everything here is based on reverse-engineering BLE traffic and decompiled app logic.
>
> Vendor firmware included under `SmartHealth_App/` and `jl_tools/` is third-party and is **not** covered by this repository's MIT license — see [`FIRMWARE_NOTICE.md`](FIRMWARE_NOTICE.md).

---

## Python Side

The Python code focuses on **low-level BLE protocol handling**, closely mirroring how the official app communicates with the ring.

### Key Features

- BLE connection using **Bleak**
- MTU-aware packet chunking & reassembly
- CRC16 validation (YCBT variant)
- Command queue with ACK tracking
- Health session reconstruction
- Faithful ports of the original Java unpacking logic

### Supported Data (So Far)

- Sleep sessions
- Historical health records (steps, HR, SpO₂, respiration, HRV, CVRR, temperature)
- Device capability flags (in the older `old/ring3.py` client)

Capability decoding is handled via a direct bit-mapping table extracted from the app logic,
in `old/capabilities.py`.

The main BLE client and health parsing logic live in `ring4.py`.

---

### Python Requirements

- Python **3.10+**
- `bleak`

Install dependencies:

```bash
pip install -r requirements.txt
```

---

### Example Usage

```python
import asyncio
from ring4 import SmartHealthR99

async def main():
    ring = SmartHealthR99("AA:BB:CC:DD:EE:FF", mtu=185)
    await ring.connect()

    # Request health history
    await ring.send_cmd(1284)
    await ring.send_cmd(1289)

    await asyncio.sleep(30)
    await ring.disconnect()

asyncio.run(main())
```

---

## Android App

RingBridge reads the history stored on the ring and saves it to Health Connect, where other health apps
can use it. It also keeps debugging tools, such as a live log and buttons for single commands.

### Features

- Background sync every 1, 5, 15, 30 or 60 minutes, or off (30 minutes by default), and a **Sync Now** button
- Sleep sessions with sleep stages
- Heart rate and SpO₂ history, and live heart rate measurement
- Ring battery level
- A sync log, and a log of values that could not be saved

### Health Connect Status

| Data | Decoded from the ring | Saved to Health Connect |
|---|---|---|
| Sleep and sleep stages | Yes | Yes |
| Heart rate (history and live) | Yes | Yes |
| Blood oxygen (SpO₂) | Yes | Yes |
| Heart rate variability (HRV) | Yes | No, turned off |
| Respiratory rate | Yes | No, turned off |
| Steps | Yes | Not implemented |
| Temperature | Yes | Not implemented |

HRV and respiratory rate are turned off because the stored values do not look like real measurements.
Across 215 records, HRV always stayed between 37 and 46 with no link to heart rate, and each repeated
heart rate always came with the same respiratory rate. SpO₂ is saved, but it shows a similar pattern that
is not yet explained.

> ⚠️ **Synced data is deleted from the ring**
>
> After the app saves history to Health Connect or to its skipped-records log, it deletes that history from
> the ring. This includes values that are not saved, such as steps, HRV and temperature, and the vendor app
> can no longer download them. The accuracy of the ring has not been assessed, and the data is not suitable
> for medical use.

### Requirements

- Android **14** or newer, with Bluetooth
- An R99 ring. Other models have not been tested
- The Bluetooth address of the ring, set as `RING_MAC` in
  [`RingBridgeApplication.kt`](RingBridge/app/src/main/java/com/trasbd/ringbridge/RingBridgeApplication.kt)
  before building. The app does not scan for rings yet

### Tech Stack

- Kotlin
- Jetpack Compose
- Android BLE APIs
- Health Connect
- WorkManager (background sync)

### Getting the Code

The app uses a shared library, [trasbd-android-lib](https://github.com/trasbd/trasbd-android-lib),
as a Git submodule in `RingBridge/trasbd-lib`. Clone both together:

```bash
git clone --recurse-submodules https://github.com/trasbd/SmartHealthRing.git
```

If you already cloned it and that folder is empty or missing:

```bash
git submodule update --init
```

Then open the `RingBridge/` folder in Android Studio, set `RING_MAC`, and run the app. No prebuilt APK is
available yet.

---

## Protocol Notes

- Uses custom **BE94** service UUIDs
- Commands are `(group << 8) | subtype`
- Responses may arrive fragmented and out-of-order
- Health data is streamed in multi-packet sessions
- Timestamps are seconds since **2000-01-01**, converted to local time

Where possible, parsing logic is a **1:1 port** of the original Java code to ensure correctness.

---

## Why This Exists

- Personal data ownership
- Learning BLE protocol reverse-engineering
- Avoiding vendor lock-in
- Experimenting with Health Connect and custom health pipelines

This is a **research / hobby project**, not a polished SDK.

---

## Status

🚧 **Work in progress**

Things change as firmware versions change.

Expect:
- Partial implementations
- Missing commands
- Occasional breakage after ring updates

---

## License

MIT

Use at your own risk.
