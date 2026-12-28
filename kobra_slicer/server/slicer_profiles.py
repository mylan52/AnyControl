"""Resolve exact, installed Anycubic model/nozzle presets. Never infer from file names alone."""
from dataclasses import dataclass
import json
import csv
from pathlib import Path
import re
import math
from collections import Counter

MODELS = (
    "Anycubic Kobra X", "Anycubic Kobra 4", "Anycubic Kobra S1", "Anycubic Kobra S1 Max",
    "Anycubic Kobra 3", "Anycubic Kobra 3 V2", "Anycubic Kobra 3 Max", "Anycubic Kobra 3 Max V2",
    "Anycubic Kobra 2", "Anycubic Kobra 2 Neo", "Anycubic Kobra 2 Pro",
    "Anycubic Kobra 2 Plus", "Anycubic Kobra 2 Max", "Anycubic Kobra",
    "Anycubic Kobra Neo", "Anycubic Kobra Plus", "Anycubic Kobra Max",
    "Anycubic Vyper", "Anycubic 4Max Pro", "Anycubic 4Max Pro 2",
    "Anycubic Chiron", "Anycubic i3 Mega S",
)
# Orca 2.5.4 plus additional pinned manufacturer presets. No guessed
# machine names; a recognized pair is usable only if the exact bundle exists.
EXTRA_NOZZLES = {
    "Anycubic Kobra 3": ("0.2", "0.6", "0.8"),
    "Anycubic Kobra 3 V2": ("0.2", "0.6", "0.8"),
    "Anycubic Kobra 3 Max": ("0.6", "0.8"),
    "Anycubic Kobra 3 Max V2": ("0.25", "0.6", "0.8"),
    "Anycubic Kobra S1 Max": ("0.25", "0.6", "0.8"),
    "Anycubic Kobra 4": ("0.25", "0.6", "0.8"),
    "Anycubic Kobra X": ("0.25", "0.6", "0.8"),
    "Anycubic Kobra S1": ("0.25", "0.6", "0.8"),
}
MACHINE_NOZZLES = {
    f"{model} {diameter} nozzle": diameter
    for model in MODELS for diameter in ("0.4", *EXTRA_NOZZLES.get(model, ()))
}
MACHINES = {machine: machine.removesuffix(f" {diameter} nozzle")
            for machine, diameter in MACHINE_NOZZLES.items()}
LEGACY_MACHINE = "Anycubic Kobra X 0.4 nozzle"


@dataclass(frozen=True)
class Presets:
    machine: str
    model: str
    nozzle: str
    machine_file: Path
    processes: dict[str, Path]
    filaments: dict[str, Path]
    layer_height_min: float
    layer_height_max: float
    preferred_process: str | None = None
    preferred_filament: str | None = None

    @property
    def ready(self):
        return bool(self.processes and self.filaments)

    @property
    def default_process(self):
        return self.preferred_process or next((p for p in self.processes if p == "0.20mm Standard"), next(iter(self.processes), None))

    @property
    def default_filament(self):
        return self.preferred_filament or next((p for p in ("Anycubic PLA", "Generic PLA") if p in self.filaments), next(iter(self.filaments), None))


def read_preset(path: Path):
    try:
        if path.is_symlink() or not path.is_file() or path.stat().st_size > 2 * 1024 * 1024:
            return None
        obj = json.loads(path.read_text(encoding="utf-8-sig"))
        return obj if isinstance(obj, dict) else None
    except (OSError, UnicodeError, ValueError):
        return None


def flatten_preset(path: Path, seen: tuple[Path, ...] = ()):
    """Resolve the pinned bundle's inheritance graph explicitly for CLI portability."""
    if path in seen or len(seen) > 24:
        raise ValueError(f"Inheritance cycle in {path.name}")
    data = read_preset(path)
    if data is None:
        raise ValueError(f"Invalid preset {path.name}")
    parent = data.get("inherits", "")
    if not isinstance(parent, str):
        raise ValueError(f"Invalid parent preset {path.name}")
    if not parent:
        return {**data, "inherits": ""}
    if len(parent) > 160 or "/" in parent or "\\" in parent or parent in (".", ".."):
        raise ValueError(f"Invalid parent preset {path.name}")
    candidate = path.parent / (parent + ".json")
    if not candidate.is_file():
        matches = [p for p in path.parent.glob("*.json")
                   if (read_preset(p) or {}).get("name") == parent]
        if len(matches) != 1:
            raise ValueError(f"Parent preset unavailable: {parent}")
        candidate = matches[0]
    return {**flatten_preset(candidate, seen + (path,)), **data, "inherits": ""}


def prepared_machine(path: Path):
    data = flatten_preset(path)
    # Pinned Orca 2.5.4 rejects a zero distance even when the feature is inactive.
    # Preserve the disabled flag; only replace the otherwise-invalid inactive distance.
    if data.get("enable_long_retraction_when_cut") == "0" and data.get("retraction_distances_when_cut") == ["0"]:
        data["retraction_distances_when_cut"] = ["10"]
    # Three legacy vendor profiles explicitly start in absolute extrusion
    # (M82), but the shared 2.5.4 defaults omit the mode. Match the declared
    # start G-code instead of introducing a relative-extrusion reset.
    if data.get("printer_model") in ("Anycubic Kobra Max", "Anycubic Kobra Plus", "Anycubic Vyper"):
        start = str(data.get("machine_start_gcode", ""))
        if re.search(r"(?m)^M82(?:\s|;|$)", start) and not re.search(r"(?m)^M83(?:\s|;|$)", start):
            data["use_relative_e_distances"] = "0"
    return data


def prepared_filament(path: Path):
    data = flatten_preset(path)
    if data.get("filament_flush_temp") in ("nil", ["nil"]):
        data.pop("filament_flush_temp")
    return data


def preset_index(folder: Path, category: str):
    """Read each selectable stored preset once per catalog request."""
    eligible = []
    for path in sorted(folder.glob("*.json")):
        raw = read_preset(path)
        # Shared non-instantiated bases are not selectable, but their child
        # presets can inherit machine compatibility and process settings.
        if not raw or raw.get("type") != category or raw.get("instantiation") not in (True, "true"):
            continue
        try:
            data = flatten_preset(path)
        except ValueError:
            continue
        compatible = data.get("compatible_printers")
        name = data.get("name")
        if (not isinstance(compatible, list) or not compatible or
                data.get("compatible_printers_condition") or not isinstance(name, str) or
                not name.strip() or len(name) > 160):
            continue
        label = name.split(" @", 1)[0].strip()
        if label:
            eligible.append((label, path, compatible))
    return eligible


def compatible_presets(folder: Path, category: str, machine: str, index=None) -> dict[str, Path]:
    eligible = [(label, path) for label, path, compatible in (
        preset_index(folder, category) if index is None else index) if machine in compatible]
    counts = Counter(label for label, _ in eligible)
    # Ambiguous display labels become exact file names; no arbitrary winner.
    return {path.stem if counts[label] > 1 else label: path for label, path in eligible}


def bed_temperature_max(model: str) -> int:
    # Preserve the explicit manufacturer's verified limits. 120 °C is
    # only the application's existing general override ceiling, not a
    # claimed specification of every other model.
    return 100 if model in ("Anycubic Kobra X", "Anycubic Kobra 4") else 120


def layer_bounds(data: dict, nozzle: str) -> tuple[float, float]:
    """Only explicit user overrides are bounded here; official presets are unchanged."""
    diameter = float(nozzle)
    def one(name, fallback):
        value = data.get(name)
        try:
            result = float(value[0]) if isinstance(value, list) and len(value) == 1 else float("nan")
            return result if math.isfinite(result) and result > 0 else fallback
        except (ValueError, TypeError):
            return fallback
    minimum = max(0.05, one("min_layer_height", 0.05))
    maximum = min(round(diameter * 0.8, 3), one("max_layer_height", diameter * 0.8))
    if minimum > maximum:
        raise ValueError("Invalid manual layer-height limits")
    return minimum, maximum


def preferred_label(values: dict[str, Path], defaults) -> str | None:
    if isinstance(defaults, str):
        defaults = defaults.split(";")
    if not isinstance(defaults, list):
        return None
    # Match the exact preferred filename or preset name *inside* the
    # compatible set, never a cross-printer default from a vendor typo.
    for default in defaults:
        if not isinstance(default, str):
            continue
        matches = [label for label, path in values.items()
                   if path.stem == default or (read_preset(path) or {}).get("name") == default]
        if len(matches) == 1:
            return matches[0]
    return None


def resolve(machine, machine_dir: Path, process_dir: Path, filament_dir: Path, process_index=None, filament_index=None):
    if not isinstance(machine, str) or machine not in MACHINES:
        return None
    model = MACHINES[machine]
    diameter = MACHINE_NOZZLES[machine]
    path = machine_dir / (machine + ".json")
    data = read_preset(path)
    if (not data or data.get("name") != machine or data.get("type") != "machine" or
            data.get("instantiation") not in (True, "true") or data.get("printer_model") != model or
            data.get("nozzle_diameter") != [diameter]):
        return None
    try:
        effective = prepared_machine(path)
        minimum, maximum = layer_bounds(effective, diameter)
    except ValueError:
        return None
    processes, filaments = compatible_presets(process_dir, "process", machine, process_index), compatible_presets(filament_dir, "filament", machine, filament_index)
    return Presets(machine, model, diameter, path, processes, filaments, minimum, maximum,
                   preferred_label(processes, effective.get("default_print_profile")),
                   preferred_label(filaments, effective.get("default_filament_profile")))


def _gcode_vector(raw):
    # Orca serializes vector strings as semicolon-delimited quoted fields.
    values = next(csv.reader([raw], delimiter=";", quotechar='"', strict=True))
    if not values or any(not v or "\n" in v or "\r" in v for v in values):
        raise ValueError("invalid vector metadata")
    return tuple(values)


def gcode_matches_selection(path: Path, machine: str, model: str, process: str, filament, colors=None) -> bool:
    """Verify exact ordered slots and (when requested) project colors; no physical guarantee."""
    nozzle = MACHINE_NOZZLES.get(machine)
    if nozzle is None or MACHINES.get(machine) != model:
        return False
    expected_filaments = (filament,) if isinstance(filament,str) else tuple(filament)
    if not expected_filaments:
        return False
    pattern = re.compile(rb"^; (printer_settings_id|printer_model|nozzle_diameter|print_settings_id|filament_settings_id|filament_colour) = ([^\r\n]+)\r?$", re.M)
    try:
        with path.open("rb") as stream:
            start = stream.read(1024 * 1024)
            stream.seek(0, 2)
            stream.seek(max(0, stream.tell() - 2 * 1024 * 1024))
            end = stream.read(2 * 1024 * 1024)
        values = {}
        for match in pattern.finditer(start + b"\n" + end):
            key, raw = (part.decode("utf-8").strip() for part in match.groups())
            if key == "filament_colour" and colors is None:
                continue
            if key in ("filament_settings_id", "filament_colour"):
                value = _gcode_vector(raw)
                if key == "filament_colour":
                    value = tuple(x.upper() for x in value)
            else:
                value = raw.strip('"')
            values.setdefault(key, set()).add(value)
        expected = {"printer_settings_id": {machine}, "printer_model": {model}, "nozzle_diameter": {nozzle},
                    "print_settings_id": {process}, "filament_settings_id": {expected_filaments}}
        if colors is not None:
            expected["filament_colour"] = {tuple(c.upper() for c in colors)}
        return values == expected
    except (OSError, UnicodeError, ValueError, csv.Error):
        return False

# These ceilings are the exact model entries of Any Control's existing
# manufacturer technical specification catalogue (AnycubicTechnicalSpecs.kt).
# They are additional bounds, not values used to manufacture filament presets.
# The historical models without independently recorded limits stay unknown.
PREHEAT_LIMITS = {
    "Anycubic Kobra X": (300, 100), "Anycubic Kobra 4": (300, 100),
    "Anycubic Kobra S1": (320, 120), "Anycubic Kobra S1 Max": (350, 120),
    "Anycubic Kobra 3": (300, 110), "Anycubic Kobra 3 V2": (300, 110),
    "Anycubic Kobra 3 Max V2": (300, 90),
    "Anycubic Kobra 2": (260, 110), "Anycubic Kobra 2 Neo": (260, 110),
    "Anycubic Kobra 2 Pro": (260, 110), "Anycubic Kobra 2 Plus": (260, 90),
    "Anycubic Kobra 2 Max": (260, 90), "Anycubic Kobra": (260, 110),
    "Anycubic Kobra Neo": (260, 110), "Anycubic Kobra Plus": (260, 90),
    "Anycubic Kobra Max": (260, 90), "Anycubic Vyper": (260, 110),
}
BED_KEYS = {
    "Textured PEI Plate": "textured_plate_temp",
    "Smooth PEI Plate / High Temp Plate": "hot_plate_temp",
    "High Temp Plate": "hot_plate_temp",
    "Cool Plate": "cool_plate_temp",
    "Engineering Plate": "eng_plate_temp",
    "Textured Cool Plate": "textured_cool_plate_temp",
    "SuperTack Plate": "supertack_plate_temp",
}

def single_temperature(config, key, low, high):
    value=config.get(key)
    if not isinstance(value,list) or len(value)!=1 or isinstance(value[0],bool):
        return None
    raw=str(value[0])
    if not re.fullmatch(r"[0-9]{1,3}(?:\.0+)?",raw):
        return None
    number=int(float(raw))
    return number if low<=number<=high else None

def filament_preheat_profiles(presets: Presets):
    """Normal print targets from exact compatible pinned presets, read-only.

    Profiles may list materials beyond physical support. Unknown/conflicting
    thermal limits and bed type deliberately produce null, never a guess.
    """
    limits=PREHEAT_LIMITS.get(presets.model)
    bed_type=None
    if presets.model in ("Anycubic Kobra X","Anycubic Kobra 4"):
        # Matches the slicer's explicit manufacturer stock PEI selection.
        bed_type="Textured PEI Plate"
    else:
        try:
            # Only a common explicitly selected build surface across every
            # quality preset can be offered without inferring the user's bed.
            machine_default=prepared_machine(presets.machine_file).get("default_bed_type")
            choices={flatten_preset(path).get("curr_bed_type",machine_default) for path in presets.processes.values()}
            if len(choices)==1:
                choice=next(iter(choices))
                if choice in BED_KEYS:bed_type=choice
        except (ValueError,TypeError):
            pass
    results=[]
    for name,path in presets.filaments.items():
        row={"name":name,"material":None,"nozzle_temperature":None,"bed_temperature":None,"bed_type":bed_type}
        results.append(row)
        try:
            config=prepared_filament(path)
        except (ValueError,OSError):
            continue
        material=config.get("filament_type")
        if isinstance(material,list) and len(material)==1 and isinstance(material[0],str) and re.fullmatch(r"[A-Za-z0-9+ _./-]{1,48}",material[0]):
            row["material"]=material[0]
        if not limits:
            continue
        max_nozzle,max_bed=limits
        # The app's existing override limits remain an additional safety bound.
        high=min(max_nozzle,280)
        nominal=single_temperature(config,"nozzle_temperature",180,high)
        # Manufacturer material range may exceed the hardware cap; the
        # exact selected normal target still must satisfy both bounds.
        range_low=single_temperature(config,"nozzle_temperature_range_low",0,500)
        range_high=single_temperature(config,"nozzle_temperature_range_high",0,500)
        if nominal is not None and range_low is not None and range_high is not None and range_low<=nominal<=range_high:
            row["nozzle_temperature"]=nominal
        if bed_type is not None:
            row["bed_temperature"]=single_temperature(config,BED_KEYS[bed_type],0,min(max_bed,bed_temperature_max(presets.model)))
    return results
