"""Monochrome conversion tests; exact synthetic geometry and source preservation."""
import hashlib
import io
import json
import tempfile
import unittest
import zipfile
from unittest.mock import patch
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
    def test_stream_split_every_byte_and_preserve_every_other_byte(self):
        raw=b'\xef\xbb\xbf<?xml version="1.0" encoding="UTF-8"?>\n'+A.replace(
            b' paint_color="4"',b" \npaint_color = '4'").replace(b'<mesh>',b'<mesh><!-- caf\xc3\xa9 -->')
        expected=raw.replace(b" \npaint_color = '4'",b"")
        for size in (1,2,7,31,64,256,65536):
            with self.subTest(chunk=size):
                out=io.BytesIO()
                c.stream_geometry(io.BytesIO(raw),out,len(raw),chunk_size=size)
                self.assertEqual(out.getvalue(),expected)

    def test_stream_rejects_bad_geometry_and_unbounded_tokens(self):
        for raw in (A.replace(b'v1="0"',b'v1="0" pid="5"'),
                    A.replace(b'<mesh>',b'<mesh><colorgroup/>'),
                    A.replace(b'<mesh>',b'<mesh paint_color="4">'),
                    b'<!DOCTYPE model [<!ENTITY x "x">]><model>&x;</model>',
                    A[:-4],A.replace(b'<mesh>',b'<mesh>\xff'),b'<model>\x00</model>'):
            with self.subTest(raw=raw[:64]),self.assertRaises(c.ColorError):
                c.stream_geometry(io.BytesIO(raw),io.BytesIO(),len(raw),chunk_size=11)
        raw=b'<model><triangle paint_color="'+b'x'*200+b'"/></model>'
        with patch.object(c,"MAX_PENDING_XML",64),self.assertRaises(c.ColorError):
            c.stream_geometry(io.BytesIO(raw),io.BytesIO(),len(raw),chunk_size=8)
        with self.assertRaises(c.ColorError):
            c.stream_geometry(io.BytesIO(A),io.BytesIO(),len(A)+1)
        with self.assertRaises(c.ColorError):
            c.stream_geometry(io.BytesIO(A+b"x"),io.BytesIO(),len(A))

    def test_large_package_preserves_geometry_and_cancel_cleans_copy(self):
        # A ZIP with one model over 32 MiB and three over 96 MiB total.
        # Generate/read bounded blocks rather than allocating the mesh.
        triangle=b'<triangle v1="0" v2="1" v3="2" paint_supports="8" paint_seam="5" paint_color="4"/>\n'
        block=triangle*8192;clean=block.replace(b' paint_color="4"',b'')
        prefix=b'<model><resources><object id="1"><mesh><vertices/><triangles>\n'
        suffix=b'</triangles></mesh></object></resources></model>'
        blocks=52
        self.assertGreater(len(block)*blocks,32*1024**2)
        expected=hashlib.sha256(prefix)
        for _ in range(blocks):expected.update(clean)
        expected.update(suffix)
        with zipfile.ZipFile(self.source,"w",compression=zipfile.ZIP_DEFLATED) as z:
            z.writestr(c.PROJECT_CONFIG,json.dumps(S));z.writestr(c.MODEL_CONFIG,B)
            for i in range(3):
                with z.open(f"3D/Objects/object_{i}.model","w") as dst:
                    dst.write(prefix)
                    for _ in range(blocks):dst.write(block)
                    dst.write(suffix)
        original=hashlib.sha256(self.source.read_bytes()).digest()
        with c.prepare(self.source,2,c.MONO,F,self.folder) as temp:
            with zipfile.ZipFile(temp) as z:
                self.assertEqual(pf.inspect(temp)["count"],1)
                for i in range(3):
                    digest=hashlib.sha256()
                    with z.open(f"3D/Objects/object_{i}.model") as f:
                        while chunk:=f.read(64*1024):digest.update(chunk)
                    self.assertEqual(digest.digest(),expected.digest())
        self.assertEqual(hashlib.sha256(self.source.read_bytes()).digest(),original)
        class Cancel(Exception):pass
        hits=0
        def checkpoint():
            nonlocal hits
            hits+=1
            if hits==20:raise Cancel()
        with self.assertRaises(Cancel):
            with c.prepare(self.source,2,c.MONO,F,self.folder,checkpoint=checkpoint):pass
        self.assertFalse(list(self.folder.glob(".slice-color-*")))

    def test_external_p2s_schema_replaces_target_hardware_and_process_not_vector_count(self):
        settings={"version":"02.09.01.70","printer_model":"Bambu Lab P2S","printer_settings_id":"Bambu Lab P2S 0.4 nozzle",
                  "print_settings_id":"0.20mm Standard @BBL P2S",
                  "filament_settings_id":["A","B","C"],"filament_colour":["#FF0000","#00FF00","#0000FF"],
                  "filament_type":["PLA"]*3,"filament_ids":["a","b","c"],
                  "filament_multi_colour":["#AA0000"]*3,"filament_colour_type":["1"]*3,
                  "outer_wall_speed":["999"]*3,"retraction_length":["30"]*3,
                  "machine_max_acceleration_x":["99999"]*6,"printer_extruder_variant":["Foreign"]*3,
                  "print_extruder_variant":["Foreign"]*3,"filament_extruder_variant":["Foreign"]*9,
                  "counter_coef_1":["0"]*3,"filament_diameter_map":["1"]*3,"extruder_nozzle_stats_new":["foreign"],
                  "filament_velocity_adaptation_factor":["9"]*3,"hotend_cooling_rate_on_rack":["99"]*3,
                  "machine_start_gcode":"FOREIGN COMMAND","machine_end_gcode":"FOREIGN END",
                  "nozzle_temperature":["299"]*3,"post_process":[],
                  "different_settings_to_system":["foreign"]*5,"print_sequence":"by layer"}
        machine={"name":"Anycubic Kobra X 0.4 nozzle","printer_model":"Anycubic Kobra X","retraction_length":["0.8"],
                 "machine_max_acceleration_x":["10000","10000"],"machine_start_gcode":"G90"}
        process={"name":"0.20mm Standard @Anycubic Kobra X","outer_wall_speed":"200","print_sequence":"by layer"}
        result=json.loads(c.settings_mono(json.dumps(settings).encode(),3,F,machine,process))
        self.assertEqual(result["printer_settings_id"],machine["name"]);self.assertEqual(result["printer_model"],machine["printer_model"])
        self.assertEqual(result["print_settings_id"],process["name"])
        self.assertEqual(result["outer_wall_speed"],"200");self.assertEqual(result["retraction_length"],["0.8"])
        self.assertEqual(result["machine_max_acceleration_x"],["10000","10000"])
        self.assertEqual(result["nozzle_temperature"],["205"])
        self.assertEqual(result["filament_multi_colour"],[""]);self.assertEqual(result["filament_colour_type"],["1"])
        self.assertEqual(result["machine_start_gcode"],"G90");self.assertNotIn("machine_end_gcode",result)
        self.assertEqual(result["different_settings_to_system"],["","",""])
        for key in ("counter_coef_1","filament_diameter_map","extruder_nozzle_stats_new","filament_velocity_adaptation_factor","hotend_cooling_rate_on_rack","printer_extruder_variant","print_extruder_variant","filament_extruder_variant"):
            self.assertNotIn(key,result)
        for key,value in (("future_undocumented_vector",["a"]*3),("another_unknown_vector",["a"]*2),("bad<secret>key",["a"])):
            with self.assertRaises(c.ColorError) as err:
                c.settings_mono(json.dumps(dict(settings,**{key:value})).encode(),3,F,machine,process)
            self.assertNotIn("<secret>",str(err.exception))
            self.assertIn(key if "<" not in key else "clé non conforme",str(err.exception))
        with self.assertRaises(c.ColorError):
            c.settings_mono(json.dumps(dict(settings,post_process=["foreign.sh"])).encode(),3,F,machine,process)

    def test_gcode_single_real_tool_and_vectors(self):
        gc=self.folder/"plate_1.gcode"
        base="T0\nG1 X1 E1\n; filament_colour = #FF0000\n; filament_type = PLA\n; nozzle_temperature = 205\n"
        gc.write_text(base);self.assertTrue(c.gcode_confirms_mono(gc))
        for bad in (base+"T1\n",base+"M600\n",base.replace("205","205,210"),base+"ACTIVATE_EXTRUDER EXTRUDER=extruder1\n"):
            gc.write_text(bad);self.assertFalse(c.gcode_confirms_mono(gc))
