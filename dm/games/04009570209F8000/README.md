# Hogwarts Legacy — Nintendo Switch 2 Edition (`04009570209F8000`)

Experimental **GalaxyNX Ultra** Switch 2 (Ounce) bring-up profile generated from on-device Dump Survey on Samsung Galaxy S24 Ultra (`SM-S928B`, Snapdragon 8 Gen 3, Adreno 750, 12 GB RAM).

## Build & Container
- **Container:** `NUP1` (24.60 GB raw, base `v0` + pre-order add-on `04009570209F9001`)
- **ExeFS (64-bit LZ4 `NSO0`, `flags=0x3f`, no ZBIC):**
  - `main`: `cc7a50d7be519b885f078bc748fbc5a2` (130.7 MB `.text`, 8.6 MB `.ro`, 22.2 MB `.data`)
  - `subsdk0`: `733ddba7e891fa4d3d3e1c2e994adb41`
  - `subsdk1`: `75818aaed9389047459eca904089d127` (40.9 MB, 55 MB `.data` — NGX/DLSS runtime)
  - `subsdk2`: `a2cf0a1465d286092a1c7ce0bfcc5d44`
- **`main.npdm`:** 64-bit, 39-bit address space (`addr_space=3`), `sys_resource = 0xc0000` (768 KiB).
- **RomFS:** 193 files (24.47 GB), Unreal Engine 4.27 IoStore TOC v3 (`pakchunk0..11-Switch.{pak,utoc,ucas}`, Oodle Mermaid `8c 0a`), 133 Bink2 1080p30 movies (`.bk2`).

## On-Device Self-Split Bring-Up
This profile intentionally omits pre-baked PC shader tables (`shader_map.tsv`): `PackService` runs `shader_split.py` (`DM_SPLIT_TARGETED=0`, `DM_SELF_SPLIT_DIR=<split>`) directly against the `.nup` on the phone and translates all discovered Ampere `sm86` (`NVN2`) shaders via `libdmsh_xlate.so`.
