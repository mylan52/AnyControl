# Any Control

**Automatic Home Assistant entity discovery:** see the [Kobra X / Kobra 4 setup guide](docs/auto-printer-entities.md).

<p align="center">
  <strong>Any Control for Android and Any Slicer for Home Assistant · Anycubic FDM printers</strong><br>
  Prepare 3D models, slice them locally with OrcaSlicer and manage supported printer workflows through Home Assistant.
</p>

<p align="center">
  <a href="README.fr.md">Français</a> · <strong>English</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/platform-Android-3DDC84?logo=android&logoColor=white" alt="Android">
  <img src="https://img.shields.io/badge/Home%20Assistant-OS-41BDF5?logo=homeassistant&logoColor=white" alt="Home Assistant OS">
  <img src="https://img.shields.io/badge/slicer-OrcaSlicer-orange" alt="OrcaSlicer">
  <img src="https://img.shields.io/badge/license-PolyForm%20Noncommercial-blue" alt="PolyForm Noncommercial">
</p>

[![Add the repository to Home Assistant](https://my.home-assistant.io/badges/supervisor_add_addon_repository.svg)](https://my.home-assistant.io/redirect/supervisor_add_addon_repository/?repository_url=https%3A%2F%2Fgithub.com%2Fmylan52%2FAnyControl)

> **Latest alpha pair:** [Any Control 1.7.61-alpha](https://github.com/mylan52/AnyControl/releases/tag/v1.7.61-alpha) and **Any Slicer 0.6.24-alpha**. Install the APK from Releases or check for updates inside the app. The repository has been renamed to AnyControl; its identity, releases and history are unchanged. Existing Home Assistant store installations should keep their current repository entry (the original Git URL redirects); use the new URL for fresh installs. The release tag identifies the Android source; the add-on is distributed from the repository's main branch.
>
> **Current scope:** one Home Assistant connection for all printers, local OrcaSlicer slicing, browser-based workshop, model and G-code previews, and supported printer workflows. Direct Anycubic LAN telemetry remains disabled. Upload and printing capabilities depend on the verified printer and integration; not all models support transfer.

## Contents

1. [Overview](#overview)
2. [Architecture](#architecture)
3. [Features](#features)
4. [Requirements](#requirements)
5. [Installation](#installation)
6. [Configuration and security](#configuration-and-security)
7. [Model preparation](#model-preparation)
8. [Printer workflow and safety](#printer-workflow-and-safety)
9. [Android builds and signing](#android-builds-and-signing)
10. [Tests and limitations](#tests-and-limitations)
11. [Interface preview](#interface-preview)
12. [Repository layout](#repository-layout)
13. [License](#license)

---

## Overview

**Any Control** combines an Android application with **Any Slicer**, a Home Assistant OS add-on. The add-on runs OrcaSlicer locally (including official Anycubic profiles) so that model preparation and slicing can be performed on a Raspberry Pi or another supported Home Assistant OS host.

The repository contains the Android application and the `kobra_slicer/` add-on. The add-on's installation guide, configuration options and API reference are documented in [kobra_slicer/README.md](kobra_slicer/README.md).

## Architecture

| Component | Role |
|---|---|
| Android application | Home Assistant connection, printer profiles, model preparation, slicer interface, local library, G-code preview and supported printer workflows. |
| Any Slicer (`kobra_slicer/`) | Private HTTP API on TCP port `8098`, OrcaSlicer 2.5.4 and Anycubic profiles, including the Kobra X 0.4 mm nozzle profile. |
| Home Assistant integration | Provides registered devices, their entities and supported commands; transfer is conditional on verified compatibility. |
| Private network | The slicer API is intended for a trusted local network or Tailscale. Do not expose port `8098` directly to the Internet. |

## Features

### Android application

- Connects to Home Assistant and the configured slicer service.
- One encrypted Home Assistant URL and token, independent of the selected printer. Switching printer tiles changes only printer data, not the Home Assistant server.
- Up to 12 printer profiles with automatic entity discovery, model/nozzle selection and verified device associations. Existing profiles migrate without retaining separate Home Assistant credentials; ambiguous associations require verification.
- Tap a printer tile to select it; use its gear for edit, discovery and removal. Customize dashboard widgets independently.
- Smart preheating, separate nozzle/bed targets and assisted maintenance are available only when supported by verified Home Assistant entities.
- Since 1.7.57-alpha: open **Manage ACE** on a printer tile or its settings menu. Exact Home Assistant registry-owned units are rediscovered at startup, printer addition/entity detection, app resume and every 30 seconds in the foreground. Management re-reads the registry and states on open/refresh and distinguishes each ACE Pro, ACE 2 Pro and integrated feeder. Available telemetry includes measured temperature, humidity, drying state/remaining time, active slot, spool material/colour/remaining estimate. Supported standard Anycubic Local Control entities expose dryer start/stop, upcoming session setpoints and auto feed when printer idle is verified. Actual HA entity limits and the built-in 35–65 °C (5 °C step), 1–12 h (1 h step) bounds apply; saving setpoints neither starts heat nor changes an active drying session. Explicit confirmation, optional PIN, and fresh ownership/state/limit verification precede each service call. Unknown/ambiguous controls remain blocked; no redirect or automatic command resend. HA state is not independent physical confirmation. Nine targeted JVM tests plus Android unit tests, lint and [CI build](https://github.com/mylan52/AnyControl/actions/runs/52342188751) passed; no physical printer/ACE command was sent in testing. This Android release did not change the add-on.
- Since 1.7.61-alpha: Nozzle unclogging and Remove a forgotten print → Heat bed by filament now list the selected printer/nozzle's exact compatible Any Slicer profiles and confirmed loaded ACE/integrated/external spool materials, marked as loaded and placed first. Empty, restored and unverified slots are excluded; loaded material is not proof of the forgotten print's material. No automatic selection or heating: missing setpoints require the spool manufacturer's value and explicit confirmation; live idle, ownership, heater bounds and cooling checks remain mandatory. Nozzle and bed actions are independent, with no automatic extrusion or removal. 38 targeted JVM tests, [Android tests (including both selectors), lint and build](https://github.com/mylan52/AnyControl/actions/runs/52413568654), signing certificate verified; hardware/phone installation untested. Any Slicer 0.6.24-alpha unchanged; update only the APK.
- Since 1.7.60-alpha: independent cumulative print-hour counters are imported automatically for verified printers in Maintenance, without requiring the user to select each tile or start a print. Home Assistant remains read-only from the app. A native, unambiguous Anycubic lifetime-duration sensor can be used, or an administrator can create the text helper `input_text.any_control_hours_sources` (maximum length 255) containing a JSON mapping from each printer’s exact status sensor to its cumulative numeric helper, for example `{"sensor.printer_a_status":"input_number.printer_a_total_hours"}`. The app verifies the printer ownership, distinct sources and explicit h/min/s units. The greater existing local or HA total is retained; overlapping job-duration deltas are not added to a synchronized source. Unavailable/restored data never erase a counter. Historical hours missing from HA must be calibrated independently before importing; the app does not reconstruct unknown history. 53 targeted JVM tests, [Android tests (including two-profile persistence), lint and build](https://github.com/mylan52/AnyControl/actions/runs/52405957250) and signing certificate verified. Phone installation not tested. Any Slicer remains 0.6.24-alpha.
- Since 1.7.59-alpha: adding, duplicating or changing an unassociated printer automatically reads the central Home Assistant device/entity registries in the background. Pending profiles are retried on startup/resume, successful connection and every 30 seconds in the foreground; delayed entities and accessories are filled without manually selecting each printer. Only a unique eligible Anycubic device with a detected status entity is bound automatically, respecting all saved device/entity claims; ambiguous matches and previously assigned devices are not silently reassigned. Manual detection remains available in each tile settings menu. 49 targeted JVM tests (including delayed registration via a mock WebSocket), [Android tests, lint and build](https://github.com/mylan52/AnyControl/actions/runs/52392540469) and the historical APK signing certificate verified. No physical commands or phone installation performed. Any Slicer remains 0.6.24-alpha; update only the APK.
- Since 1.7.58-alpha: printer tiles switch in place to the Combo image and model subtitle when that specific printer has a verified external ACE. Exact bundled images are used for matching single ACE generations (including Kobra 4 + ACE 2 Pro and Kobra X + ACE 2 Pro); other combinations display the correct standalone printer and accessory illustrations with counts, without claiming an exact bundle photo. An integrated feeder alone, absent/unavailable/restored ACE data or ambiguous association does not establish a Combo. Discovery follows the existing startup, association, resume and 30-second foreground refresh; no saved profile ID, printer selection, connection, slicing profile or controls change. Local 31 targeted JVM tests, Android tests (including in-place two-tile image update), lint, [CI build](https://github.com/mylan52/AnyControl/actions/runs/52381987141) and historical APK signature verified. No physical printer/phone test. Any Slicer remains 0.6.24-alpha; update only the APK.
- Preheat catalog: detected materials from exactly associated ACE/built-in feeder slots and external spool, plus all filament presets compatible with the selected machine/nozzle. The authenticated add-on provides only verified target temperatures and bed type. Unknown or inconsistent values remain unavailable; supervised manual entry requires model limits, live entity limits, idle state and explicit confirmation. No heating occurs merely by choosing a material.
- Forgotten print removal: optional supervised bed-only heating by PLA, PLA+, PETG, TPU or ABS, with explicit confirmation and a separate stop button. Requires a verified idle, cool printer and zero setpoints before heating. Remove only after stopping and fully cooling.
- Imports STL and 3MF models into a private local library with search, filters, thumbnails and history.
- Provides model inspection, measurements, mesh statistics and preparation tools.
- Offers uniform or per-axis scaling, millimetre dimensions, rotations, XYZ offsets, mirroring, duplication, face placement and flattening.
- Provides planar cutting, support painting, insert holes and text embossing/engraving, subject to the limitations below.
- Offers slicer settings for quality, filament, temperatures, layer height, infill, walls, top/bottom layers and supports.
- In 1.7.56-alpha, **By layer** is the default print order and is explicitly sent to a compatible Any Slicer. For original multi-slot 3MF projects, choose original colors (confirm the selected common material) or **Print in one color**. Unsupported capabilities on older modules are disclosed; no silent change of the requested mode. Returned sequence, color mode, filament slots, exact plate and job identity are checked, including recovered jobs and infill comparisons. Locally transformed meshes may lose original color/plate assignments; the app warns accordingly.
- Displays slicing jobs, statistics and multi-plate G-code outputs.
- Original print order per plate, by-object collision warning, verified source color chips and source filament profile labels before slicing; capability and version mismatch diagnostics; cancel only the exact active/queued server job with explicit confirmation and verified cancellation state; compare estimated time and grams for the same exact plates between infill choices. Unknown measurements are not invented. No printer operation is triggered by cancellation.
- Provides a passive G-code viewer with layer navigation, simulation and separate support display.
- Provides G-code export and conditional transfer through a verified compatible integration, with explicit confirmation; unverified targets remain blocked.
- Provides printer status widgets, dark/light themes, tablet layout and optional background notifications.
- Automatic printer camera and camera-light discovery using the exact Home Assistant device association; ambiguous candidates require confirmation.
- Supports configurable Home Assistant camera previews, snapshots, local GIF timelapses and a local gallery.
- Live camera streaming via Home Assistant when the verified printer camera supports it (HLS or multipart MJPEG). Open Camera → Live; HLS may have a short delay, and playback stops when leaving the viewer. Snapshots remain separately identified. Phone playback still needs real-device validation.
- Can optionally use a locally hosted Ollama vision model for informational camera analysis; AI output never controls the printer.
- Keeps local print-event history, temperature samples, estimates and JSON export.
- Includes filament inventory, a local G-code queue, notification preferences, quiet hours and optional PIN protection for sensitive controls.
- Supports encrypted export and restoration of connection profiles and settings.

### Any Slicer add-on

- Runs OrcaSlicer 2.5.4 locally, with 45 validated machine/nozzle combinations across 22 FDM families.
- Web workshop through Home Assistant Ingress: detected-printer list, printer selection, STL/3MF 3D preview, slicing settings, job history and download.
- Since 0.6.24-alpha: the **Printers** tab automatically discovers registered ACE Pro, ACE 2 Pro and integrated multicolour feeders, associates each with its exact Home Assistant printer and refreshes on opening and every 15 seconds while visible. Each unit displays available spool material, colour, remaining estimate, active slot, auto feed and external dryer readings. Registry placeholders without live telemetry remain unconfirmed, conflicting ownership is ignored, and connectivity failure clears the view. Read-only; no printer/ACE controls or new hardware protocol. Local 160 Python tests, 15 JavaScript transfer tests, Chromium Ingress synthetic-registry test (including automatic arrival of a new printer with two ACEs, mobile layout and connection loss), and [ARM64 + browser CI](https://github.com/mylan52/AnyControl/actions/runs/52372662533) passed. Not tested on physical hardware; that add-on update did not require a new APK.
- After slicing: interactive 3D G-code toolpath preview by exact plate and layer, including supports (show/hide), walls, infill, travel and verified tool colors. Also available in history and archives; large previews may be sampled. Read-only visualization, not a physical print validation.
- Original 3MF multi-slot slicing for Kobra X 0.4 mm only: explicit common-material confirmation, retained colors/assignments and purge tower. Real OrcaSlicer tests covered 7 and 19 slots; no mixed-material inference or automatic multi-slot transfer.
- Since 0.6.19-alpha, the web workshop explicitly asks whether to keep the deposited 3MF colors or slice in monochrome with the selected filament. Conversion uses a temporary copy and preserves the original and exact plate selection; unusual material assignments, custom color-change G-code and unsupported formats are refused. OrcaSlicer validated monochrome conversion with 2, 7 and 19 slots, including Kobra X and Kobra 4 0.4 mm.
- 0.6.20-alpha also handles recognized Bambu Studio 2.9.1.70 project settings for single-color slicing, including the P2S three-slot schema. Known foreign hardware/process/filament settings are replaced by the selected Anycubic presets or the pinned OrcaSlicer default. Actual OrcaSlicer Kobra X and Kobra 4 tests used a synthetic three-slot project; ambiguous fields, custom tool changes and post-processing scripts are rejected. The original model is not modified.
- If OrcaSlicer rejects sequential (by-object) printing due to insufficient clearance, choose **Print order → By layer** and slice again. Since 0.6.21-alpha the web workshop automatically selects **By layer** upon import, resume and new model; you can explicitly select project order. The API default for older clients that omit the option remains project order. The by-layer choice modifies only the necessary temporary plate metadata, verifies the G-code order and never disables collision checks. Actual printer compatibility still requires physical review.
- Since 0.6.23-alpha: large monochrome 3MF projects stream geometry in 64 KiB chunks, removing only colour paint. The former 32 MiB per mesh and 96 MiB aggregate geometry limits are removed; the 512 MiB source/expanded project ceiling, configured upload limit, disk and engine limits still apply. Actual Orca slicing of 580,800 painted triangles (52,040,310 XML bytes) on Kobra X and Kobra 4, browser and ARM64 CI passed. No APK update beyond 1.7.56-alpha is required.
- Since 0.6.22-alpha: the web workshop displays each original plate order and ordered source filament chips/labels, reports version/capability mismatch, and compares estimated G-code time/grams per exact plate. Job-scoped cancellation stops the selected queued/running OrcaSlicer process only; canceled outputs do not become downloadable or archived. Real Orca tests canceled an active and queued job while a third completed. The compatible preheat catalog exposes 415 machine/nozzle–filament associations across 45 machine/nozzle combinations (281 verified nozzle targets, 132 bed targets, 101 both; missing/conflicting data remains null).
- Optional persistent G-code archive under `/share/kobra_slicer/archives`; ordinary inactive jobs expire after 14 days.
- Existing installations keep the slug `kobra_x_slicer`, port and data when the displayed name changes to Any Slicer.
- Imports STL and 3MF files and exposes available process and filament profiles.
- Slices projects and reports job status, statistics and G-code files.
- Supports multi-plate 3MF slicing; each plate remains a separate G-code file.
- Protects API routes by validating a Home Assistant bearer token against the Home Assistant Core API.
- Stores persistent jobs and files under `/share/kobra_slicer`.
- Updates are managed by Home Assistant Supervisor; the historical updater is not launched.

## Interface preview

The following visuals are **illustrative reconstructions** based on the Android application's current source code. They show the main areas and navigation; they are not live screenshots, and displayed sample values do not represent a real printer session.

| Dashboard | Slicer and 3D library |
|---|---|
| ![Any Control dashboard — illustrative preview](docs/screenshots/dashboard.svg) | ![Any Control slicer — illustrative preview](docs/screenshots/slicer.svg) |

| Camera and monitoring | Settings and connection |
|---|---|
| ![Any Control camera — illustrative preview](docs/screenshots/camera.svg) | ![Any Control settings — illustrative preview](docs/screenshots/settings.svg) |

---

## Requirements

### Android application

- Android device compatible with the app.
- A reachable Home Assistant instance.
- For slicing, a running instance of the `kobra_slicer` add-on and a valid Home Assistant long-lived access token.
- A trusted private network connection. Tailscale is suitable for remote access without exposing the slicer port publicly.

### Slicer add-on

- Home Assistant OS with support for local add-ons.
- ARM64 host recommended; Raspberry Pi 5 is the documented target.
- Sufficient free storage for model uploads, temporary slicing data and G-code.
- Network access between the Android device and Home Assistant.

## Installation

### Install the add-on from this repository

1. Open the Home Assistant add-on store.
2. Open the top-right menu and choose **Repositories**.
3. Add:
   `https://github.com/mylan52/AnyControl`
4. Reload the store, find **Any Slicer**, then install it.
5. Start Any Slicer and open its web interface from the Home Assistant sidebar (enable the sidebar entry if needed).
6. In Any Control settings, configure Home Assistant once with the reachable server URL and long-lived access token. Add printers using entity discovery. Configure a separate reachable private Any Slicer URL when necessary; reuse the Home Assistant token.

[Add this repository to Home Assistant](https://my.home-assistant.io/redirect/supervisor_add_addon_repository/?repository_url=https%3A%2F%2Fgithub.com%2Fmylan52%2FAnyControl)

### Install as a local add-on

If you use a local copy, copy the complete `kobra_slicer/` directory into Home Assistant's `/addons/` directory. The resulting path must include `/addons/kobra_slicer/config.yaml`, `Dockerfile`, `build.yaml`, `run.sh` and `server/main.py`.

Then:

1. Open **Settings → Add-ons → Add-on Store** and reload the store.
2. Find the local **Any Slicer** add-on.
3. Configure the add-on options.
4. Install and start it.
5. Configure the Android app with the slicer URL and the Home Assistant long-lived access token.

See the [complete add-on guide](kobra_slicer/README.md) for the exact options, API endpoints, update behavior and certificate notes.

## Configuration and security

- The slicer API listens on TCP port `8098` by default.
- `GET /health` is the unauthenticated health endpoint.
- All `/api/*` routes require `Authorization: Bearer <home_assistant_token>`. The add-on validates this token against Home Assistant without following redirects.
- Set the add-on’s `ha_api_url` option to your trusted Home Assistant Core URL (base URL or `/api/`); set a reachable Core API URL explicitly if the default is unsuitable. Do not include credentials in that URL.
- Use a long-lived Home Assistant access token (at least 32 characters), not a randomly generated add-on password. Do not commit it or share it in screenshots, logs or issue reports.
- Keep the HTTP slicer endpoint on a trusted LAN or Tailscale network. **Do not create an Internet port-forward or expose port 8098 publicly.**
- The add-on stores persistent data in `/share/kobra_slicer`.
- The optional Windows certificate-import script is not required for slicing and does not enable direct LAN telemetry.
- Anycubic LAN status and identification endpoints are intentionally disabled (HTTP 503). The current credential bootstrap uses an unencrypted HTTP exchange, so the add-on does not retrieve the rotating LAN token or establish MQTT.

The app also blocks unsafe public HTTP Home Assistant URLs and disables automatic HTTP redirects for authenticated HA, slicer and Ollama requests to reduce the risk of sending credentials to another destination.

## Model preparation

The Android model preview checks the selected printer build volume, including object offsets. Available preparation operations include:

- Uniform or per-axis scaling and exact dimensions in millimetres.
- Rotation, XYZ translation, mirroring and duplication.
- Placing a selected face on the build plate and flattening.
- Planar cutting along X/Y/Z or a custom plane.
- Support painting using OrcaSlicer 3MF attributes.
- Vertical insert holes exported as negative 3MF volumes.
- Text embossing or engraving on a flat top face.
- Mesh inspection, measurements and heuristic overhang/risk indicators.

The source model is preserved unless the user exports a prepared version. Some operations create simplified or temporary meshes; read the limitations before relying on the result.

## Printer workflow and safety

The slicer add-on only prepares G-code. It does not start, pause, resume, stop, heat or move the printer through the Anycubic LAN protocol.

A transfer is offered only for verified compatible targets. The web upload route is limited to supported Kobra S1/S1 Max single-filament jobs when the installed integration provides the required capability; it uploads without selecting or starting a print. Kobra X and Kobra 4 transfers are not currently validated through that route: export G-code and use the printer’s supported official workflow. Multi-slot G-code is download-only. The Android app also blocks unverified destinations and requires explicit confirmation.

Before confirming a transfer or print:

1. Check the target printer and build plate.
2. Verify the tool, filament, temperatures, start/end G-code and firmware macros.
3. Confirm that the G-code matches the printer and its installed firmware.
4. Supervise the first layer and remain near the emergency stop.
5. Never leave the first real print unattended.

A successful CI test or completed slicing job does not validate the printer's mechanics, firmware, thermal behavior or physical connection.

## Android builds and signing

GitHub Actions provides manually triggered Android build workflows. The release workflow can produce a signed Release APK; the Debug workflow uses a separate signing identity.

To configure production signing, create a dedicated JKS keystore on a trusted computer and add these secrets to the build provider:

- `ANYREMOTE_KEYSTORE_BASE64`: Base64-encoded JKS file.
- `ANYREMOTE_STORE_PASSWORD`: keystore password.
- `ANYREMOTE_KEY_ALIAS`: signing key alias.
- `ANYREMOTE_KEY_PASSWORD`: signing key password.

Never commit the keystore, its Base64 contents or its passwords. Keep an encrypted offline backup: losing the key prevents future updates signed with the same identity.

**Migration note:** the production key differs from the historical Debug key. Android may refuse to install the first Release APK over a Debug installation. Back up any data you need, uninstall the Debug build, then install the Release APK. Later Release updates can be installed normally when signed with the same key.

A production signature provides a stable cryptographic identity; it does not disable Play Protect or guarantee that sideloading warnings will disappear.

## Tests and limitations

The ARM64 workflow builds the add-on image and tests API startup, authentication, STL import, OrcaSlicer slicing and G-code download. Additional checks cover security behavior and certificate import.

CI tests validate software behavior in the test environment. They do not replace testing on the actual Home Assistant host and printer.

Known limitations include:

- The Android slicer interface exposes common settings, not every OrcaSlicer parameter.
- Support painting marks whole triangles; it is not a free-form support-structure editor.
- Planar cuts are not automatically capped and do not generate assembly connectors.
- Insert holes are vertical bores from the top face and require a closed, manifold base mesh.
- Text embossing and engraving are limited to flat top faces.
- Some 3MF projects built only from nested component references may be only partially represented in the Android preview. The original 3MF is retained for slicing when no transformation is requested.
- Mesh cleanup removes degenerate and duplicate triangles; it does not fill holes or repair self-intersections.
- AI and visual risk analysis are informational, experimental and can produce false positives or miss defects.
- Direct Anycubic LAN telemetry remains disabled until its credential bootstrap can be made authenticated and encrypted.

## Repository layout

- `app/`: Android application.
- `kobra_slicer/`: Home Assistant OS add-on, API server and OrcaSlicer runtime.
- `tools/windows/`: optional Windows utilities, including certificate preparation.
- `.github/workflows/`: Android build and ARM64 add-on test workflows.

## License

This repository is licensed under the **PolyForm Noncommercial License 1.0.0**. You may use, modify and redistribute the software for permitted noncommercial purposes, subject to the license terms and preservation of notices.

Commercial use is not granted by this license. For the full terms, see [LICENSE](LICENSE) or https://polyformproject.org/licenses/noncommercial/1.0.0.

Copyright (c) 2026 mylan52.

### 3MF projects and G-code history

- Local preview resolves nested assemblies and referenced internal model files, including file units and transforms. It is a geometry-only view of the full build, not a simulation of supports, colors or negative volumes.
- **Slice original 3MF project** sends the original file without an intermediate export. Choose original placement (no forced rearrangement) or automatic arrangement, then all plates or a specific plate number; Orca plates detected in project metadata are listed with their names and instance counts. The Any Control slicing settings still apply. Placement preservation and targeted plate selection require an add-on exposing the new capabilities in `/health`.
- Open a G-code toolpath preview directly after slicing or save its plate. History can recover a plate from cache or the same slicer without re-slicing. If the phone disconnects or closes during slicing, the persisted job reference allows recovering the result without automatically restarting OrcaSlicer. Jobs may expire after 14 days of inactivity. Old entries without verifiable server identity remain visible but are not downloaded automatically.
