"""Tests for pinned profile import (synthetic files, no downloads)."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "tools" / "install_kobra4_profiles.py"
spec = importlib.util.spec_from_file_location("install_kobra4_profiles", SCRIPT)
installer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(installer)

class Kobra4ImportTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.base = Path(self.temp.name)
        self.source = self.base / "vendor"
        self.dest = self.base / "profiles" / "Anycubic"
        self.license = self.base / "LICENSE"
        self.license.write_text("test vendor license")
        for kind in ("machine", "process", "filament"):
            (self.source / kind).mkdir(parents=True)
        for nozzle, processes, filaments, layer in (
            ("0.25", 5, 4, "0.10"), ("0.4", 9, 20, "0.20"),
            ("0.6", 5, 16, "0.30"), ("0.8", 5, 16, "0.40")
        ):
            name = f"Anycubic Kobra 4 {nozzle} nozzle"
            default_process, default_filament = f"{layer}mm Standard @{name}", f"Anycubic PLA @{name}"
            actual_model_default = name.replace("Kobra 4", "Kobra X") if nozzle == "0.8" else name
            self.write("machine", name, {
                "type": "machine", "printer_model": "Anycubic Kobra 4", "printer_settings_id": name,
                "nozzle_diameter": [nozzle], "printable_area": ["0x0", "260x0", "260x260", "0x260"],
                "printable_height": "260", "enable_long_retraction_when_cut": "0",
                "retraction_distances_when_cut": ["0"], "default_print_profile": f"{layer}mm Standard @{actual_model_default}",
                "default_filament_profile": [f"Anycubic PLA @{actual_model_default}"]
            })
            for i in range(processes):
                self.write("process", default_process if i == 0 else f"Test Process {i} @{name}",
                           {"type": "process", "compatible_printers": [name]})
            for i in range(filaments):
                self.write("filament", default_filament if i == 0 else f"Test Filament {i} @{name}",
                           {"type": "filament", "compatible_printers": [name], "filament_flush_temp": ["nil"]})
    def tearDown(self):
        self.temp.cleanup()
    def write(self, kind, name, data):
        (self.source / kind / f"{name}.json").write_text(json.dumps({"name": name, "inherits": "", **data}))
    def test_exact_import_and_no_cross_machine_defaults(self):
        counts = installer.install(self.source, self.dest, self.license)
        self.assertEqual(sum(v["process"] for v in counts.values()), 24)
        self.assertEqual(sum(v["filament"] for v in counts.values()), 56)
        machine = json.loads((self.dest / "machine" / "Anycubic Kobra 4 0.8 nozzle.json").read_text())
        self.assertEqual(machine["enable_long_retraction_when_cut"], "0")
        self.assertEqual(machine["retraction_distances_when_cut"], ["10"])
        self.assertEqual(machine["default_print_profile"], "0.40mm Standard @Anycubic Kobra 4 0.8 nozzle")
        self.assertEqual(machine["default_filament_profile"], ["Anycubic PLA @Anycubic Kobra 4 0.8 nozzle"])
        process = json.loads((self.dest / "process" / "0.20mm Standard @Anycubic Kobra 4 0.4 nozzle.json").read_text())
        self.assertEqual(process["curr_bed_type"], "Textured PEI Plate")
        filament = json.loads((self.dest / "filament" / "Anycubic PLA @Anycubic Kobra 4 0.4 nozzle.json").read_text())
        self.assertNotIn("filament_flush_temp", filament)
        self.assertTrue((self.dest.parent / "anycubic-kobra4-source" / "provenance.json").is_file())
    def test_rejects_mismatched_compatibility_before_any_write(self):
        path = self.source / "filament" / "Anycubic PLA @Anycubic Kobra 4 0.4 nozzle.json"
        value = json.loads(path.read_text())
        value["compatible_printers"] = ["Anycubic Kobra X 0.4 nozzle"]
        path.write_text(json.dumps(value))
        with self.assertRaises(ValueError):
            installer.install(self.source, self.dest, self.license)
        self.assertFalse(self.dest.exists())
    def test_does_not_replace_existing_profile(self):
        path = self.dest / "machine" / "Anycubic Kobra 4 0.4 nozzle.json"
        path.parent.mkdir(parents=True)
        path.write_text("existing")
        with self.assertRaises(ValueError):
            installer.install(self.source, self.dest, self.license)
        self.assertEqual(path.read_text(), "existing")

if __name__ == "__main__":
    unittest.main()
