# TRACELAB

**This drone's case won't close.**

A capacitor on an ESP32 flight controller sticks 2.06 mm into the rib of its lid, a modeled benchmark lid built against the real board. TRACELAB is a PICO OS 6 spatial app that puts the real KiCad 8 board and that lid in front of you. Move C3 in PICO space, watch its copper reroute with 45° traces, and export a `.kicad_pcb` that KiCad 8.0.9 re-checks with no new findings after zone refill.

Four deterministic Kotlin checks decide every pose: fit, copper, keep-outs and power-path length. Claude Sonnet 5.5 can propose a pose, but only the checks can accept it.

| Clash: the rib cuts 2.06 mm into C3 | Repaired: clear, +0.55 mm gap, 8 new copper segments |
|---|---|
| ![Clash](docs/img/esp32-fc-rev2-clash.png) | ![Repaired](docs/img/esp32-fc-rev2-repaired.png) |

- **Download the APK:** [tracelab-debug.apk, v1.0.1](https://github.com/markmdev/tracelab/releases/download/v1.0.1/tracelab-debug.apk) · SHA-256 `04c39f2c889f0bebadbc854096f2bdcc08b6ed4133fe9ee3a347a7e398afdf10`
- **Results sheet:** https://tracelab.markmorgan-dev.workers.dev/
- **Release:** [v1.0.1](https://github.com/markmdev/tracelab/releases/tag/v1.0.1)

## Try it in two minutes

You need a PICO OS 6 device or PICO Emulator 6.2.1 and [`pico-cli`](https://developer.picoxr.com/document/pico-cli/quickstart-spatial/). No account, key or network is needed.

```sh
curl -LO https://github.com/markmdev/tracelab/releases/download/v1.0.1/tracelab-debug.apk
shasum -a 256 tracelab-debug.apk   # 04c39f2c889f0bebadbc854096f2bdcc08b6ed4133fe9ee3a347a7e398afdf10
pico-cli app install tracelab-debug.apk --replace
pico-cli app launch com.tracelab.app
```

Then:

1. **Board 1 (ESP32 Flight Controller Rev 2) opens on the clash.** C3 sits under Lid B's rib: the caliper reads −2.06 mm worst-case closure and the rib glows red. Nothing has been edited yet, so CHECKS reads Unedited baseline · 0 new segments.
2. **Press Replay** in AI REPAIR. This replays the recorded Trial 2 offline: call 1 returns no pose, call 2 lands exactly on the 0.450 mm limit and is rejected, call 3 clears at 0.550 mm and is accepted. The new copper appears in green and CHECKS reads 4 of 4.
3. **Press Export .kicad_pcb.** A banner names the file and its hash (`b15edc0f55b7…`, the same bytes KiCad checked). Pull it with `pico-cli files pull /sdcard/Android/data/com.tracelab.app/files/exports/flight_controller_rev2-tracelab-lid-b.kicad_pcb`, open it in KiCad 8, press **B** to refill zones, then run DRC.
4. **Drag Z-explode past 50 %** to open the four copper layers. The STACKUP card lists each layer with a copper leader to its edge.
5. **Try Boards 2 and 3** (pico-ice, WS2812 LED controller) and press **Find nearest clear**.

**Try live** asks Claude Sonnet 5.5 for a new repair through an optional local relay (`tools/ai-relay/relay.py`, reached from the emulator at `10.0.2.2:8787`). Without it, the app says so and Replay keeps working.

## Why PICO OS 6 Spatial

- **See the bite in depth.** A lid closes in Z. A flat layout can't show which tall part a rib lands on. In the app the real board and lid geometry sit in front of you, and C3 glows red where they meet.
- **Look inside the copper.** Z-explode pulls the flight controller's four copper layers apart, with a leader from each layer to its row in the stackup.
- **Fix fit and copper in one loop.** Move the part and all four checks re-run on that exact pose. New 45° copper draws in place, and Export turns on only when everything passes.
- **Built for agents too.** The app publishes its controls as semantic `pico-cli interact` actions (`board_1`, `replay_trial_2`, `export_board`, `run_ray_probes`, and more). Our own verification drives the app through them.

## AI tools and models

| Tool and model | Where | What it did |
|---|---|---|
| Claude Sonnet 5.5, through the Anthropic API | In the app | Proposes a repair pose for the part under the lid. It never accepts one: the four Kotlin checks do. Replay plays a recorded Sonnet 5.5 run offline, and Try live asks the model again through the optional relay. |
| Google Gemini 4 Neon | Ideation & coordination | Proposed the spatial PCB workbench during ideation and coordinated build, review, and release steps. |
| Claude Code, running Claude Opus 5.5 and Claude Fable 5.2 | Development | Wrote the Kotlin engine, the PICO app, the tools and the results sheet, and ran the PICO CLI loop below. |
| OpenAI Codex, running GPT-6.2 Sol and GPT-6.3 Astra | Review & verification | Reviewed the plan and code, verified public APK downloads, and tested the results sheet cold. |

## How agents built TRACELAB with PICO CLI

Claude Code wrote the Kotlin engine and the PICO app, then checked its work with this loop:

1. **Build** the APK and run the unit tests.
2. **Drive** it with `tools/verify-tracelab.sh`: install on PICO Emulator 6.2.1, cold-launch, then step through `pico-cli interact` actions, reading the app's state back after each one and hashing the exported file on the device.
3. **Measure** with `tools/measure-tracelab.sh`, which moves the part and switches loads to write `bench/emulator/interactive-metrics.json`.
4. **Check in KiCad** with `tools/kicad/verify.sh` on an AWS host running KiCad 8.0.9: refill zones, run DRC, and match every finding against the baseline in `drc_diff.py`, by UUID first and then by position.

PICO CLI's part in that loop is to drive and observe. It installs and launches each build, presses the app's published actions, reads the app's state back, captures the spatial view and runs shell commands on the device. It does not write code, build the APK or check the board, and it has no pointer injection, so no hand or pointer drag was recorded.

Three bugs, their fixes, and what guards them now:

| Bug | Fix | Guard |
|---|---|---|
| On the scaled stage, PICO's `scene.rayCast` disagreed with the Kotlin lid geometry on 10 of 12 probes. | Divide PICO hit distances by the stage scale ([a7513fe](https://github.com/markmdev/tracelab/commit/a7513fe)). Probes went from 2 of 12 to 12 of 12. | `verify-tracelab.sh` fails unless all 12 agree. |
| KiCad DRC on a pico-ice repair showed the rerouted copper cutting a ground pour in two. | A `PourCuts.kt` preflight makes the rerouter reject pour-splitting copper before export ([7b91c81](https://github.com/markmdev/tracelab/commit/7b91c81)). | A repro test in `BenchmarkBoardsTest`, and KiCad DRC on each published board file. |
| Export could save a pose that had already moved, or a lid that had changed, before the checks re-ran. | Every board, lid or pose change starts a new revision; Export stays off until the current pose passes ([1c72515](https://github.com/markmdev/tracelab/commit/1c72515)). | `ExportRevisionTest`. |

## What is real and what is a benchmark scenario

- **Boards are real:** three MIT-licensed KiCad 8 designs, pinned by commit and SHA-256 in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).
- **Enclosures are TRACELAB benchmark lids.** The ribs, the simulated fence on pico-ice and the edge rib on the LED controller are our fixtures, planted against each layout. They are not defects in the upstream designs, and they say nothing about EMI performance. The LED controller's C3 can height (8 × 11.5 mm) is assumed.
- **KiCad 8.0.9 checked 14 files:** 3 baselines, 7 repairs and 4 negative controls (repairs with the new copper deliberately left out). After zone refill the 7 repairs add **0 new findings and 0 new unconnected items** over their baselines, and KiCad catches all 4 controls. Baselines are not clean: ESP32 64 warnings / 0 errors, pico-ice 114 warnings / 12 errors, WS2812 38 warnings / 9 errors. Every report is in [`kicad-drc/`](kicad-drc/).
- **The on-device copper check is a preflight.** It models pour splits on a 25 µm raster from the saved fills. KiCad refill and DRC are the final word, which is why every export says so.
- **Device testing:** PICO Emulator 6.2.1 only, no physical headset. Moves use the app's published accessibility move action: adb-injected taps and swipes don't reach the spatial scene on the headless emulator, so no pointer drag was recorded. The emulator latency number (17.2 ms p95, above the 16.7 ms target) is an accessibility move to the next ECS tick, not a rendered-frame measurement.
- **Cold start:** the board is movable in about 2 s; all four checks finish about 6 s after launch and read Checking… until then.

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
| Regenerate the 4 nearest-clear repairs, 4 negative controls and the cosmetic baseline (must match the hashes in `kicad-drc/*/*/sha256.txt`) | `cd android && ./gradlew --no-daemon :engine:artifacts -Ptracelab.report=/tmp/tracelab-artifacts` |
| Verify the 3 AI-trial exports byte for byte against the recorded run | `cd android && ./gradlew --no-daemon :engine:test --tests '*RecordedRunReplayTest'` |
| KiCad DRC on any set of boards (needs `kicad-cli` 8.0.9) | `tools/kicad/verify.sh <baseline-dir> <out-dir> <candidate-dir>...` |
| DRC diff and runner tests | `python3 -m unittest discover tools/kicad` |
| Relay tests (no network, no paid calls) | `python3 -m unittest discover tools/ai-relay` |
| Cold-path phase timings on the JVM, per board | `cd android && ./gradlew --no-daemon :engine:coldPath -Ptracelab.board=esp32-fc-rev2` |
| Regenerate the fit sections the results page draws (`bench/fit-sections.json`) | `cd android && ./gradlew --no-daemon :engine:fitSections` |
| Results page tests | `cd web && npm test` |
| Results page in Chromium | `cd web && npm install && npx playwright install chromium && npm run test:browser` |
| Full emulator pass (install, cold launch, replay, export, explode, three boards, stress) | `tools/verify-tracelab.sh tracelab-debug.apk <evidence-dir>` |

`verify.sh` treats any `kicad-cli` exit other than 0 or 5, or a missing or unreadable report, as an invalid run. `drc_diff.py` pairs findings by KiCad item UUID first. It then retries every finding still unpaired, whether its UUID is missing or KiCad regenerated it, by type, severity, description and item positions rounded to 0.001 mm. Only a finding that neither pass pairs counts as new.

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
