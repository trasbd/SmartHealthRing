"""
Runs live measurements on the ring and prints every packet in both directions.

Examples:
    python live_test.py bp
    python live_test.py hr spo2 bp

The ring accepts one Bluetooth connection at a time, so RingBridge and SmartHealth must be
disconnected from it first. The script does not set the clock and does not read or delete history.
"""

import argparse
import asyncio
from datetime import datetime
from pathlib import Path

from bleak import BleakClient, BleakScanner

from ring4 import SmartHealthR99

START_MEASUREMENT = 815  # Group 3, subtype 47. Payload: [1 = start or 0 = stop, kind]
LIVE_RESULT = (4, 14)  # Sent by the ring when a measurement ends. Payload: [kind, result]
RESULTS = {1: "finished", 2: "failed"}  # The official app treats any other value as cancelled

# The second byte of the start command, from Constants.java in the official app.
KINDS = {"hr": 0, "bp": 1, "spo2": 2, "resp": 3, "temp": 4, "hrv": 10}


def to_hex(data: bytes) -> str:
    return " ".join(f"{b:02X}" for b in data)


def split_frame(raw: bytes) -> tuple[int, int, bytes]:
    """Returns group, subtype and payload. Raises ValueError for a damaged packet."""
    if len(raw) < 6 or raw[2] | (raw[3] << 8) != len(raw):
        raise ValueError("wrong length")
    if SmartHealthR99.crc16_ycbt(raw[:-2]) != raw[-2] | (raw[-1] << 8):
        raise ValueError("wrong checksum")
    return raw[0], raw[1], raw[4:-2]


def describe(group: int, subtype: int, p: bytes) -> str:
    """Explains a payload, using the same byte order as DataUnpack.java in the official app."""
    if SmartHealthR99.Errors.is_error_payload(p):
        return "REFUSED: " + SmartHealthR99.Errors.ERRORS.get(p[0], "unknown error")
    if (group, subtype) == (3, 47):
        return "command accepted" if p[:1] == b"\x00" else "unexpected answer"
    if (group, subtype) == LIVE_RESULT and len(p) >= 2:
        return f"measurement kind {p[0]} {RESULTS.get(p[1], 'cancelled')}"
    if (group, subtype) == (6, 1) and p:
        return f"heart rate {p[0]} bpm"
    if (group, subtype) == (6, 2) and p:
        return f"SpO2 {p[0]} %"
    if (group, subtype) == (6, 3) and len(p) >= 3:
        text = f"blood pressure {p[0]}/{p[1]}, heart rate {p[2]} bpm"
        # The remaining values are optional, and are only present in a longer packet.
        if len(p) > 3:
            text += f", HRV {p[3]}"
        if len(p) > 4:
            text += f", SpO2 {p[4]} %"
        if len(p) > 6:
            text += f", temperature bytes {p[5]} and {p[6]}"
        return text
    return "not decoded"


class LiveTest:
    def __init__(self, client, log_file):
        self.client = client
        self.log_file = log_file
        self.packets: asyncio.Queue = asyncio.Queue()

    def log(self, text: str) -> None:
        line = f"{datetime.now():%H:%M:%S.%f}"[:-3] + "  " + text
        print(line)
        self.log_file.write(line + "\n")

    def on_notify(self, _, data: bytearray) -> None:
        raw = bytes(data)
        try:
            group, subtype, payload = split_frame(raw)
        except ValueError as error:
            self.log(f"ring -> laptop  {to_hex(raw)}   ({error})")
            return
        self.log(f"ring -> laptop  {to_hex(raw)}   {describe(group, subtype, payload)}")
        self.packets.put_nowait((group, subtype, payload))

    async def send(self, start: bool, name: str) -> None:
        frame = SmartHealthR99.build_be94_frame(START_MEASUREMENT, bytes([start, KINDS[name]]))
        self.log(f"laptop -> ring  {to_hex(frame)}   {'start' if start else 'stop'} {name}")
        await self.client.write_gatt_char(SmartHealthR99.UUID_WRITE, frame, response=True)

    async def measure(self, name: str, timeout: float) -> None:
        """Starts one measurement and waits until the ring ends it, refuses it or time runs out."""
        self.log(f"--- {name}")
        ended = False
        await self.send(True, name)
        try:
            async with asyncio.timeout(timeout):
                while not ended:
                    group, subtype, payload = await self.packets.get()
                    refused = (group, subtype) == (3, 47) and payload[:1] != b"\x00"
                    ended = refused or (
                        (group, subtype) == LIVE_RESULT and payload[:1] == bytes([KINDS[name]])
                    )
        except TimeoutError:
            self.log(f"No result after {timeout:.0f} s")
        finally:
            # Also runs after Ctrl+C, so the ring is not left measuring.
            if not ended and self.client.is_connected:
                await self.send(False, name)
                await asyncio.sleep(1)


async def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__.strip().splitlines()[0])
    parser.add_argument("kinds", nargs="+", choices=KINDS, help="measurements to run, in order")
    parser.add_argument("--mac", default="07:35:00:01:8A:EC")
    parser.add_argument("--timeout", type=float, default=90, help="seconds for each measurement")
    args = parser.parse_args()

    print("Searching for the ring...")
    device = await BleakScanner.find_device_by_address(args.mac, timeout=20)
    if device is None:
        print("Ring not found. It may still be connected to the phone.")
        return

    folder = Path(__file__).parent / "captures"
    folder.mkdir(exist_ok=True)
    path = folder / f"live_test_{datetime.now():%Y%m%d_%H%M%S}.txt"
    with path.open("w", encoding="utf-8") as log_file:
        async with BleakClient(device, timeout=30) as client:
            test = LiveTest(client, log_file)
            test.log("Connected")
            for uuid in (SmartHealthR99.UUID_WRITE, SmartHealthR99.UUID_IND_BE94_SECOND):
                await client.start_notify(uuid, test.on_notify)
            for name in args.kinds:
                await test.measure(name, args.timeout)
        test.log("Disconnected")
    print(f"Saved to {path}")


if __name__ == "__main__":
    asyncio.run(main())
