# Third-party notices

## ESP32 Flight Controller Rev 2 (hero board)

- Author: Shazmeen Siddiqui
- Source: https://github.com/shazmeenShz/ESP32-Flight-Controller
- Pinned commit: `d6dfbbb90a5bd5004c119a9a1ffc37b7ca904f28`, path `Rev2/KiCad/`
- Licence: MIT (full text in `boards/esp32-fc-rev2/upstream/LICENSE` and reproduced below)

| File | SHA-256 |
|---|---|
| `flight_controller_rev2.kicad_pcb` | `3037e55623d61e58d3b73a73d017a89485bbea39819eb76cae2fa8c66919d090` |
| `flight_controller_rev2.kicad_pro` | `659ecdf5e57b090917ae2c67030129a4a212ae23e8d82bdb99d9786e3704e336` |
| `flight_controller_rev2.kicad_sch` | `0ee07e1bbf0b6578dd4c3bfeb6fde5ffda655c7003c32d1d78a1025420727bdc` |
| `LICENSE` | `1a2290ad2239ef089bed70464b20482d04990b0e257521f280fe80ae5694baea` |

What TRACELAB changes, and only this:

- **Cosmetic derivative.** The distributable board removes one non-electrical footprint, the board-house logo `G***` (`flight_controller:logonextpcb_10mm (1)`). Its graphics sit on `F.SilkS` and `F.Fab` only: no pads, no copper, no net. Every other byte is unchanged. No partner logo, photo or 3D model is bundled.
- **External 3D models are never followed.** Package bodies in TRACELAB are dimensioned proxies built from footprint names and stated tolerances.
- **Planted enclosure fault.** The lid and base are original TRACELAB CAD. The rib interference is planted by us against the upstream layout to demonstrate repair. It is not a defect in the upstream design.

```
MIT License

Copyright (c) 2026 Shazmeen Siddiqui

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## PICO Spatial SDK

The Android app links the PICO Spatial SDK 6.2.8 from PICO's Maven repository under the PICO Developer Terms. No SDK sources are redistributed in this repository.
