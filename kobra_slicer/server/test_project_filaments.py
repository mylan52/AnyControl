"""Regression tests for exact ordered filament slots; no printer/HA contact."""
import io
import json
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock
import project_filaments as pf
import slicer_profiles as policy

COLORS=["#FF0000","#00FF00","#0000FF","#EEEEEE","#111111","#FF00FF","#00FFFF"]
SLOTS={"filament_settings_id":["Generic PLA"]*7,"filament_colour":COLORS,"filament_ids":["id"]*7,"filament_type":["PLA"]*7}
MODEL=b"<model><resources><object id='1'/></resources></model>"


def fixture(settings=SLOTS, extruder=7, model=MODEL):
    out=io.BytesIO()
    with zipfile.ZipFile(out,"w",compression=zipfile.ZIP_DEFLATED) as z:
        z.writestr("3D/3dmodel.model",model)
        if settings is not None:
            z.writestr("Metadata/project_settings.config",json.dumps(settings))
        z.writestr("Metadata/model_settings.config",f"<config><object><metadata key='extruder' value='{extruder}'/></object></config>")
    return out.getvalue()


class SlotTests(unittest.TestCase):
    def setUp(self):
        temp=tempfile.TemporaryDirectory();self.addCleanup(temp.cleanup);self.file=Path(temp.name)/"project.3mf"
    def inspect(self,payload):
        self.file.write_bytes(payload)
        return pf.inspect(self.file)
    def test_exact_slots_colors(self):
        self.assertEqual(self.inspect(fixture()),{"count":7,"colors":COLORS,"source_profiles":["Generic PLA"]*7,"source_colors":COLORS})
        self.assertEqual(self.inspect(fixture(None,1)),{"count":1,"colors":[],"source_profiles":[None],"source_colors":[None]})
    def test_source_labels_sanitized_and_single_color_known(self):
        single={"filament_settings_id":["Vendor PLA"],"filament_colour":["#AABBCC"]}
        self.assertEqual(self.inspect(fixture(single,1)),{"count":1,"colors":[],"source_profiles":["Vendor PLA"],"source_colors":["#AABBCC"]})
        single["filament_settings_id"]=["bad/secret\nname"]
        self.assertEqual(self.inspect(fixture(single,1))["source_profiles"],[None])
    def test_reject_ambiguous_metadata_paint_and_invalid_slot(self):
        for body in (
            fixture(dict(SLOTS,filament_colour=COLORS[:-1])),
            fixture(dict(SLOTS,filament_settings_id=["Generic PLA"]*20)),
            fixture(dict(SLOTS,filament_colour=["';--evil"]*7)),
            fixture(SLOTS,8),
            fixture(None,7),
            fixture(None,1,b'<model><triangle paint_color="4"/></model>'),
            fixture(None,1,b'<model><basematerials><base displaycolor="#FF0000"/><base displaycolor="#00FF00"/></basematerials></model>'),
        ):
            with self.subTest(body=body[:10]),self.assertRaises(pf.ProjectError):self.inspect(body)
    def test_metadata_bound(self):
        with mock.patch.object(pf,"MAX_METADATA",1),self.assertRaises(pf.ProjectError):
            self.inspect(fixture())
    def test_exact_gcode_vectors(self):
        path=self.file.with_suffix(".gcode");machine=policy.LEGACY_MACHINE;process="Standard";name="Exact PLA"
        base=f"; printer_settings_id = {machine}\n; printer_model = Anycubic Kobra X\n; nozzle_diameter = 0.4\n; print_settings_id = {process}\n"
        def check(ids,colors=COLORS,extra=""):
            path.write_text(base+"; filament_settings_id = "+";".join(f'"{v}"' for v in ids)+"\n; filament_colour = "+";".join(colors)+"\n"+extra)
            return policy.gcode_matches_selection(path,machine,"Anycubic Kobra X",process,[name]*7,COLORS)
        self.assertTrue(check([name]*7))
        self.assertFalse(check([name]+["Generic PLA"]*6))
        self.assertFalse(check([name]*6))
        self.assertFalse(check([name]*7,list(reversed(COLORS))))
        self.assertFalse(check([name]*7,extra="; filament_settings_id = Generic PLA\n"))
        path.write_text(base+'; filament_settings_id = "A";"B"\n')
        self.assertTrue(policy.gcode_matches_selection(path,machine,"Anycubic Kobra X",process,["A","B"]))
        self.assertFalse(policy.gcode_matches_selection(path,machine,"Anycubic Kobra X",process,["B","A"]))
