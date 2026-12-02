# TRACELAB

**Fix a PCB that doesn't fit its enclosure, in the headset, and hand KiCad a board it accepts.**

TRACELAB is a PICO OS 6 spatial app. It opens a real KiCad 8 board inside its machined lid, shows the part the lid rib crushes, moves that part, reroutes its copper with 45° traces and runs four deterministic checks (fit, copper, keep-outs, power-path length). Claude Sonnet 5.5 only proposes poses. Kotlin decides. The repaired board exports as a `.kicad_pcb` that KiCad 8.0.9 re-checks with zero new findings.

| Clash: Lid B's rib closes 2.06 mm into C3 | Repaired: C3 moved, 8 new copper segments, all four checks pass |
|---|---|
| ![Clash](docs/img/esp32-fc-rev2-clash.png) | ![Repaired](docs/img/esp32-fc-rev2-repaired.png) |

- **Download the APK:** [tracelab-debug.apk](https://github.com/markmdev/tracelab/releases/download/v1.0.0/tracelab-debug.apk) (35.7 MB) · SHA-256 `5863d99737653e7ef9a1fbe34efe8f3dbf910ce63d30c0204a01c4ce2e629e13`
- **Results sheet:** https://tracelab.markmorgan-dev.workers.dev/results/
- **Release:** [v1.0.0](https://github.com/markmdev/tracelab/releases/tag/v1.0.0)

## Try it in two minutes

You need a PICO OS 6 device or PICO Emulator 6.2.1 and [`pico-cli`](https://developer.picoxr.com/document/pico-cli/quickstart-spatial/). No account, key or network is needed.

```sh
curl -LO https://github.com/markmdev/tracelab/releases/download/v1.0.0/tracelab-debug.apk
shasum -a 256 tracelab-debug.apk   # 5863d99737653e7ef9a1fbe34efe8f3dbf910ce63d30c0204a01c4ce2e629e13
pico-cli app install tracelab-debug.apk --replace
pico-cli app launch com.tracelab.app
```

Then:

1. **Board 1 (ESP32 Flight Controller Rev 2) opens on the clash.** C3 sits under Lid B's rib: the caliper reads −2.06 mm worst-case closure and the rib glows red.
2. **Press Replay** in AI REPAIR. This replays the recorded Trial 2 offline: call 1 returns no pose, call 2 lands exactly on the 0.450 mm limit and is rejected, call 3 clears at 0.550 mm and is accepted. The new copper appears in green and CHECKS reads 4 of 4.
3. **Press Export .kicad_pcb.** The receipt above the toolbar names the file and its hash (`b15edc0f55b7…`, the same bytes KiCad checked). Pull it with `pico-cli files pull /sdcard/Android/data/com.tracelab.app/files/exports/flight_controller_rev2-tracelab-lid-b.kicad_pcb`, open it in KiCad 8, press **B** to refill zones, then run DRC.
4. **Drag Z-explode past 50 %** to open the four copper layers. The STACKUP card lists each layer with a copper leader to its edge.
5. **Try Boards 2 and 3** (pico-ice, WS2812 LED controller) and press **Find nearest clear**.

**Try live** asks Claude Sonnet 5.5 for a new repair through an optional local relay (`tools/ai-relay/relay.py`, reached from the emulator at `10.0.2.2:8787`). Without it, the app says so and Replay keeps working.

## What is real and what is a benchmark scenario

- **Boards are real:** three MIT-licensed KiCad 8 designs, pinned by commit and SHA-256 in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
- **Enclosures are TRACELAB benchmark lids.** The ribs, the simulated fence on pico-ice and the edge rib on the LED controller are our fixtures, planted against each layout. They are not defects in the upstream designs, and they say nothing about EMI performance. The LED controller's C3 can height (8 × 11.5 mm) is assumed.
- **KiCad 8.0.9 checked 14 files:** 3 baselines, 7 repairs and 4 negative controls (repairs with the new copper deliberately left out). After zone refill the 7 repairs add **0 new findings and 0 new unconnected items** over their baselines, and KiCad catches all 4 controls. Baselines are not clean: ESP32 64 warnings / 0 errors, pico-ice 114 warnings / 12 errors, WS2812 38 warnings / 9 errors. Every report is in [`kicad-drc/`](kicad-drc/).
- **The on-device copper check is a preflight.** It models pour splits on a 25 µm raster from the saved fills. KiCad refill and DRC are the final word, which is why every export says so.
- **Device testing:** PICO Emulator 6.2.1 only. No physical headset and no real hand or pointer drags were used. The emulator latency number is an accessibility move to the next ECS tick, not a rendered-frame measurement.

## Build

Prerequisites: JDK 17 or newer, Android SDK 35, Node 20 (for `pico-cli` and the web tests), Python 3.10+. The PICO Spatial SDK 6.2.8 comes from the Volcengine Maven repository declared in `android/settings.gradle.kts`.

```sh
cd android
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew --no-daemon test assembleDebug
./gradlew --stop
```

The APK lands in `android/app/build/outputs/apk/debug/app-debug.apk`.

## Test and reproduce

| What | Command |
|---|---|
| Engine and app unit tests | `cd android && ./gradlew --no-daemon test` |
| Regenerate the 7 repairs and 4 controls (must match the hashes in `kicad-drc/*/*/sha256.txt`) | `cd android && ./gradlew --no-daemon :engine:artifacts -Ptracelab.report=/tmp/tracelab-artifacts` |
| KiCad DRC on any set of boards (needs `kicad-cli` 8.0.9) | `tools/kicad/verify.sh <baseline-dir> <out-dir> <candidate-dir>...` |
| DRC diff and runner tests | `python3 -m unittest discover tools/kicad` |
| Relay tests (no network, no paid calls) | `python3 -m unittest discover tools/ai-relay` |
| Results page tests | `cd web && npm test` |
| Full emulator pass (install, cold launch, replay, export, explode, three boards, stress) | `tools/verify-tracelab.sh tracelab-debug.apk <evidence-dir>` |

`verify.sh` treats any `kicad-cli` exit other than 0 or 5, or a missing or unreadable report, as an invalid run. `drc_diff.py` pairs findings by KiCad item UUID and falls back to type, severity, description and position only when a UUID is missing.

## Layout

```
android/engine   Pure Kotlin: KiCad parser, enclosure solids, fit, router, checks, thermal solver, AI loop
android/app      PICO Spatial SDK app: scene, panels, workbench state
boards/          Upstream boards, derived repairs and negative controls
kicad-drc/       KiCad 8.0.9 DRC reports, diffs, exit codes and hashes for all 14 files
bench/           Thermal benchmark CSVs and emulator measurements behind the results sheet
tools/           Emulator harness, KiCad scripts, optional AI relay
web/             The /results fab sheet (Cloudflare Workers static assets)
```

## Licence

TRACELAB is MIT ([LICENSE](LICENSE)). The three boards are MIT and keep their authors' notices. Archivo and DM Mono are under the SIL Open Font License 1.1 (`web/public/fonts/OFL-*.txt` and the app's bundled licences). Details in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
