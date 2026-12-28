"""Synthetic fixture for supplementary vendor profile import."""
import importlib.util
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock
SCRIPT = Path(__file__).resolve().parents[1] / "tools" / "install_additional_anycubic_profiles.py"
spec = importlib.util.spec_from_file_location("install_additional_anycubic_profiles", SCRIPT)
installer = importlib.util.module_from_spec(spec)
spec.loader.exec_module(installer)


class AdditionalProfileImportTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.source = self.root / "source"
        self.destination = self.root / "dest" / "Anycubic"
        self.license = self.root / "license"
        self.license.write_text("test vendor license")
        for kind in ("machine", "process", "filament"):
            (self.source / kind).mkdir(parents=True)
        self.name = "Anycubic Kobra S1 0.8 nozzle"
        self.quality = f"0.40mm Standard @{self.name}"
        self.filament = f"Anycubic PLA @{self.name}"
        self.write("machine", self.name, {"type": "machine", "instantiation": "true",
            "printer_model":"Anycubic Kobra S1","printer_settings_id":self.name,
            "nozzle_diameter":["0.8"], "printable_area":["0x0","250x0","250x250","0x250"], "printable_height":"250",
            "default_print_profile":self.quality,"default_filament_profile":[self.filament],
            "enable_long_retraction_when_cut":"0","retraction_distances_when_cut":["0"]})
        self.write("process", "base @"+self.name, {"type":"process","instantiation":"false","compatible_printers":[self.name],"layer_height":"0.40"})
        self.write("process", self.quality, {"type":"process","instantiation":"true","inherits":"base @"+self.name})
        self.write("filament",self.filament, {"type":"filament","instantiation":"true","compatible_printers":[self.name],"filament_flush_temp":["nil"]})
        patcher = mock.patch.object(installer, "VARIANTS", {("Anycubic Kobra S1","0.8"):(1,1)})
        patcher.start()
        self.addCleanup(patcher.stop)

    def write(self,kind,name,data):
        path=self.source/kind/(name+".json")
        path.write_text(json.dumps({"name":name,"inherits":"",**data}))
        return path

    def test_import_flattens_exact_compatibility_and_omits_noninstantiated_base(self):
        count=installer.install(self.source,self.destination,self.license)
        self.assertEqual(count[self.name],{"process":1,"filament":1})
        quality=json.loads((self.destination/"process"/(self.quality+".json")).read_text())
        self.assertEqual(quality["inherits"],"")
        self.assertEqual(quality["compatible_printers"],[self.name])
        self.assertEqual(quality["layer_height"],"0.40")
        self.assertFalse((self.destination/"process"/("base @"+self.name+".json")).exists())
        self.assertTrue((self.destination.parent/"anycubic-extra-source"/"provenance.json").is_file())

    def test_inherited_wrong_machine_rejected_before_any_write(self):
        base=self.source/"process"/("base @"+self.name+".json")
        data=json.loads(base.read_text());data["compatible_printers"]=["Anycubic Kobra X 0.8 nozzle"];base.write_text(json.dumps(data))
        with self.assertRaises(ValueError):
            installer.install(self.source,self.destination,self.license)
        self.assertFalse(self.destination.exists())

    def test_no_overwriting_installed_machine(self):
        path=self.destination/"machine"/(self.name+".json")
        path.parent.mkdir(parents=True);path.write_text("existing")
        with self.assertRaises(ValueError):
            installer.install(self.source,self.destination,self.license)
        self.assertEqual(path.read_text(),"existing")
