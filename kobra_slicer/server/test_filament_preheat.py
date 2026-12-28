import json
import tempfile
import unittest
from pathlib import Path
import slicer_profiles as p

class PreheatTests(unittest.TestCase):
    def setUp(self):
        d=tempfile.TemporaryDirectory();self.addCleanup(d.cleanup);self.root=Path(d.name)
        self.machine=self.write("machine",{"printer_model":"Anycubic Kobra X","default_bed_type":"Textured PEI Plate"})
        self.process=self.write("process",{})
        base=self.write("base",{"filament_type":["PLA"],"nozzle_temperature":["205"],"nozzle_temperature_initial_layer":["215"],"nozzle_temperature_range_low":["190"],"nozzle_temperature_range_high":["230"],"textured_plate_temp":["60"],"textured_plate_temp_initial_layer":["65"]})
        self.pla=self.write("pla",{"inherits":"base"})
        self.bad=self.write("bad",{"inherits":"base","nozzle_temperature":["205"],"nozzle_temperature_range_low":["230"],"textured_plate_temp":["110"]})
        self.ambiguous=self.write("ambiguous",{"inherits":"base","nozzle_temperature":["205","220"]})
    def write(self,name,data):
        path=self.root/(name+".json");path.write_text(json.dumps(data));return path
    def presets(self,model,process=None):
        return p.Presets(model+" 0.4 nozzle",model,"0.4",self.machine,{"standard":process or self.process},{"PLA exact":self.pla,"inconsistent":self.bad,"multi":self.ambiguous},.08,.32)
    def test_exact_inheritance_and_no_unsafe_targets(self):
        rows=p.filament_preheat_profiles(self.presets("Anycubic Kobra X"))
        self.assertEqual(rows[0],{"name":"PLA exact","material":"PLA","nozzle_temperature":205,"bed_temperature":60,"bed_type":"Textured PEI Plate"})
        self.assertIsNone(rows[1]["nozzle_temperature"]);self.assertIsNone(rows[1]["bed_temperature"])
        self.assertIsNone(rows[2]["nozzle_temperature"])
    def test_model_limit_unknown_and_exact_machine_bed(self):
        rows=p.filament_preheat_profiles(self.presets("Anycubic Chiron"))
        self.assertEqual(len(rows),3);self.assertIsNone(rows[0]["nozzle_temperature"]);self.assertIsNone(rows[0]["bed_temperature"])
        rows=p.filament_preheat_profiles(self.presets("Anycubic Kobra 2"))
        self.assertEqual(rows[0]["bed_temperature"],60)
        process=self.write("cool",{"curr_bed_type":"Cool Plate"})
        rows=p.filament_preheat_profiles(self.presets("Anycubic Kobra 2",process))
        self.assertIsNone(rows[0]["bed_temperature"])
