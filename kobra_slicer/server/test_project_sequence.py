"""Sequence override and collision classification: synthetic files only."""
import json
import tempfile
import unittest
import zipfile
from pathlib import Path
import project_sequence as p

CONFIG=b"""<?xml version="1.0" encoding="UTF-8"?>
<config>
  <object id="1"><metadata key="print_sequence" value="by object"/><metadata key="name" value="preserve"/></object>
  <plate><metadata key="plater_id" value="1"/><metadata value='by object' key='print_sequence'/><model_instance/></plate>
  <plate><metadata key="plater_id" value="2"/><metadata key="print_sequence" value="by object"/><model_instance/></plate>
</config>"""


class SequenceTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory();self.addCleanup(temp.cleanup);self.folder=Path(temp.name);self.source=self.folder/"model.3mf"
    def make(self,raw=CONFIG,global_sequence="by layer"):
        with zipfile.ZipFile(self.source,"w") as z:
            z.writestr(p.MODEL_CONFIG,raw);z.writestr(p.PROJECT_CONFIG,json.dumps({"print_sequence":global_sequence,"other":[1,2]}));z.writestr("3D/3dmodel.model",b"unchanged geometry")
    def test_selected_plate_surgical_and_original_unchanged(self):
        self.make();original=self.source.read_bytes();plan=p.inspect(self.source)
        self.assertEqual(plan.info()["plates"],[{"plate":1,"sequence":"by object"},{"plate":2,"sequence":"by object"}])
        with p.prepare(self.source,plan,2,p.MODE_LAYER,self.folder) as (temp,rewritten):
            self.assertEqual(rewritten,[2]);self.assertNotEqual(temp,self.source)
            with zipfile.ZipFile(temp) as z,zipfile.ZipFile(self.source) as old:
                new=z.read(p.MODEL_CONFIG)
                expected=CONFIG.rsplit(b'value="by object"',1)
                self.assertEqual(new,expected[0]+b'value="by layer"'+expected[1])
                for name in old.namelist():
                    if name!=p.MODEL_CONFIG:self.assertEqual(z.read(name),old.read(name))
            self.assertEqual(self.source.read_bytes(),original)
        self.assertFalse(temp.exists())
    def test_project_default_no_copy_and_all_explicit(self):
        self.make(global_sequence="by object");plan=p.inspect(self.source)
        with p.prepare(self.source,plan,0,p.MODE_PROJECT,self.folder) as (path,changed):
            self.assertEqual(path,self.source);self.assertEqual(changed,[])
        with p.prepare(self.source,plan,0,p.MODE_LAYER,self.folder) as (path,changed):
            self.assertEqual(changed,[1,2]);self.assertTrue(all(x.sequence=="by layer" for x in p.inspect(path).plates))
        self.assertEqual(p.inspect(self.source).global_sequence,"by object")
        with self.assertRaises(p.SequenceError):plan.targets(3)
    def test_reject_ambiguous_plate_and_unknown_order(self):
        for raw in (CONFIG.replace(b'value="2"',b'value="1"'),CONFIG.replace(b'by object',b'unknown'),b"<!DOCTYPE x><config/>"):
            self.make(raw)
            with self.assertRaises(p.SequenceError):p.inspect(self.source)
    def test_exact_gcode_marker_and_sanitized_collision(self):
        gc=self.folder/"plate_1.gcode"
        gc.write_text("G1 X1\n; print_sequence = by layer\n");self.assertTrue(p.gcode_confirms_layer(gc))
        gc.write_text("; print_sequence = by layer\n; print_sequence = by object\n");self.assertFalse(p.gcode_confirms_layer(gc))
        (self.folder/"result.json").write_text(json.dumps({"return_code":-63,"plate_index":2,"error_string":"/private/path private-user-data"}))
        code,msg=p.collision_error(self.folder,"private/path",193)
        self.assertEqual(code,"sequential_collision");self.assertIn("plateau 2",msg);self.assertIn("Par couche",msg);self.assertNotIn("private",msg)
