"""Resolve exact, installed Anycubic 0.4 mm presets. Never infer from file names alone."""
from dataclasses import dataclass
import json
from pathlib import Path
import re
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
MACHINES = {f"{model} 0.4 nozzle": model for model in MODELS}
LEGACY_MACHINE = "Anycubic Kobra X 0.4 nozzle"


@dataclass(frozen=True)
class Presets:
    machine: str
    model: str
    machine_file: Path
    processes: dict[str, Path]
    filaments: dict[str, Path]

    @property
    def ready(self):
        return bool(self.processes and self.filaments)

    @property
    def default_process(self):
        return next((p for p in self.processes if p == "0.20mm Standard"), next(iter(self.processes), None))

    @property
    def default_filament(self):
        return next((p for p in ("Anycubic PLA", "Generic PLA") if p in self.filaments), next(iter(self.filaments), None))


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


def compatible_presets(folder: Path, category: str, machine: str) -> dict[str, Path]:
    eligible = []
    for path in sorted(folder.glob("*.json")):
        data = read_preset(path)
        if not data or data.get("type") != category or data.get("instantiation") not in (True, "true"):
            continue
        compatible = data.get("compatible_printers")
        name = data.get("name")
        if (not isinstance(compatible, list) or machine not in compatible or
                data.get("compatible_printers_condition") or not isinstance(name, str) or
                not name.strip() or len(name) > 160):
            continue
        label = name.split(" @", 1)[0].strip()
        try:
            flatten_preset(path)
        except ValueError:
            continue
        if label:
            eligible.append((label, path))
    counts = Counter(label for label, _ in eligible)
    # Ambiguous display labels become exact file names; no arbitrary winner.
    return {path.stem if counts[label] > 1 else label: path for label, path in eligible}


def resolve(machine, machine_dir: Path, process_dir: Path, filament_dir: Path):
    if not isinstance(machine, str) or machine not in MACHINES:
        return None
    model = MACHINES[machine]
    path = machine_dir / (machine + ".json")
    data = read_preset(path)
    if (not data or data.get("name") != machine or data.get("type") != "machine" or
            data.get("instantiation") not in (True, "true") or data.get("printer_model") != model or
            data.get("nozzle_diameter") != ["0.4"]):
        return None
    try:
        prepared_machine(path)
    except ValueError:
        return None
    return Presets(machine, model, path, compatible_presets(process_dir, "process", machine),
                   compatible_presets(filament_dir, "filament", machine))


def gcode_matches_selection(path: Path, machine: str, model: str, process: str, filament: str) -> bool:
    """Check Orca's own configuration comment header/footer; fail if absent or ambiguous.

    This verifies exact machine, nozzle, process and one chosen filament. Embedded
    multicolor settings that produce different/multiple filament IDs fail closed.
    It does not assert physical readiness.
    """
    pattern = re.compile(rb"^; (printer_settings_id|printer_model|nozzle_diameter|print_settings_id|filament_settings_id) = ([^\r\n]+)\r?$", re.M)
    try:
        with path.open("rb") as stream:
            start = stream.read(1024 * 1024)
            stream.seek(0, 2)
            stream.seek(max(0, stream.tell() - 2 * 1024 * 1024))
            end = stream.read(2 * 1024 * 1024)
        values = {}
        for match in pattern.finditer(start + b"\n" + end):
            key, value = (part.decode("utf-8").strip().strip('"') for part in match.groups())
            values.setdefault(key, set()).add(value)
        return values == {"printer_settings_id": {machine}, "printer_model": {model}, "nozzle_diameter": {"0.4"},
                          "print_settings_id": {process}, "filament_settings_id": {filament}}
    except (OSError, UnicodeError):
        return False
