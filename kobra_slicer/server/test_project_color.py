"""Monochrome conversion tests; exact synthetic geometry and source preservation."""
import json
import tempfile
import unittest
import zipfile
from pathlib import Path
import project_color as c
import project_filaments as pf

A=b'<model><resources><object id="7"><mesh><vertices><vertex x="1" y="2" z="3"/></vertices><triangles><triangle v1="0" v2="1" v3="2" paint_color="4" paint_supports="8" paint_seam="5"/></triangles></mesh></object></resources><build><item objectid="7" transform="1 0 0 0 1 0 0 0 1 10 20 0"/></build></model>'
B=b'<config><object id="7"><metadata key="extruder" value="2"/><part id="1"><metadata key="extruder" value="2"/><metadata key="support_filament" value="2"/></part></object><plate><metadata key="plater_id" value="1"/><metadata key="print_sequence" value="by object"/><model_instance/></plate></config>'
S={"filament_settings_id":["A","B"],"filament_colour":["#FF0000","#00FF00"],"filament_type":["PLA","PLA"],
   "filament_ids":["a","b"],"filament_self_index":["1","2"],"nozzle_temperature":["215","220"],"filament_is_mixed":["0","0"],
   "inherits_group":["p","a","b","m"],"different_settings_to_system":["","x","y",""],"flush_volumes_matrix":["0","1","2","0"],
   "print_sequence":"by layer","machine_max_acceleration_extruding":["6500","6500"],"support_filament":"2"}
F={"name":"Exact PLA","filament_id":"p","filament_type":["PLA"],"nozzle_temperature":["205"]}


class ColorTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory();self.addCleanup(temp.cleanup);self.folder=Path(temp.name);self.source=self.folder/"model.3mf"
    def make(self,settings=S,geometry=A,metadata=B,extra=None):
        with zipfile.ZipFile(self.source,"w") as z:
            z.writestr("3D/3dmodel.model",geometry);z.writestr(c.MODEL_CONFIG,metadata);z.writestr(c.PROJECT_CONFIG,json.dumps(settings));z.writestr("Metadata/notes.txt",b"preserve")
            for name,data in (extra or {}).items():z.writestr(name,data)
    def test_copy_monochrome_geometry_transforms_other_paint_and_indices(self):
        self.make();before=self.source.read_bytes()
        with c.prepare(self.source,2,c.MONO,F,self.folder) as temp:
            self.assertEqual(pf.inspect(temp)["count"],1)
            with zipfile.ZipFile(temp) as z:
                self.assertEqual(z.read("3D/3dmodel.model"),A.replace(b' paint_color="4"',b""))
                self.assertEqual(z.read(c.MODEL_CONFIG),B.replace(b'value="2"',b'value="1"'))
                self.assertEqual(z.read("Metadata/notes.txt"),b"preserve")
                settings=json.loads(z.read(c.PROJECT_CONFIG))
                self.assertEqual(settings["filament_settings_id"],["Exact PLA"])
                self.assertEqual(settings["nozzle_temperature"],["205"])
                self.assertEqual(settings["support_filament"],"1")
                self.assertEqual(settings["print_sequence"],"by layer")
                self.assertEqual(settings["machine_max_acceleration_extruding"],["6500","6500"])
            self.assertEqual(self.source.read_bytes(),before)
        self.assertFalse(temp.exists())
    def test_keep_no_copy_and_mono_refuses_unknown_custom_or_materials(self):
        for args in (
            {"settings":dict(S,filament_is_mixed=["0","1"])},
            {"settings":dict(S,before_layer_change_gcode="M600")},
            {"geometry":A.replace(b'v1="0"',b'v1="0" pid="5"')},
            {"extra":{"Metadata/custom_gcode_per_layer.xml":b'<custom_gcodes_per_layer><plate><layer/></plate></custom_gcodes_per_layer>'}},
            {"extra":{"Metadata/plate_1.gcode":b"G1 X1"}},
        ):
            self.make(**args)
            with self.subTest(args=args),self.assertRaises(c.ColorError):
                with c.prepare(self.source,2,c.MONO,F,self.folder):pass
            self.assertFalse(list(self.folder.glob(".slice-color-*")))
        self.make()
        with c.prepare(self.source,2,c.KEEP,F,self.folder) as path:self.assertEqual(path,self.source)
    def test_gcode_single_real_tool_and_vectors(self):
        gc=self.folder/"plate_1.gcode"
        base="T0\nG1 X1 E1\n; filament_colour = #FF0000\n; filament_type = PLA\n; nozzle_temperature = 205\n"
        gc.write_text(base);self.assertTrue(c.gcode_confirms_mono(gc))
        for bad in (base+"T1\n",base+"M600\n",base.replace("205","205,210"),base+"ACTIVATE_EXTRUDER EXTRUDER=extruder1\n"):
            gc.write_text(bad);self.assertFalse(c.gcode_confirms_mono(gc))
