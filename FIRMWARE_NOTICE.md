# Third-party firmware notice

This repository includes unmodified copies of the SmartHealth "R11M" ring
firmware, together with mechanically decoded copies produced for analysis. These
files are the property of their respective owners (the device vendor and the
JieLi AC632N platform vendor) and are not the work of this repository's author.

## Files covered

- `SmartHealth_App/R11M-APP-DFU-KEY1-V2.32.zip`, `…-V2.34.zip`,
  `test_…-V2.32.zip`, and their extracted `update.ufw` images.
- `jl_tools/extracted_2.32/` and `jl_tools/extracted_2.34/` — the unpacked `.ufw`
  payloads (`flash.bin`, `ota.bin`, and the metadata members), plus
  `flash.bin.dec` (the boot area decoded with the `0xFFFF` ENC keystream).
- `jl_tools/flash_app_plain.bin` — the application area decoded with the
  recovered scramble key.
- `jl_tools/ble_app_ota.body.bin` and `jl_tools/ble_app_pi32v2.bin` — an OTA
  sub-image extracted from `ota.bin`.

## Terms

- The original images are included unmodified. The `.dec` and decoded copies are
  the same firmware after a reversible de-obfuscation step, retained so that the
  analysis in `firmware_analysis.md` can be followed and reproduced.
- The firmware is redistributed here as material that is already publicly
  available for download from the vendor's public firmware server, and is
  included for research and interoperability only.
- The repository's `LICENSE` (MIT) applies only to the author's own code and
  documentation. It grants no rights in the firmware listed above; all rights in
  that firmware remain with its owner.
- This project is unofficial and is not affiliated with, nor endorsed by, the
  device vendor or the SmartHealth application.
