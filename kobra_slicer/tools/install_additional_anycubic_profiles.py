#!/usr/bin/env python3
"""Fill absent Orca diameter variants using the pinned manufacturer's bundle.

Never overwrite an existing profile or mix versions of the same installed
machine/diameter. Flatten the vendor's exact inheritance tree before copying,
so shared Orca base presets remain untouched.
"""
import argparse
import json
from pathlib import Path
import shutil
import sys
# Docker places the server resolver in the same temporary directory;
# native tests import it from server/ directly.
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "server"))
from slicer_profiles import flatten_preset, prepared_machine, prepared_filament, read_preset

PACKAGE_URL = "https://cdn-universe-slicer.anycubic.com/prod/pool/main/a/anycubicslicernext/AnycubicSlicerNext_linux-v2.0.0.7-20261126040754.deb"
PACKAGE_SHA256 = "fd6c63718b6dc8aee080562f5697e47570fb6b36db1bd703620a7ddae69713a2"
MANUFACTURER_VERSION = "Anycubic Slicer Next 2.0.0.7"
# Only variants missing in pinned OrcaSlicer 2.5.4. Counts verified against
# the selected manufacturer's package; vendor non-instantiated bases omitted.
VARIANTS = {
    ("Anycubic Kobra X", "0.25"): (6, 5),
    ("Anycubic Kobra X", "0.6"): (6, 14),
    ("Anycubic Kobra X", "0.8"): (5, 13),
    ("Anycubic Kobra S1", "0.25"): (5, 5),
    ("Anycubic Kobra S1", "0.6"): (6, 11),
    ("Anycubic Kobra S1", "0.8"): (5, 10),
}


def install(source: Path, destination: Path, license_path: Path):
    pending = []
    counts = {}
    for (model, nozzle), expected_counts in VARIANTS.items():
        name = f"{model} {nozzle} nozzle"
        machine = prepared_machine(source / "machine" / f"{name}.json")
        size = "260" if model == "Anycubic Kobra X" else "250"
        if (machine.get("name") != name or machine.get("type") != "machine"
                or machine.get("printer_model") != model or machine.get("printer_settings_id") != name
                or machine.get("instantiation") not in (True, "true") or machine.get("nozzle_diameter") != [nozzle]
                or machine.get("printable_area") != ["0x0", f"{size}x0", f"{size}x{size}", f"0x{size}"]
                or machine.get("printable_height") != size):
            raise ValueError(f"Unexpected official machine preset: {name}")
        pending.append(("machine", f"{name}.json", machine))
        counts[name] = {"process": 0, "filament": 0}
        names = {"process": set(), "filament": set()}
        for kind in ("process", "filament"):
            for path in sorted((source / kind).glob(f"*@{name}.json")):
                raw = read_preset(path)
                if raw is None or raw.get("name") != path.stem or raw.get("type") != kind:
                    raise ValueError(f"Unexpected vendor preset: {path.name}")
                if raw.get("instantiation") not in (True, "true"):
                    continue
                profile = prepared_filament(path) if kind == "filament" else flatten_preset(path)
                if (profile.get("compatible_printers") != [name] or
                        profile.get("compatible_printers_condition") or profile.get("name") != path.stem):
                    raise ValueError(f"Unexpected effective compatibility: {path.name}")
                if kind == "process" and model == "Anycubic Kobra X":
                    # Stock KX uses textured PEI; CLI otherwise picks Cool Plate.
                    profile["curr_bed_type"] = "Textured PEI Plate"
                pending.append((kind, path.name, profile))
                names[kind].add(path.stem)
                counts[name][kind] += 1
        if (counts[name]["process"], counts[name]["filament"]) != expected_counts:
            raise ValueError(f"Unexpected official preset counts for {name}: {counts[name]}")
        defaults = machine.get("default_print_profile")
        filaments = machine.get("default_filament_profile")
        if (not isinstance(defaults, str) or not any(x in names["process"] for x in defaults.split(";"))
                or not isinstance(filaments, list) or not filaments
                or any(x not in names["filament"] for x in filaments)):
            raise ValueError(f"Missing exact official defaults: {name}")

    for kind, filename, _ in pending:
        path = destination / kind / filename
        if path.exists() or path.is_symlink():
            raise ValueError(f"Profile collision: {filename}")
    if not license_path.is_file():
        raise ValueError("Missing manufacturer license")
    for kind, filename, data in pending:
        path = destination / kind / filename
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(json.dumps(data, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    metadata = destination.parent / "anycubic-extra-source"
    metadata.mkdir(exist_ok=True)
    shutil.copyfile(license_path, metadata / "LICENSE.txt")
    (metadata / "provenance.json").write_text(json.dumps({
        "vendor": MANUFACTURER_VERSION, "package_url": PACKAGE_URL, "package_sha256": PACKAGE_SHA256,
        "counts": counts, "compatibility_changes": [
            "resolve exact vendor inheritance; preserve explicit compatibility",
            "inactive long retraction: 0 -> 10 with enable_long_retraction_when_cut=0",
            "omit explicit nil filament_flush_temp (Orca default)",
            "select stock Textured PEI Plate for Kobra X process settings"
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
