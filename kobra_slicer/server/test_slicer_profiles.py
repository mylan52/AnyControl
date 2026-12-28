"""Model-selection tests use synthetic presets, no printer or Home Assistant."""
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock
import subprocess
from fastapi.testclient import TestClient
import main
import slicer_profiles as policy

KX = policy.LEGACY_MACHINE
K4 = "Anycubic Kobra 4 0.4 nozzle"


class ModelTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        for key in ("machine", "process", "filament", "jobs", "config"):
            (self.root/key).mkdir()
        self.orca = self.root/"engine"
        self.orca.touch()
        self.fixture(KX, "PLA X")
        self.fixture(K4, "PLA 4")
        self.jid = "0123456789abcdef"
        self.job = self.root/"jobs"/self.jid
        self.job.mkdir()
        (self.job/"model.stl").write_text("fixture")
        main.write_job_metadata(self.job,{"id": self.jid, "status":"uploaded"})
        patcher = mock.patch.multiple(main, MACHINE_DIR=self.root/"machine", PROCESS_DIR=self.root/"process",
            FILAMENT_DIR=self.root/"filament", JOBS=self.root/"jobs", CONFIG=self.root/"config", ORCA=self.orca,
            ACTIVE_JOBS=set())
        patcher.start()
        self.addCleanup(patcher.stop)
        auth=mock.patch.object(main,"authorize",return_value=None)
        auth.start()
        self.addCleanup(auth.stop)

    def put(self, rel, obj):
        p = self.root/rel
        p.write_text(json.dumps(obj))
        return p

    def fixture(self, machine, material):
        self.put("machine/"+machine+".json", {"type":"machine","name":machine,"printer_model":policy.MACHINES[machine],
                 "instantiation":"true","nozzle_diameter":["0.4"]})
        self.put("process/0.20mm Standard @"+machine+".json",{"type":"process","instantiation":"true",
                 "name":"0.20mm Standard @"+machine,"compatible_printers":[machine]})
        self.put("filament/"+material+" @"+machine+".json",{"type":"filament","instantiation":"true",
                 "name":material+" @"+machine,"compatible_printers":[machine]})

    def test_api_filters_exact_models(self):
        with TestClient(main.app) as c:
            r=c.get("/api/profiles",params={"machine":K4})
            self.assertEqual(r.status_code,200)
            self.assertEqual(r.json()["machine"],K4)
            self.assertEqual(r.json()["filaments"],["PLA 4"])
            self.assertEqual(r.json()["nozzle"],"0.4")
            self.assertTrue(r.json()["machine_selection"])
            self.assertEqual(c.get("/api/profiles").json()["machine"],KX)
            self.assertEqual(c.get("/api/profiles",params={"machine":"../../config"}).status_code,400)
            self.assertEqual(c.get("/api/profiles",params={"machine":"Anycubic Kobra S1 0.4 nozzle"}).status_code,503)
            self.assertEqual({x["machine"] for x in c.get("/api/machines").json()["machines"]},{KX,K4})

    def test_wrong_material_or_model_cannot_start_slicer(self):
        with mock.patch.object(main.subprocess,"run") as run:
            with self.assertRaises(main.HTTPException):
                main.slice_model(self.jid,{"machine":K4,"filament":"PLA X"},"Bearer test")
            with self.assertRaises(main.HTTPException):
                main.slice_model(self.jid,{"machine":"../K4"},"Bearer test")
            run.assert_not_called()

    def test_hotbed_override_respects_x_and_k4_manufacturer_limit(self):
        with mock.patch.object(main.subprocess, "run") as run:
            for machine in (KX, K4):
                with self.assertRaises(main.HTTPException) as error:
                    main.slice_model(self.jid, {"machine": machine, "bed_temperature": 101}, "Bearer test")
                self.assertEqual(error.exception.status_code, 400)
            run.assert_not_called()

    def engine(self, machine, filament=None):
        def run(command, **kwargs):
            paths=command[command.index("--load-settings")+1].split(";")
            cfg=json.loads(Path(paths[1]).read_text())
            self.assertEqual(cfg["name"],K4)
            self.assertEqual(cfg["printer_model"],"Anycubic Kobra 4")
            out=Path(command[command.index("--outputdir")+1])
            (out/"plate_1.gcode").write_text(f"; printer_model = {policy.MACHINES[machine]}\n; printer_settings_id = {machine}\n; nozzle_diameter = 0.4\n; print_settings_id = 0.20mm Standard @{K4}\n; filament_settings_id = {filament or ('PLA 4 @'+K4)}")
            return subprocess.CompletedProcess(command,0,stdout="ok",stderr="")
        return run

    def test_wrong_actual_engine_metadata_blocks_gcode(self):
        with mock.patch.object(main.subprocess,"run",side_effect=self.engine(KX)):
            with self.assertRaises(main.HTTPException) as err:
                main.slice_model(self.jid,{"machine":K4},"Bearer test")
        self.assertEqual(err.exception.status_code,500)
        self.assertEqual(main.read_job_metadata(self.job)["error"],"profile_mismatch")

    def test_embedded_different_filament_metadata_blocks_gcode(self):
        with mock.patch.object(main.subprocess,"run",side_effect=self.engine(K4, "PLA X @Anycubic Kobra X")):
            with self.assertRaises(main.HTTPException):
                main.slice_model(self.jid,{"machine":K4},"Bearer test")
        self.assertEqual(main.read_job_metadata(self.job)["error"],"profile_mismatch")

    def test_good_actual_engine_metadata_confirms_model(self):
        with mock.patch.object(main.subprocess,"run",side_effect=self.engine(K4)):
            result=main.slice_model(self.jid,{"machine":K4},"Bearer test")
        self.assertEqual(result["machine"],K4)
        self.assertEqual(result["machine_model"],"Anycubic Kobra 4")
        self.assertEqual(result["filament"],"PLA 4")
        self.assertFalse((self.job/"slice-process.json").exists())

    def test_inheritance_is_explicit_and_no_cross_machine_conditions(self):
        self.put("process/base.json",{"name":"base","infill":15})
        leaf=self.put("process/leaf.json",{"name":"leaf","inherits":"base","infill":25})
        self.assertEqual(policy.flatten_preset(leaf)["infill"],25)
        self.assertEqual(policy.flatten_preset(leaf)["inherits"],"")
        self.put("process/base.json",{"name":"base","inherits":"leaf"})
        with self.assertRaises(ValueError): policy.flatten_preset(leaf)
        self.put("process/foreign.json",{"type":"process","name":"wrong","instantiation":"true","compatible_printers":[K4],
                 "compatible_printers_condition":"unsupported_condition"})
        self.assertNotIn("wrong",main.machine_presets(K4).processes)
