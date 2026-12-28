#!/usr/bin/env python3
"""Import only exact Anycubic Kobra 4 presets from the pinned manufacturer's bundle.

Docker verifies the manufacturer's package SHA-256 before extraction. No vendor
binary is installed/executed, and no existing Orca model or base file is replaced.
"""
import argparse
import json
from pathlib import Path
import shutil

NOZZLES = ("0.25", "0.4", "0.6", "0.8")
PREFIX = "Anycubic Kobra 4 "
MANUFACTURER_VERSION = "Anycubic Slicer Next 2.0.0.7"
PACKAGE_SHA256 = "fd6c63718b6dc8aee080562f5697e47570fb6b36db1bd703620a7ddae69713a2"
PACKAGE_URL = "https://cdn-universe-slicer.anycubic.com/prod/pool/main/a/anycubicslicernext/AnycubicSlicerNext_linux-v2.0.0.7-20261126040754.deb"


def load_exact(path):
    if not path.is_file() or path.is_symlink():
        raise ValueError(f"Missing official profile: {path.name}")
    value = json.loads(path.read_text(encoding="utf-8-sig"))
    if value.get("name") != path.stem or value.get("inherits") != "":
        raise ValueError(f"Unexpected profile name/inheritance: {path.name}")
    return value


def install(source, destination, license_path):
    """Check all profiles before writing; no assumptions about missing variants."""
    pending = []
    counts = {}
    for nozzle in NOZZLES:
        name = f"{PREFIX}{nozzle} nozzle"
        machine = load_exact(source / "machine" / f"{name}.json")
        if (machine.get("type") != "machine" or machine.get("printer_model") != "Anycubic Kobra 4"
                or machine.get("printer_settings_id") != name or machine.get("nozzle_diameter") != [nozzle]
                or machine.get("printable_area") != ["0x0", "260x0", "260x260", "0x260"]
                or machine.get("printable_height") != "260"):
            raise ValueError(f"Unexpected official Kobra 4 machine: {name}")
        # Orca validates inactive filament-cutter fields, even when long retraction
        # is disabled. Preserve the disabled flag and only normalize its unused
        # out-of-range field, as is already done for Kobra X in this Dockerfile.
        if machine.get("enable_long_retraction_when_cut") != "0" or machine.get("retraction_distances_when_cut") != ["0"]:
            raise ValueError(f"Unexpected cutter parameters: {name}")
        machine["retraction_distances_when_cut"] = ["10"]
        # Vendor 2.0.0.7 K4 0.8 JSON accidentally points at Kobra X defaults.
        # Reject any unexpected variant; use the existing exact K4 0.8 presets
        # of the same official material and layer height, not another machine.
        if nozzle == "0.8":
            if (machine.get("default_print_profile") != "0.40mm Standard @Anycubic Kobra X 0.8 nozzle"
                    or machine.get("default_filament_profile") != ["Anycubic PLA @Anycubic Kobra X 0.8 nozzle"]):
                raise ValueError("Unexpected Kobra 4 0.8 defaults")
            machine["default_print_profile"] = f"0.40mm Standard @{name}"
            machine["default_filament_profile"] = [f"Anycubic PLA @{name}"]
        pending.append(("machine", f"{name}.json", machine))
        counts[nozzle] = {"process": 0, "filament": 0}
        for kind in ("process", "filament"):
            for path in sorted((source / kind).glob(f"*@{name}.json")):
                profile = load_exact(path)
                if profile.get("type") != kind or profile.get("compatible_printers") != [name]:
                    raise ValueError(f"Unexpected compatibility: {path.name}")
                if kind == "filament":
                    # The vendor nil means unset; Orca 2.5.4 rejects explicit nil
                    # here. Omit only the nil override so the engine uses its own
                    # default, rather than inventing a material temperature.
                    if profile.get("filament_flush_temp") != ["nil"]:
                        raise ValueError(f"Unexpected flush temperature: {path.name}")
                    profile.pop("filament_flush_temp")
                else:
                    # Stock Kobra 4 uses a textured PEI plate. Without this
                    # explicit project setting Orca CLI defaults to Cool Plate.
                    profile["curr_bed_type"] = "Textured PEI Plate"
                pending.append((kind, path.name, profile))
                counts[nozzle][kind] += 1
        for kind, defaults in (("process", [machine["default_print_profile"]]),
                               ("filament", machine["default_filament_profile"])):
            if not counts[nozzle][kind] or any(
                not any(k == kind and filename == f"{default}.json" for k, filename, _ in pending)
                for default in defaults
            ):
                raise ValueError(f"Missing default {kind} for {name}")

    expected = {"0.25": {"process": 5, "filament": 4}, "0.4": {"process": 9, "filament": 20},
                "0.6": {"process": 5, "filament": 16}, "0.8": {"process": 5, "filament": 16}}
    if counts != expected:
        raise ValueError(f"Unexpected official bundle counts: {counts}")
    # Do not silently overwrite an upstream profile if a later Orca version
    # already ships it. Revalidate and select explicit source instead.
    for kind, filename, _ in pending:
        path = destination / kind / filename
        if path.exists() or path.is_symlink():
            raise ValueError(f"Profile collision: {filename}")
    if not license_path.is_file():
        raise ValueError("Missing manufacturer license")
    for kind, filename, profile in pending:
        path = destination / kind / filename
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(profile, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    metadata = destination.parent / "anycubic-kobra4-source"
    metadata.mkdir(exist_ok=True)
    shutil.copyfile(license_path, metadata / "LICENSE.txt")
    (metadata / "provenance.json").write_text(json.dumps({
        "vendor": MANUFACTURER_VERSION, "package_url": PACKAGE_URL, "package_sha256": PACKAGE_SHA256,
        "counts": counts, "compatibility_changes": [
            "inactive long retraction: 0 -> 10 with enable_long_retraction_when_cut=0",
            "omit explicit nil filament_flush_temp (Orca default)",
            "select stock Textured PEI Plate in process settings",
            "correct vendor K4 0.8 cross-model defaults to matching official K4 presets"
        ],
        "license": "AGPL-3.0; manufacturer package includes LICENSE.txt"
    }, indent=2) + "\n", encoding="utf-8")
    return counts


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("source", type=Path)
    parser.add_argument("destination", type=Path)
    parser.add_argument("license", type=Path)
    args = parser.parse_args()
    print(json.dumps(install(args.source, args.destination, args.license), indent=2))
