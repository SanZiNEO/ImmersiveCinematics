# ImmersiveCinematics

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Version](https://img.shields.io/badge/version-0.4.0-blue.svg)](CHANGELOG.md)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.1-green.svg)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/loaders-Forge%20%7C%20Fabric-orange.svg)](https://github.com/SanZiNEO/ImmersiveCinematics/releases)

[中文文档](README_CN.md)

Create script-driven cutscenes for Minecraft 1.20.1 modpacks and adventure maps without command blocks or redstone. Define multi-camera shots, letterbox bars, cinematic color grading, image and video overlays, localized subtitles, spatial audio, server commands, and mid-scene rules in JSON files, then let server-side triggers play them consistently across Forge and Fabric.

> **AI-assisted implementation.** The author owns the architecture, script format, behavior contracts, and verification; an AI coding agent writes the code under that direction.

## Showcase

<p align="center">
  <img src="docs/media/four-seasons-honey-trigger.gif" alt="Drinking a honey bottle triggers a scripted camera glide from the cottage to the river" width="720" />
  <br />
  <em>Item consumption trigger (<code>item_consume</code>) starting a scripted camera glide in the Four Seasons showcase.</em>
</p>

<p align="center">
  <img src="docs/media/end-portal-trigger.gif" alt="Activating and entering the End portal triggers a flythrough of the obsidian towers" width="720" />
  <br />
  <em>Dimension change trigger (<code>dimension_change</code>) launching a scripted flythrough upon entering the End.</em>
</p>

<p align="center">
  <img src="docs/media/end-multicamera.gif" alt="Multi-camera cutscene in the End showing the Ender Dragon and an Enderman in picture-in-picture views before cutting to a tower flythrough" width="720" />
  <br />
  <em>Multi-camera compositing with picture-in-picture lanes cutting into a main flythrough.</em>
</p>

---

## Contents

- [How it works](#how-it-works)
- [Features](#features)
- [Requirements](#requirements)
- [Installation and building](#installation-and-building)
- [Quick start](#quick-start)
- [Visual editor and live preview](#visual-editor-and-live-preview)
- [Commands and keybindings](#commands-and-keybindings)
- [Configuration](#configuration)
- [Documentation and developer API](#documentation-and-developer-api)
- [Compatibility](#compatibility)
- [Project structure](#project-structure)
- [Troubleshooting](#troubleshooting)
- [Links and support](#links-and-support)
- [Contributing](#contributing)
- [License](#license)

## How it works

ImmersiveCinematics splits cutscene playback into three stages:

1. **Author scripts and assets**: Save JSON scripts in `<gameDir>/immersive_cinematics/scripts/` and place images, audio, videos, `.cube` LUTs, and translation files in `<gameDir>/immersive_cinematics/resource/`. If you prefer a timeline UI over hand-editing JSON, pair the mod with [ImmersiveCinematicsEditor](https://github.com/SanZiNEO/ImmersiveCinematicsEditor) for live preview.
2. **Evaluate triggers on the server**: The server loads and validates every script, evaluates 27 built-in trigger types and prerequisite chains, dispatches scripts to matching players, executes scheduled `EVENT` commands, tracks multiplayer skip votes, and persists per-player trigger facts.
3. **Render and composite on the client**: The client drives multi-camera lanes, color grading, overlays, and spatial audio. When the camera leaves the player's loaded area, the mod keeps chunks and entities loaded around a virtual camera center without moving the player or spawning a fake player.

## Features

### Script model and seven track types

Each cutscene lives in a single JSON file with up to six top-level sections: `meta`, `timeline`, `clips`, `rules`, `rule_bindings`, and `paths`. Scripts use strict schema validation with no format version number; unrecognized fields fail validation immediately and report every issue in one pass.

| Track | Purpose |
|---|---|
| `CAMERA` | Camera position, rotation, optics, per-lane compositing, and per-lane color grading. Each track renders into an independent picture lane. |
| `LETTERBOX` | Widescreen bars with keyframed `aspect_ratio` and `opacity`. |
| `OVERLAY` | Solid, gradient, masked, and blended color fades; PNG/GIF/JPG images; MP4/WebM/MKV video layers; and `@lang:` localized subtitles. |
| `AUDIO` | Vanilla sound events or local audio files (`ogg`, `wav`, `mp3`, `aac`, `flac`, `m4a`, `opus`, `wma`, `oga`, and `ogx`). |
| `EVENT` | Server-side commands executed at scheduled times, supporting `&&` chains at permission level 4. |
| `MOD_EVENT` | Reserved event track format for third-party mod consumers. The built-in driver is currently a placeholder. |
| `ADJUST` | Master color grading applied across the final composited frame. |

- Clips on the same track can overlap, with later clips drawing on top. Individual clips and script-level macro loops support `repeat` and `pingpong` looping.
- Playback ends when all active clips, branches, and finite loops complete rather than relying on a fixed `total_duration` field.
- Scripts load recursively up to five directories deep (`/`-separated paths, `.json` optional in commands).

### Camera motion, multi-camera compositing, and color grading

- **Six keyframe channels**: Animate `position`, `yaw`, `pitch`, `roll`, `fov`, and `zoom` independently with metadata-driven linear, angle, geometric, or step interpolation.
- **Paths and motion models**: Choose from 11 arc-length parameterized path curves and 11 composable math motion models (including damped `spring`, `inertia`, `cubic_bezier`, `chain`, and `blend`), plus four deterministic handheld shake models.
- **Unified point sources and targeting**: Anchor positions, basis vectors, and look-at targets to the player, fixed coordinates, nearest matching blocks, entity selectors with `type=` and NBT filters, or structures in `live` or `snapshot` mode, with `look_at_part` bounding-box aiming and `yaw_lock` / `pitch_lock`.
- **Modifiers and per-channel transitions**: Stack non-destructive camera modifiers (`add`, `multiply`, `replace`) on the main camera by priority or bypass them with `suppress_modifiers`. Transition between shots with `cut`, `morph`, per-channel `transition_params`, and `meta.camera_handoff`.
- **Multi-camera and cross-dimension lanes**: Composite multiple `CAMERA` lanes into split-screen or picture-in-picture layouts using keyframed `opacity`, `source` / `dest` rectangles, and rectangular or circular wipe masks. Declare a `dimension` on a camera clip to render another dimension in a secondary lane without teleporting the player.
- **Cinematic color grading**: Apply keyframeable grading on the master `ADJUST` track or on individual `CAMERA` clips.

<details>
<summary>Expand full list of path curves, motion models, and color grading controls</summary>

- **11 path curves**: `linear`, `bezier`, `rational_bezier`, `arc`, `ellipse`, `bspline`, `nurbs`, `catmull_rom`, `hermite`, `clothoid`, and `fourier`.
- **11 motion models**: `linear`, `smoothstep`, `ease_in`, `ease_out`, `ease_in_out`, `cubic_bezier`, `exponential_smooth`, `spring`, and `inertia`, composable via `chain` and `blend` (up to 8 levels deep and 32 nodes per definition).
- **4 handheld shake models**: `perlin`, `perlin_axis`, `sine`, and `trauma`.
- **Color grading pipeline**: Exposure, contrast, highlights/shadows, white/black point, saturation, vibrance, temperature/tint, grayscale, and invert; per-channel RGB gains and a 3×3 RGB channel mixer (`mix_rr` through `mix_bb`); full HSL, RGB composite curves, per-channel R/G/B curves, six hue/luminance/saturation curves (`hv_h`, `hv_s`, `hv_l`, `lv_s`, `sv_s`, and `sv_l`), and six-band hue/saturation trim; Lift/Gamma/Gain wheels; `.cube` 3D LUTs with `lut_strength` and `lut_input_gamma`; and `ADJUST` blend modes (`normal`, `multiply`, `screen`, `soft_light`, `overlay`) with `blend_amount`.

</details>

### Overlays, subtitles, and spatial audio

- **Resolution-independent layout**: Overlay positions and sizes scale against `meta.base_resolution` (default `1920×1080`) so compositions stay consistent across window sizes.
- **Localized subtitles**: Reference `@lang:<key>` in subtitle `text` or `meta.description` to load translations from `<gameDir>/immersive_cinematics/resource/lang/<locale>.json` (falling back to `en_us`, then the raw key).
- **Video and extended audio**: Place `ffmpeg` and `ffprobe` in `<gameDir>/ffmpeg/` to play MP4/WebM/MKV video overlays and transcode non-OGG audio files into a cached Vorbis stream.
- **Camera audio listener**: Set `meta.listener` to `camera` so world sounds and relative audio tracks follow the camera's position and orientation under vanilla distance attenuation.

### Server-side triggers, clip rules, and playback control

- **27 built-in triggers plus `judgment`**: Evaluate conditions on the server with nestable `all_of` / `any` combinators (up to 8 levels deep), `delay`, `repeatable`, `on_enter`, `exit_buffer`, `poll_interval`, `continuity` (`sweep`, `dwell`, `window`), and `requires` script prerequisites. Persistent per-player trigger facts save to `<world>/immersive_cinematics/trigger_state/<uuid>.snbt`.
- **Reactive clip rules (`rules`)**: Attach `if` and `until` rules (with `once`, `cooldown`, `dwell`, and `timeout`) to trigger `camera_set`, `overlay_set`, `adjust_set`, `goto_clip`, `pause`, `resume`, `exit`, `play_sound`, and rate-limited, permission-capped `emit_command` actions mid-scene.
- **Playback coordination**: Control cross-script overlap with `meta.play_mode` (`parallel`, `exclusive`, `interruptible`) and a priority queue. Players can hold **C** to vote to skip or press **Ctrl+P** to force-quit; scripts can block input and mob AI, freeze on single-player pause, and toggle 15 canonical `meta.screen_layers` HUD layers identically on Forge and Fabric.

<details>
<summary>Expand list of 27 built-in trigger types</summary>

`login` · `advancement` · `xp` · `observation` · `inventory` · `location` · `biome` · `dimension_change` · `dimension` · `structure` · `entity_kill` · `entity_interact` · `block_interact` · `item_on_interact` · `item_craft` · `item_use` · `item_consume` · `item_release` · `item_instant_use` · `item_use_interrupt` · `item_pickup` · `item_drop` · `gamestage` · `death` · `facing` · `all_of` · `any` (plus the extensible third-party `judgment` type).

</details>

## Requirements

- **Minecraft**: `1.20.1`
- **Java**: `17` or newer
- **Mod loaders**:
  - **Forge**: `47.x` or newer (built against `47.4.16`, no extra required mods)
  - **Fabric**: Fabric Loader `0.16.10` or newer with **Fabric API** (`0.92.9+1.20.1` or compatible)
- **Multiplayer**: Required on both client and server.
- **Optional FFmpeg**: If your scripts use MP4/WebM/MKV video overlays, non-OGG audio formats, or H.264 editor preview streaming, place `ffmpeg.exe` and `ffprobe.exe` (or platform binaries) directly in `<gameDir>/ffmpeg/`. The mod does not read system `PATH`.
- **Build toolchain** (source builds only): JDK `17` and Node.js `20` or newer to run `scripts/build-target.mjs`.

## Installation and building

### Install from a release

1. Download the `1.20.1` jar for your loader (`ImmersiveCinematics-forge-1.20.1-0.4.0.jar` or `ImmersiveCinematics-fabric-1.20.1-0.4.0.jar`) from [GitHub Releases](https://github.com/SanZiNEO/ImmersiveCinematics/releases), [Modrinth](https://modrinth.com/mod/immersivecinematics), or [CurseForge](https://www.curseforge.com/minecraft/mc-mods/immersive-cinematics).
2. Place the jar in `mods/` on both client and server. If you use Fabric, install Fabric API alongside it.
3. Launch the game once to initialize directories, then place scripts in `<gameDir>/immersive_cinematics/scripts/` and media or language files in `<gameDir>/immersive_cinematics/resource/`.

> **Upgrading from `0.3.5`**: Version `0.4.0` removes legacy fields (`position.up_axis`, `position.relative_origin`, the `look_at_target` object form, `meta.version`, and `timeline.total_duration`). Run `/icinematics validate <script>` after upgrading to list every field that needs updating, and refer to [`docs/SCRIPT_FORMAT.md`](docs/SCRIPT_FORMAT.md).

### Build from source

Builds are driven by [`targets.json`](targets.json) and [`scripts/build-target.mjs`](scripts/build-target.mjs). With JDK 17 and Node.js 20+ installed, run:

```text
git clone https://github.com/SanZiNEO/ImmersiveCinematics.git
cd ImmersiveCinematics
node scripts/build-target.mjs --list
node scripts/build-target.mjs all
```

If your default `JAVA_HOME` is not JDK 17, set `JAVA_HOME_17` (or `JAVA_HOME`) to your JDK 17 path first. All primary jars are collected into `dist/`:

- `dist/ImmersiveCinematics-api-0.4.0.jar` (zero-MC contract artifact)
- `dist/ImmersiveCinematics-core-0.4.0.jar` (zero-MC core artifact)
- `dist/ImmersiveCinematics-forge-1.20.1-0.4.0.jar` (Forge 1.20.1 mod jar)
- `dist/ImmersiveCinematics-fabric-1.20.1-0.4.0.jar` (Fabric 1.20.1 mod jar)

You can also build individual layers or launch a target dev client directly:

```text
# Build pure Java :api and :core only
node scripts/build-target.mjs core

# Build a single loader target
node scripts/build-target.mjs forge-1.20.1
node scripts/build-target.mjs fabric-1.20.1

# Launch a dev client from a target project (example: Fabric 1.20.1)
cd targets/fabric-1.20.1
./gradlew runClient
```

## Quick start

Save the following minimal script to `<gameDir>/immersive_cinematics/scripts/welcome.json`:

```json
{
  "meta": {
    "id": "welcome",
    "name": "Welcome",
    "author": "Your Name",
    "triggers": [
      { "id": "on_login", "type": "login", "delay": 1.0, "conditions": {} }
    ]
  },
  "timeline": {
    "tracks": [
      {
        "type": "CAMERA",
        "clips": [
          {
            "start_time": 0.0,
            "duration": 6.0,
            "objects": {
              "position.x": { "keyframes": [ { "time": 0.0, "value": 5 }, { "time": 6.0, "value": 0 } ] },
              "position.y": { "value": 2 },
              "position.z": { "keyframes": [ { "time": 0.0, "value": 3 }, { "time": 6.0, "value": -5 } ] },
              "yaw":        { "keyframes": [ { "time": 0.0, "value": 90 }, { "time": 6.0, "value": 0 } ] },
              "pitch":      { "keyframes": [ { "time": 0.0, "value": 5 }, { "time": 6.0, "value": 10 } ] }
            }
          }
        ]
      }
    ]
  }
}
```

In game, reload, validate, and play the script:

```text
/icinematics reload
/icinematics validate welcome
/icinematics play welcome
```

Expected result: `/icinematics validate welcome` reports zero errors, `/icinematics play welcome` glides the camera from relative offset `(5, 2, 3)` to `(0, 2, -5)` over six seconds, and logging into the world triggers the same shot after one second. Browse [`cinematics/`](cinematics/) for larger showcase scripts.

## Visual editor and live preview

For timeline authoring instead of hand-editing JSON, pair the mod with the companion repository [ImmersiveCinematicsEditor](https://github.com/SanZiNEO/ImmersiveCinematicsEditor). The main mod jar does not bundle editor UI; the companion repository ships two hosts built from one shared WebUI codebase:

- **Standalone desktop WebUI editor (recommended)**: A Windows desktop application. Press **F6** in game to start the mod's loopback-only WebSocket preview service (`127.0.0.1:8765`, protected by an Origin allowlist and per-session token) for live 1920×1080 60 fps streaming (H.264 with FFmpeg, RGBA fallback otherwise), frame-accurate clock sync, entity/registry queries, revision-checked script pushes, and **F7** flight framing.
- **Optional in-game WebView2 editor addon**: Available for ApricityUI-supported Minecraft versions (currently Forge 1.20.1, requiring Windows x64 and WebView2 Runtime). It plugs into the main mod's in-process `EditorHostApi` / `EditorCarrier` contract; if omitted or unsupported on your platform, use the standalone desktop app instead.

During live preview, `EVENT` commands run with the current player's permission level rather than the server level 4 used during normal playback.

## Commands and keybindings

### Server commands

Script paths are relative to `immersive_cinematics/scripts/` using `/` separators (`.json` optional). The `stop` command also accepts a script's `meta.id`.

| Command | Permission | Description |
|---|---|---|
| `/icinematics play <script> [players]` | op 2 | Play a script for yourself or matching players (`@a`, `@p`, or names). |
| `/icinematics stop [script] [players]` | 0 | Stop a specific script or all active cutscenes. |
| `/icinematics reload` | op 2 | Reload scripts from disk and rebuild server triggers. |
| `/icinematics validate <script>` | op 2 | Static-validate a script and report all format and reference issues at once. |

### Client commands

| Command | Description |
|---|---|
| `/icinematics_export_schema` | Export the active script schema to `<gameDir>/immersive_cinematics/exports/schema.json`. |

### Keybindings

| Key | Action |
|---|---|
| Hold **C** | Cast a skip vote during playback (duration controlled by `skipHoldThresholdMs`). |
| **Ctrl+P** | Force-quit active cutscenes immediately. |
| **F6** | Open the editor entry point (starts the loopback WebSocket service and preview screen when no in-game addon is installed). |
| **F7** | Exit flight framing mode. |
| **=** / **-** | Adjust FOV during flight framing. |
| **]** / **[** | Adjust zoom during flight framing. |
| **Q** / **E** | Roll camera left or right during flight framing. |
| **R** / **C** | Switch flight mode or reset optics (FOV, zoom, and roll). |

## Configuration

Edit common settings in the in-game config screen (Forge Mods list config button or Fabric Pause menu button), or edit the config file directly:

- **Forge**: `config/immersive_cinematics-common.toml`
- **Fabric**: `config/immersive_cinematics.json`

| Option | Default | Description |
|---|---|---|
| `editorEnabled` | `true` | Client master switch for editor keybindings, local preview server, and frame capture. |
| `skipHoldThresholdMs` | `3000` | Hold duration in milliseconds to cast a skip vote (`500`–`10000`). |
| `showSkipHud` | `true` | Display the skip prompt HUD during playback. |
| `skipVoteRatio` | `100` | Percentage of viewers required to skip in multiplayer (`10`–`100`). |
| `skipHudX` / `skipHudY` | `95` / `90` | Screen center percentage (`0`–`100`) for the skip hold indicator. |
| `voteHudX` / `voteHudY` | `50` / `90` | Screen center percentage (`0`–`100`) for the skip vote counter. |
| `ruleCommandPermissionLevel` | `2` | Maximum permission level (`0`–`4`) for rule `emit_command` actions (cannot be raised by scripts). |
| `cameraCenterReportInterval` | `5` | Interval in ticks for reporting the virtual camera chunk-loading center. |
| `triggerPollIntervalLocation` | `20` | Default poll interval in ticks for `location` triggers. |
| `triggerPollIntervalBiome` | `40` | Default poll interval in ticks for `biome` triggers. |
| `triggerPollIntervalInventory` | `20` | Default poll interval in ticks for `inventory` triggers. |
| `triggerPollIntervalStructure` | `20` | Default poll interval in ticks for `structure` triggers. |
| `triggerPollIntervalGamestage` | `20` | Default poll interval in ticks for `gamestage` triggers. |
| `debugLogging` | `false` | Enable verbose debug logging. |

## Documentation and developer API

### Guides

| Document | Contents |
|---|---|
| [`docs/SCRIPT_FORMAT.md`](docs/SCRIPT_FORMAT.md) | Complete `objects` script format specification, field defaults, and removed-field table. |
| [`docs/TRIGGER_TYPES.md`](docs/TRIGGER_TYPES.md) | Parameter reference for all 27 built-in triggers, `judgment`, continuity, and prerequisites. |
| [`docs/AI_SCRIPTING_GUIDE.md`](docs/AI_SCRIPTING_GUIDE.md) | Practical authoring checklist and common pitfalls for automated or AI script generation. |
| [`docs/LUT_WORKFLOW.md`](docs/LUT_WORKFLOW.md) | Frame capture, DaVinci Resolve grading, and `.cube` 3D LUT export workflow. |
| [`docs/multi-version-architecture.md`](docs/multi-version-architecture.md) | Dual-maintenance-line (`main` Java 17 + `legacy-java8` Java 8) multi-version architecture and roadmap. |
| [`docs/modules/README.md`](docs/modules/README.md) | Module-by-module internal capability index and source map. |

### Modder API

The `api/` module ships zero-Minecraft Java 8-compatible contracts (on the `legacy-java8` branch) backed by four extension surfaces:

- **Playback and observation (`PlaybackApi` / `ServerPlaybackApi`)**: Trigger and dispatch scripts from the server with `ServerPlaybackApi`. On the client, call `play(scriptId, instanceId)`, start local JSON directly via `playJson(scriptJson, instanceId)`, register custom local script sources with `registerScriptProvider(ClientScriptProvider)`, or subscribe to all playback lifecycle events (including editor previews) via `registerObserver(PlaybackObserver)`.
- **Core SPI (`ImmersiveCinematicsApi`)**: Register custom track schemas and players (`TrackSchema` / `TrackPlayer`), path curves, math models, server-side trigger judgments (`Judgment`), base camera providers (`BaseCameraProvider`), and camera modifiers (`CameraModifier`).
- **Server facts (`ServerFactsApi`)**: Read and write persistent per-player trigger and playback history facts.
- **Editor carrier contracts (`api/editor/*`)**: `EditorHostApi`, `EditorSessionApi`, `EditorFrameSource`, and `EditorCarrier` for external or in-process editor integrations.

## Compatibility

| Area | Status and notes |
|---|---|
| Forge & Fabric | Built from shared `api/`, `core/`, and `runtimes/mc-1.20.1/` layers; playback behavior and `screen_layers` match across both loaders. |
| 1.12.2 Forge (`legacy-java8`) | Maintained on the `legacy-java8` line with Java 8 shared `api/` and `core/`; `main` stays on Java 17 and does not carry the 1.12.2 target. |
| Sodium / Rubidium / Embeddium | Single-, multi-camera, and cross-dimension sequences are all rendered through the optimization mod's own pipeline; cross-dimension camera lanes are only skipped under **Fabulous** graphics. |
| Iris / Oculus shaders | Per-lane shader state and temporal histories are isolated, and switching shader packs does not require restarting the game. |
| Single-player pause | Playback clocks pause automatically when the game pauses and resume seamlessly. |

## Project structure

```text
ImmersiveCinematics/
├── api/                     Java 8-compatible zero-MC contracts (SPI, playback, and editor interfaces; legacy-java8 baseline)
├── core/                    Java 8-compatible zero-MC logic (math, transitions, script models, schemas, continuity)
├── runtimes/
│   ├── mc-1.12/             MC 1.12.2 runtime (camera, rendering, Mixins, triggers, media, preview server)
│   ├── mc-1.20.1/           MC 1.20.1 runtime (camera, rendering, Mixins, triggers, media, preview server)
│   └── mc-1.21.1/           MC 1.21.1 runtime (camera, rendering, Mixins, triggers, media, preview server)
├── targets/
│   ├── forge-1.12.2/        Standalone Forge 1.12.2 Gradle project (entrypoint, network, config, HUD adapter)
│   ├── forge-1.20.1/        Standalone Forge 1.20.1 Gradle project (entrypoint, network, config, HUD adapter)
│   ├── fabric-1.20.1/       Standalone Fabric 1.20.1 Gradle project (entrypoint, network, config, HUD adapter)
│   ├── neoforge-1.21.1/     Standalone NeoForge 1.21.1 Gradle project (entrypoint, network, config, HUD adapter)
│   └── fabric-1.21.1/       Standalone Fabric 1.21.1 Gradle project (entrypoint, network, config, HUD adapter)
├── targets.json             Target build matrix (loader, Minecraft version, JDK, enabled status)
├── scripts/                 Unified build dispatcher (build-target.mjs collects primary jars into dist/)
├── docs/                    Script manual, trigger reference, AI guide, LUT workflow, architecture, and module docs
├── cinematics/              Showcase scripts, test fixtures, and sample audio assets
└── tools/                   Internal developer test harness (not bundled in mod jars)
```

## Troubleshooting

| Issue | Cause | Fix |
|---|---|---|
| Video overlays do not render, non-OGG audio fails, or preview falls back to RGBA | FFmpeg binaries are missing from `<gameDir>/ffmpeg/`. | Place `ffmpeg.exe` and `ffprobe.exe` (or platform equivalents) directly in `<gameDir>/ffmpeg/`. |
| Cross-dimension camera lane appears blank or is skipped | Minecraft graphics mode is set to **Fabulous**, or the target dimension is not ready yet. | Switch graphics from **Fabulous** to **Fancy**; if the target dimension is not ready, wait for it to finish loading. |
| Scripts from `0.3.5` fail to load after upgrading | Script contains removed fields (`position.up_axis`, `position.relative_origin`, `look_at_target` object form, `meta.version`, or `timeline.total_duration`). | Run `/icinematics validate <script>` to see every offending field and update it per [`docs/SCRIPT_FORMAT.md`](docs/SCRIPT_FORMAT.md). |
| Pressing **F6** does nothing | `editorEnabled` is set to `false`, or the 500 ms reopen cooldown is active. | Enable `editorEnabled` in the config screen or file, and wait half a second after closing the preview screen. |
| `emit_command` rule action fails with insufficient permissions | Rule commands are capped by `ruleCommandPermissionLevel` (default `2`). | Raise `ruleCommandPermissionLevel` in server config, or use an `EVENT` track for level 4 commands. |

## Links and support

- [Companion editor repository (desktop WebUI and in-game addon)](https://github.com/SanZiNEO/ImmersiveCinematicsEditor)
- [Changelog](CHANGELOG.md)
- [Issue tracker](https://github.com/SanZiNEO/ImmersiveCinematics/issues)

## Contributing

1. Fork the repository and create a feature branch from `main`.
2. Verify your changes locally with `node scripts/build-target.mjs all` so `:api`, `:core`, Forge 1.20.1, and Fabric 1.20.1 all build cleanly.
3. Open a pull request describing the change, scope, and how you tested it in game.
4. For large architectural, API, or script-format changes, open an issue first to align on the contract.

## License

MIT License. See [`LICENSE`](LICENSE).
