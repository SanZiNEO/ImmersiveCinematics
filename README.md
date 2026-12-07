# ImmersiveCinematics

[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Minecraft](https://img.shields.io/badge/Minecraft-1.20.1-green.svg)](https://www.minecraft.net/)
[![Loaders](https://img.shields.io/badge/loaders-Forge%20%7C%20Fabric-orange.svg)](https://github.com/SanZiNEO/ImmersiveCinematics/releases)

[中文文档](README_CN.md)

Create script-driven cutscenes for Minecraft 1.20.1 modpacks without command blocks or redstone. Define multi-camera shots, letterbox bars, color grading, overlays, spatial audio, server commands, and interactive clip rules in JSON files, then let server-side triggers play them for matching players across Forge and Fabric.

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
  <em>Dimension change trigger launching a scripted flythrough upon entering the End.</em>
</p>

<p align="center">
  <img src="docs/media/end-multicamera.gif" alt="Multi-camera cutscene in the End showing the Ender Dragon and an Enderman in picture-in-picture views before cutting to a tower flythrough" width="720" />
  <br />
  <em>Multi-camera compositing with picture-in-picture lanes cutting into a main flythrough.</em>
</p>

---

## Contents

- [Features](#features)
- [Requirements](#requirements)
- [Installation](#installation)
- [Quick start](#quick-start)
- [Commands and keybindings](#commands-and-keybindings)
- [Configuration](#configuration)
- [Editor and live preview](#editor-and-live-preview)
- [Compatibility](#compatibility)
- [Project structure](#project-structure)
- [Building and testing](#building-and-testing)
- [Troubleshooting](#troubleshooting)
- [Links and support](#links-and-support)
- [Contributing](#contributing)
- [License](#license)

## Features

### Scripts and tracks

Each cutscene lives in a single JSON file with six top-level sections: `meta`, `timeline`, `clips`, `rules`, `rule_bindings`, and `paths`. There is no format version number; unrecognized fields fail validation immediately.

ImmersiveCinematics defines seven track types (plus a `TrackRegistry` extension point for other mods):

| Track | Purpose |
|---|---|
| `CAMERA` | Camera position, rotation, optics, per-lane compositing, and per-lane color grading. Each track produces an independent picture lane. |
| `LETTERBOX` | Widescreen bars with keyframed `aspect_ratio` and `opacity`. |
| `OVERLAY` | Solid, gradient, masked, and blended color fades; PNG/GIF/JPG images; MP4/WebM/MKV video layers; and localized subtitles. |
| `AUDIO` | Vanilla sound events or local audio files (`ogg`, `wav`, `mp3`, `aac`, `flac`, `m4a`, `opus`, `wma`, `oga`, `ogx`) played through the vanilla sound engine. |
| `EVENT` | Server-side commands executed at scheduled times, supporting `&&` chains at permission level 4. |
| `MOD_EVENT` | Reserved track format for third-party mod consumers. The built-in driver is currently a placeholder and triggers no built-in effects. |
| `ADJUST` | Master color grading applied across the final composited picture. |

Clips on the same track can overlap, with later clips drawing on top. Individual clips support `repeat` and `pingpong` looping, while script-level macro loops use `repeat`. Scripts finish when all clips and finite loops complete rather than relying on a fixed `total_duration` field.

Scripts load recursively from `<gameDir>/immersive_cinematics/scripts/` (up to five directories deep, `/`-separated paths, `.json` optional). Visual assets, audio files, `.cube` LUTs, and translation files load from `<gameDir>/immersive_cinematics/resource/`.

### Camera and motion

- **Six keyframe channels**: `position`, `yaw`, `pitch`, `roll`, `fov`, and `zoom`, with metadata-driven `LINEAR`, `ANGLE`, `GEOMETRIC`, and `STEP` interpolation.
- **Eleven path curve types**: `linear`, `bezier`, `rational_bezier`, `arc`, `ellipse`, `bspline`, `nurbs`, `catmull_rom`, `hermite`, `clothoid`, and `fourier`, with arc-length parameterization so movement speed stays consistent through curves.
- **Eleven motion models**: `linear`, `smoothstep`, `ease_in`, `ease_out`, `ease_in_out`, `cubic_bezier`, `exponential_smooth`, `spring`, and `inertia`, composable via `chain` and `blend` (up to 8 levels deep and 32 nodes per definition).
- **Unified point sources and offsets**: Anchor positions, basis vectors, or line-of-sight endpoints to the player, fixed coordinates, the nearest matching block (`block:<id>[:<radius>]`), entity selectors (`@…` / `uuid:…`), or structures, in either `live` (per-frame) or `snapshot` (frozen on first resolution) mode.
- **Look-at targets and axis locks**: Aim at players, entities (with `look_at_part` bounding-box percentage targeting), coordinates, blocks, or structures, or pin individual axes with `yaw_lock` and `pitch_lock`.
- **Entity selectors**: Support `@a`, `@p`, `@r`, and `@e[…]` with `type=` and NBT filters, configurable refresh intervals, alive-target switching policies, anchors (`camera`, `player`, `target`, `origin`), and per-call-site overrides.
- **Modifiers and transitions**: Layer non-destructive channel patches (`add`, `multiply`, `replace`) on the main camera by priority or bypass them with `suppress_modifiers`. Transition between shots with `cut` or `morph`, per-channel `transition_params` (`blend`, `hold`, `cut`), `transition_curve`, `transition_interrupt`, and `meta.camera_handoff`.
- **Handheld shake**: Four deterministic noise models (`perlin`, `perlin_axis`, `sine`, and `trauma`).

### Multi-camera compositing and cross-dimension lanes

Every `CAMERA` track renders into its own lane. You can composite multiple lanes into split-screen or picture-in-picture layouts using per-lane `opacity`, `source` and `dest` rectangles, and rectangular or circular wipe masks (`mask_shape`).

A `CAMERA` clip can also declare a `dimension` to render another dimension's terrain and initial entities in a secondary lane without teleporting the player.

### Color grading

Apply color grading to the entire frame on an `ADJUST` track or to an individual camera lane on a `CAMERA` clip. Every grading parameter is keyframeable:

- Exposure, contrast, highlights, shadows, white point, black point, saturation, vibrance, temperature, tint, grayscale, and invert.
- Per-channel RGB gains and a 3×3 RGB channel mixer (`mix_rr` through `mix_bb`).
- Full HSL controls, RGB composite curves, per-channel R/G/B curves, six DaVinci-style hue/luminance/saturation curves (`hv_h`, `hv_s`, `hv_l`, `lv_s`, `sv_s`, `sv_l`), and six-band hue/saturation trim.
- Lift, Gamma, and Gain color wheels (`lift_r` through `gain_b`).
- `.cube` 3D LUTs with `lut_strength` and `lut_input_gamma` input-domain adaptation.
- `ADJUST` blend modes (`normal`, `multiply`, `screen`, `soft_light`, `overlay`) with keyframed `blend_amount`.

### Overlays, subtitles, and audio

- **Resolution-independent layout**: Positioning scales against `meta.base_resolution` (default `1920×1080`) so compositions stay aligned across window sizes.
- **Localized subtitles**: Reference `@lang:<key>` in subtitle text or `meta.description` to pull translations from `<gameDir>/immersive_cinematics/resource/lang/<locale>.json` (falling back to `en_us`, then the raw key).
- **Video and extended audio**: Place `ffmpeg` and `ffprobe` in `<gameDir>/ffmpeg/` to enable MP4/WebM/MKV overlay playback and automatic Vorbis transcoding/caching for non-OGG audio formats. Audio streams smoothly from the Vorbis cache instead of buffering full uncompressed PCM.
- **Camera audio listener**: Set `meta.listener` to `camera` so footsteps, mobs, and ambient sounds follow the camera's position and orientation using vanilla distance attenuation rules.

### Triggers and clip rules

Triggers run on the server and include **27 built-in types** plus an extensible `judgment` entry point for other mods:

`login` · `advancement` · `xp` · `observation` · `inventory` · `location` · `biome` · `dimension_change` · `dimension` · `structure` · `entity_kill` · `entity_interact` · `block_interact` · `item_on_interact` · `item_craft` · `item_use` · `item_consume` · `item_release` · `item_instant_use` · `item_use_interrupt` · `item_pickup` · `item_drop` · `gamestage` · `death` · `facing` · `all_of` · `any` (plus `judgment`)

- Combine conditions with nestable `all_of` and `any` groups up to eight levels deep.
- Configure `delay`, `repeatable`, `on_enter`, `exit_buffer`, `poll_interval` (trigger → script → type default fallback), `continuity` (`sweep`, `dwell`, `window`), and `requires` prerequisites (`script_started`, `script_completed`, `script_played`, or mod-registered checks).
- Per-player persistent trigger facts save on the server in `<world>/immersive_cinematics/trigger_state/<uuid>.snbt`.
- Attach reactive `rules` (`if` and `until` conditions with `once`, `cooldown`, `dwell`, and `timeout`) to trigger mid-scene actions: `camera_set`, `overlay_set`, `adjust_set`, `goto_clip`, `pause`, `resume`, `exit`, `play_sound`, and `emit_command` (rate-limited, audited, and capped by `ruleCommandPermissionLevel`).

### Playback control and world loading

- **Concurrency and queueing**: `meta.play_mode` selects `parallel` (default), `exclusive` (queues incoming scripts), or `interruptible` (yields to newcomers). `meta.interruptible` (default `true`) governs re-triggers of the same script. Queued scripts resume in descending `priority` order, then FIFO.
- **Player experience**: Configurable hold-to-skip (**C**), multiplayer skip voting, emergency force-quit (**Ctrl+P**), input and mob-AI blocking, pause-aware playback, and 15 canonical `meta.screen_layers` toggles that behave identically on Forge and Fabric.
- **Virtual camera world loading**: When a `CAMERA` track moves away from the player, the server updates vanilla chunk tracking around a virtual camera center without moving the player or spawning a fake player, then restores player-centered tracking when the cutscene ends.

## Requirements

- **Minecraft**: `1.20.1`
- **Java**: `17` or newer
- **Mod loader**:
  - **Forge**: `47.x` or newer (tested against `47.4.16`, no extra required mod dependencies)
  - **Fabric**: Fabric Loader `0.16.10` or newer and **Fabric API** (`0.92.9+1.20.1` or compatible)
- **Multiplayer**: Install the mod on both the client and the server.
- **Optional FFmpeg**: Required only for MP4/WebM/MKV video overlays, non-OGG audio files, and H.264 live editor preview streaming. Put `ffmpeg.exe` and `ffprobe.exe` (or platform binaries) directly in `<gameDir>/ffmpeg/`. ImmersiveCinematics does not read `PATH`.

## Installation

### Install from release

1. Download the `1.20.1` jar matching your loader from [GitHub Releases](https://github.com/SanZiNEO/ImmersiveCinematics/releases), [Modrinth](https://modrinth.com/mod/immersivecinematics), or [CurseForge](https://www.curseforge.com/minecraft/mc-mods/immersive-cinematics).
2. Place the jar in your `mods/` folder on both client and server. If you use Fabric, also install Fabric API.
3. Launch Minecraft once, then place your JSON scripts in `<gameDir>/immersive_cinematics/scripts/` and media assets in `<gameDir>/immersive_cinematics/resource/`.

### Build from source

Requires JDK 17.

```text
git clone https://github.com/SanZiNEO/ImmersiveCinematics.git
cd ImmersiveCinematics
./gradlew build
```

Built jars appear in `fabric/build/libs/` and `forge/build/libs/`.

## Quick start

Save the following minimal script as `<gameDir>/immersive_cinematics/scripts/welcome.json`:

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

In game, reload scripts, validate the file, and test playback:

```text
/icinematics reload
/icinematics validate welcome
/icinematics play welcome
```

Expected result: `/icinematics validate welcome` reports zero errors, and `/icinematics play welcome` glides the camera over six seconds from offset `(5, 2, 3)` to `(0, 2, -5)` relative to your position. The same cutscene also triggers automatically one second after joining the world.

You can browse sample showcase scripts and fixtures in [`cinematics/`](cinematics/).

## Commands and keybindings

### Server commands

Script paths are relative to `immersive_cinematics/scripts/`, and the `.json` suffix is optional.

| Command | Permission | Description |
|---|---|---|
| `/icinematics play <script> [players]` | op 2 | Play a script for yourself or matching targets (`@a`, `@p`, player names). |
| `/icinematics stop [script] [players]` | 0 | Stop playback. Omit `<script>` to stop all active cutscenes. |
| `/icinematics reload` | op 2 | Reload all scripts from disk and rebuild server triggers. |
| `/icinematics validate <script>` | op 2 | Static-validate a script and report every schema or reference issue at once. |

### Client commands

| Command | Description |
|---|---|
| `/icinematics_export_schema` | Export the active script schema JSON to `<gameDir>/immersive_cinematics/exports/schema.json`. |

### Keybindings

| Key | Action |
|---|---|
| **C** (hold) | Cast a skip vote during playback (hold duration controlled by `skipHoldThresholdMs`). |
| **Ctrl+P** | Force-quit active cutscene playback. |
| **F6** | Start the local editor WebSocket service and open the preview screen. |
| **F7** | Exit flight framing mode. |
| **=** / **-** | Adjust FOV in flight mode. |
| **]** / **[** | Adjust zoom in flight mode. |
| **Q** / **E** | Roll left or right in flight mode. |
| **R** / **C** | Toggle flight mode options or reset optics (FOV, zoom, roll) in flight mode. |

## Configuration

Settings can be edited in the in-game config screen (Forge mod list config button or Fabric pause-menu button) or directly in the config file:

- **Forge**: `config/immersive_cinematics-common.toml`
- **Fabric**: `config/immersive_cinematics.json`

| Key | Default | Description |
|---|---|---|
| `editorEnabled` | `true` | Client master switch for the local editor service, keybindings, and frame capture. |
| `skipHoldThresholdMs` | `3000` | Hold duration in milliseconds (`500`–`10000`) to cast a skip vote. |
| `showSkipHud` | `true` | Show the skip prompt HUD during cutscenes. |
| `skipVoteRatio` | `100` | Percentage (`10`–`100`) of watching players required to skip a multiplayer cutscene. |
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

## Editor and live preview

If you prefer visual timeline authoring over hand-editing JSON, use the separate desktop editor at [ImmersiveCinematicsEditor](https://github.com/SanZiNEO/ImmersiveCinematicsEditor). The desktop app is maintained and distributed independently from this mod repository.

On the mod side, pressing **F6** in game opens the preview screen and starts a loopback-only WebSocket service (`127.0.0.1:8765`, protected by an Origin allowlist and per-session token). The mod streams a 1920×1080 at 60 fps live preview (H.264 when FFmpeg is present, falling back to RGBA otherwise), syncs editor playback clocks and frame stepping, exposes registry snapshots and nearby entity queries, applies revision-checked script pushes, and supports **F7** flight framing. During preview, `EVENT` commands run with the current player's own permission level rather than the dedicated server level 4 used in normal playback.

The legacy in-game Java editor has been removed; in-game editor mode (`EditorMode.INGAME`) is currently only a reserved extension point and has no built-in UI in this repository.

## Compatibility

| Area | Status and notes |
|---|---|
| Forge & Fabric | Built from one shared `common` codebase; gameplay behavior and `screen_layers` match across both loaders. |
| Sodium / Rubidium / Embeddium | Supported for standard single- and multi-camera cutscenes. Cross-dimension camera lanes are not supported on Sodium-family renderers and are skipped under **Fabulous** graphics. |
| Iris / Oculus shaders | Per-lane shader state and temporal histories are isolated, and switching shader packs does not require restarting the game. |
| Game pause | Playback pauses automatically when single-player is paused. |

## Project structure

```text
ImmersiveCinematics/
├── common/      Shared runtime, camera, triggers, script schema, audio/video, and local preview server
├── fabric/      Fabric 1.20.1 entrypoint, networking, rendering adapters, and config provider
├── forge/       Forge 1.20.1 entrypoint, networking, rendering adapters, config provider, and unit tests
├── docs/        Script format reference, trigger reference, AI scripting guide, and media assets
├── cinematics/  Example showcase scripts, test fixtures, sample audio, and .cube LUTs
└── tools/       Internal developer test harness (Windows 11 CLI / MCP tooling, not shipped in mod jars)
```

## Building and testing

Build both loaders:

```text
./gradlew build
```

Build a single loader:

```text
./gradlew :fabric:build
./gradlew :forge:build
```

Run unit tests:

```text
./gradlew :forge:test
```

Output jars are written to `fabric/build/libs/` and `forge/build/libs/`.

## Troubleshooting

| Issue | Cause | Fix |
|---|---|---|
| Video overlays do not render, non-OGG audio fails, or preview falls back to RGBA | FFmpeg binaries are missing from `<gameDir>/ffmpeg/`. | Place `ffmpeg.exe` and `ffprobe.exe` (or platform equivalents) directly in `<gameDir>/ffmpeg/`. |
| Cross-dimension camera lane appears blank or is skipped | Renderer is Sodium/Rubidium/Embeddium or Minecraft graphics mode is set to **Fabulous**. | Switch graphics from **Fabulous** to **Fancy**, or keep cross-dimension lanes off Sodium-family renderers. |
| Script does not load or fails silently | Unknown field name or schema error in the JSON file. | Run `/icinematics validate <script>` to list every error and field path at once. |
| Pressing **F6** does nothing | `editorEnabled` is set to `false` in config, or the 500 ms reopen cooldown is active. | Enable `editorEnabled` in the config screen or config file and wait half a second after closing the preview screen. |
| `emit_command` rule action fails with insufficient permissions | Rule commands are capped by `ruleCommandPermissionLevel` (default `2`). | Raise `ruleCommandPermissionLevel` in server config or use an `EVENT` track for level 4 commands. |

## Links and support

- [Standalone desktop editor](https://github.com/SanZiNEO/ImmersiveCinematicsEditor)
- [Issue tracker](https://github.com/SanZiNEO/ImmersiveCinematics/issues)

## Contributing

1. Fork the repository and create a feature branch.
2. Make your changes and verify them with `./gradlew build` and `./gradlew :forge:test`.
3. Open a pull request describing the change and how you tested it.
4. For large architectural or script-format changes, open an issue first to align on the contract.

## License

MIT License. See [`LICENSE`](LICENSE).
