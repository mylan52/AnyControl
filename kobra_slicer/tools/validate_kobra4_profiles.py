#!/usr/bin/env python3
"""Offline OrcaSlicer verification of every K4 machine/process/filament preset.
No printer connection. Produces a report, never sends generated G-code."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile

def cube(path):
    vertices = [(0,0,0),(15,0,0),(15,15,0),(0,15,0),(0,0,15),(15,0,15),(15,15,15),(0,15,15)]
    faces = [(0,2,1),(0,3,2),(4,5,6),(4,6,7),(0,1,5),(0,5,4),(1,2,6),(1,6,5),(2,3,7),(2,7,6),(3,0,4),(3,4,7)]
    path.write_bytes(b'Kobra 4 profile verification'.ljust(80,b' ') + struct.pack('<I', len(faces)) +
                     b''.join(struct.pack('<12fH', 0,0,0,*vertices[a],*vertices[b],*vertices[c],0) for a,b,c in faces))

def validate(engine, root, report):
    with tempfile.TemporaryDirectory(prefix="kobra4-offline-") as tmp:
        base = Path(tmp)
        model = base / "cube.stl"
        cube(model)
        jobs = []
        for nozzle in ("0.25", "0.4", "0.6", "0.8"):
            name = f"Anycubic Kobra 4 {nozzle} nozzle"
            machine = root / "machine" / f"{name}.json"
            info = json.loads(machine.read_text())
            default_process = root / "process" / (info["default_print_profile"] + ".json")
            default_filament = root / "filament" / (info["default_filament_profile"][0] + ".json")
            # Exercise each process with default PLA, each material with default
            # process. This qualifies each individual file, not the full Cartesian product.
            pairs = {(process, default_filament) for process in (root / "process").glob(f"*@{name}.json")}
            pairs.update((default_process, filament) for filament in (root / "filament").glob(f"*@{name}.json"))
            jobs += [(name, machine, process, filament) for process, filament in sorted(pairs)]

        def run(item):
            i, (name, machine, process, filament) = item
            job = base / str(i)
            home = job / "home"
            runtime = job / "runtime"
            out = job / "output"
            for p in (home, runtime, out):
                p.mkdir(parents=True, exist_ok=True)
            runtime.chmod(0o700)
            env = dict(os.environ, HOME=str(home), XDG_RUNTIME_DIR=str(runtime),
                       XDG_CONFIG_HOME=str(home / "config"), XDG_CACHE_HOME=str(home / "cache"),
                       LIBGL_ALWAYS_SOFTWARE="1")
            env.pop("DISPLAY", None)
            cmd = [str(engine), str(model), "--load-settings", f"{process};{machine}",
                   "--load-filaments", str(filament), "--load-defaultfila", "--allow-newer-file",
                   "--arrange", "1", "--slice", "0", "--outputdir", str(out), "--datadir", str(home / "data"),
                   "--export-statistics"]
            completed = subprocess.run(cmd, env=env, capture_output=True, text=True, timeout=120)
            result_file = out / "result.json"
            result = json.loads(result_file.read_text()) if result_file.exists() else {}
            files = list(out.glob("*.gcode"))
            gcode = files[0].read_text(errors="replace") if len(files) == 1 else ""
            meta = {}
            for line in gcode.splitlines():
                if line.startswith("; ") and " = " in line:
                    k, v = line[2:].split(" = ", 1)
                    meta[k] = v.strip().strip('"')
            expected_bed = json.loads(filament.read_text())["textured_plate_temp_initial_layer"][0]
            actual_bed = next((line for line in gcode.splitlines() if line.startswith("G9111 bedTemp=")), "")
            checks = {
                "exit": completed.returncode == 0 and result.get("return_code") == 0,
                "gcode": bool(gcode),
                "machine": meta.get("printer_model") == "Anycubic Kobra 4" and meta.get("printer_settings_id") == name,
                "process": meta.get("print_settings_id") == process.stem,
                "filament": meta.get("filament_settings_id") == filament.stem,
                "nozzle": meta.get("nozzle_diameter") == name.split()[-2],
                "plate": meta.get("curr_bed_type") == "Textured PEI Plate" and actual_bed.startswith(f"G9111 bedTemp={expected_bed} "),
                "warnings": not result.get("warnings") and all(not p.get("warning_message") for p in result.get("sliced_plates", []))
            }
            return {"machine": name, "process": process.stem, "filament": filament.stem,
                    "success": all(checks.values()), "checks": checks,
                    "gcode_bytes": len(gcode.encode()), "error": result.get("error_string", completed.stderr[-1000:])}

        with ThreadPoolExecutor(max_workers=3) as pool:
            outcomes = list(pool.map(run, enumerate(jobs)))
        summary = {"total": len(outcomes), "passed": sum(x["success"] for x in outcomes), "results": outcomes}
        report.write_text(json.dumps(summary, indent=2, ensure_ascii=False))
        return summary

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("engine", type=Path)
    parser.add_argument("profiles", type=Path)
    parser.add_argument("report", type=Path)
    args = parser.parse_args()
    summary = validate(args.engine.resolve(), args.profiles.resolve(), args.report.resolve())
    print(f'{summary["passed"]}/{summary["total"]} offline slices passed')
    for item in summary["results"]:
        if not item["success"]:
            print(item["machine"], item["process"], item["filament"], item["checks"], item["error"])
    raise SystemExit(0 if summary["total"] == summary["passed"] else 1)
