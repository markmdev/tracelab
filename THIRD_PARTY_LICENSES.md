# Third-party licences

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

## pico-ice Rev 3 (benchmark board 2)

- Author: tinyVision.ai
- Source: https://github.com/tinyvision-ai-inc/pico-ice
- Pinned commit: `00e13360969d01fbb9663e4ea17f723c1a8e8400`, path `Board/Rev3/`
- Licence: MIT (full text in `boards/pico-ice/upstream/LICENSE` and reproduced below)

| File | SHA-256 |
|---|---|
| `pico-ice.kicad_pcb` | `71471afa7c6aea83338bfd1e36d463f3a8efba5c6cce07795d70bea1a53675b8` |
| `pico-ice.kicad_pro` | `81c42e8aa62c3293eaa01c4ec3ba159b1d25187d2fff7c8affd768d9109e8370` |
| `pico-ice.kicad_sch` | `6a39b941202d56d55b6ea998472ee3d5c0da34f5c31daa3b55961013a2156d65` |
| `LICENSE` | `b35b7ae2f5f663e4fd3f5503114cf905cebdfd0be76c05112f50c724623a0c05` |

The upstream files are unchanged. The slim lid and its EMI fence are original TRACELAB CAD, planted against R25 to demonstrate repair; they are not a defect in the upstream design. Repaired and negative-control exports in `boards/pico-ice/derived/` are TRACELAB derivatives under the same licence.

```
MIT License

Copyright (c) 2023 tinyVision.ai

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

## WS2812 Wi-Fi LED Controller (benchmark board 3)

- Author: Matthias Kleine
- Source: https://github.com/klein0r/pcb-ws2812-wifi-controller
- Pinned commit: `becf48ba00bd2d265ff2fd53a1c020a8aa84677a`, repository root
- Licence: MIT (full text in `boards/ws2812-controller/upstream/LICENSE` and reproduced below)

| File | SHA-256 |
|---|---|
| `WS2812Controller.kicad_pcb` | `31d6cbbaee22e63e6eb2d76a59b484ae7100193ba779c24e3d5b0503fa294366` |
| `WS2812Controller.kicad_pro` | `715dcbd52eb494544a15814451014ac5ca9c841e346473bc9696f1c45cc6654c` |
| `WS2812Controller.kicad_sch` | `62d73f61902e7ef6446688faeab4aee0c6f54035f3040e1a22dc6aeb1163df5a` |
| `LICENSE` | `e6d83056d8c5cf4e4903c665b08a375a49451cb2612e12a97ce26315d3bfdd7c` |

The upstream files are unchanged. The edge rib is original TRACELAB CAD, planted against C3 to demonstrate repair; it is not a defect in the upstream design. Repaired and negative-control exports in `boards/ws2812-controller/derived/` are TRACELAB derivatives under the same licence.

```
The MIT License (MIT)

Copyright (c) 2026 Matthias Kleine <info@haus-automatisierung.com>

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.
```

## Archivo and DM Mono fonts

- Archivo: Copyright 2020 The Archivo Project Authors (https://github.com/Omnibus-Type/Archivo)
- DM Mono: Copyright 2020 The DM Mono Project Authors (https://www.github.com/googlefonts/dm-mono)
- Licence: SIL Open Font License 1.1. Full texts ship next to the font files (`web/public/fonts/OFL-Archivo.txt`, `web/public/fonts/OFL-DM-Mono.txt`) and in the app's font assets.
- The fonts are bundled unmodified and served locally. Nothing is fetched from a font CDN.

## PICO Spatial SDK

The Android app links the PICO Spatial SDK 6.2.8 from PICO's Maven repository under the PICO Developer Terms. No SDK sources are redistributed in this repository.
