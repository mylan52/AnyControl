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
            ACTIVE_JOBS=set(), ROOT=self.root)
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
            self.assertEqual([x["name"] for x in r.json()["filament_preheat_profiles"]],["PLA 4"])
            self.assertTrue(c.get("/health").json()["capabilities"]["filament_preheat_profiles"])
            self.assertEqual(r.json()["nozzle"],"0.4")
            self.assertTrue(r.json()["machine_selection"])
            self.assertEqual(c.get("/api/profiles").json()["machine"],KX)
            self.assertEqual(c.get("/api/profiles",params={"machine":"../../config"}).status_code,400)
            self.assertEqual(c.get("/api/profiles",params={"machine":"Anycubic Kobra S1 0.4 nozzle"}).status_code,503)
            self.assertEqual({x["machine"] for x in c.get("/api/machines").json()["machines"]},{KX,K4})

    def test_wrong_material_or_model_cannot_start_slicer(self):
        with mock.patch.object(main,"run_slice_process") as run:
            with self.assertRaises(main.HTTPException):
                main.slice_model(self.jid,{"machine":K4,"filament":"PLA X"},"Bearer test")
            with self.assertRaises(main.HTTPException):
                main.slice_model(self.jid,{"machine":"../K4"},"Bearer test")
            run.assert_not_called()

    def test_nozzle_catalog_and_manual_layer_limits_and_temperature(self):
        machine = "Anycubic Kobra 4 0.25 nozzle"
        self.put("machine/"+machine+".json", {"type":"machine","name":machine,"printer_model":policy.MACHINES[machine],
                 "instantiation":"true","nozzle_diameter":["0.25"],"min_layer_height":["0.05"],"max_layer_height":["0.18"]})
        self.put("process/base025.json", {"type":"process","name":"base025","instantiation":"false","compatible_printers":[machine]})
        self.put("process/0.10mm Standard @"+machine+".json", {"type":"process","name":"0.10mm Standard @"+machine,
                 "instantiation":"true","inherits":"base025"})
        self.put("filament/PLA 025 @"+machine+".json", {"type":"filament","name":"PLA 025 @"+machine,
                 "instantiation":"true","compatible_printers":[machine]})
        with TestClient(main.app) as c:
            r=c.get("/api/profiles",params={"machine":machine})
            self.assertEqual(r.status_code,200)
            self.assertEqual(r.json()["nozzle"],"0.25")
            self.assertEqual(r.json()["layer_height_max"],0.18)
            self.assertEqual(r.json()["layer_height_min"],0.05)
            self.assertEqual(r.json()["bed_temperature_max"],100)
            self.assertEqual(r.json()["processes"],["0.10mm Standard"])
            entry=next(x for x in c.get("/api/machines").json()["machines"] if x["machine"]==machine)
            self.assertEqual(entry["nozzle"],"0.25")
        with mock.patch.object(main,"run_slice_process") as run:
            for opts in ({"layer_height":0.28},{"layer_height":0.02},{"bed_temperature":101},{"nozzle":"0.4"},{"filament":"PLA 4"}):
                with self.subTest(opts=opts), self.assertRaises(main.HTTPException) as err:
                    main.slice_model(self.jid,{"machine":machine,**opts},"Bearer test")
                self.assertEqual(err.exception.status_code,400)
            run.assert_not_called()
        def engine(command, **kwargs):
            paths=command[command.index("--load-settings")+1].split(";")
            cfg=json.loads(Path(paths[1]).read_text())
            self.assertEqual(cfg["name"],machine)
            quality=json.loads(Path(paths[0]).read_text())
            self.assertEqual(quality["layer_height"],"0.18")
            out=Path(command[command.index("--outputdir")+1])
            (out/"plate_1.gcode").write_text(f"; printer_model = Anycubic Kobra 4\n; printer_settings_id = {machine}\n; nozzle_diameter = 0.25\n; print_settings_id = 0.10mm Standard @{machine}\n; filament_settings_id = PLA 025 @{machine}")
            return subprocess.CompletedProcess(command,0,stdout="ok",stderr="")
        with mock.patch.object(main,"run_slice_process",side_effect=engine):
            response=main.slice_model(self.jid,{"machine":machine,"nozzle":"0.25","layer_height":0.18},"Bearer test")
        self.assertEqual(response["nozzle"],"0.25")
        self.assertEqual(response["machine"],machine)

    def test_same_model_wrong_actual_nozzle_is_rejected(self):
        path=self.root/"wrong.gcode"
        machine="Anycubic Kobra X 0.6 nozzle"
        path.write_text(f"; printer_model = Anycubic Kobra X\n; printer_settings_id = {machine}\n; nozzle_diameter = 0.4\n; print_settings_id = good\n; filament_settings_id = PLA")
        self.assertFalse(policy.gcode_matches_selection(path,machine,"Anycubic Kobra X","good","PLA"))
        path.write_text(path.read_text().replace("nozzle_diameter = 0.4","nozzle_diameter = 0.6"))
        self.assertTrue(policy.gcode_matches_selection(path,machine,"Anycubic Kobra X","good","PLA"))

    def test_hotbed_override_respects_x_and_k4_manufacturer_limit(self):
        with mock.patch.object(main, "run_slice_process") as run:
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
        with mock.patch.object(main,"run_slice_process",side_effect=self.engine(KX)):
            with self.assertRaises(main.HTTPException) as err:
                main.slice_model(self.jid,{"machine":K4},"Bearer test")
        self.assertEqual(err.exception.status_code,500)
        self.assertEqual(main.read_job_metadata(self.job)["error"],"profile_mismatch")

    def test_embedded_different_filament_metadata_blocks_gcode(self):
        with mock.patch.object(main,"run_slice_process",side_effect=self.engine(K4, "PLA X @Anycubic Kobra X")):
            with self.assertRaises(main.HTTPException):
                main.slice_model(self.jid,{"machine":K4},"Bearer test")
        self.assertEqual(main.read_job_metadata(self.job)["error"],"profile_mismatch")

    def test_good_actual_engine_metadata_confirms_model(self):
        with mock.patch.object(main,"run_slice_process",side_effect=self.engine(K4)):
            result=main.slice_model(self.jid,{"machine":K4},"Bearer test")
        self.assertEqual(result["machine"],K4)
        self.assertEqual(result["machine_model"],"Anycubic Kobra 4")
        self.assertEqual(result["filament"],"PLA 4")
        self.assertFalse((self.job/"slice-process.json").exists())

    def test_archive_opt_in_and_persistence(self):
        main.write_job_metadata(self.job, {"id": self.jid, "status": "uploaded", "filename":"Mon modèle.stl"})
        with TestClient(main.app) as c, mock.patch.object(main, "run_slice_process", side_effect=self.engine(K4)):
            self.assertTrue(c.get("/api/profiles",params={"machine":K4}).json()["gcode_archive"])
            self.assertTrue(c.get("/health").json()["capabilities"]["gcode_archive"])
            path=f"/api/jobs/{self.jid}/slice"
            self.assertEqual(c.post(path,json={"machine":K4,"archive_gcode":"true"}).status_code,400)
            for option in ({},{"archive_gcode":False}):
                r=c.post(path,json={"machine":K4,**option})
                self.assertEqual(r.json()["archive"]["status"],"disabled")
                self.assertFalse((self.root/"archives").exists())
            r=c.post(path,json={"machine":K4,"archive_gcode":True})
            self.assertEqual(r.status_code,200)
            result=r.json()["archive"]
            self.assertEqual(result["status"],"saved")
            self.assertIn("Mon-modele", result["path"])
            archived=self.root/result["path"]/result["plates"][0]["filename"]
            self.assertEqual(archived.read_bytes(),c.get(f"/api/jobs/{self.jid}/gcode").content)
            self.assertEqual(c.get(f"/api/jobs/{self.jid}").json()["archive"], result)
            r=c.post(path,json={"machine":K4,"archive_gcode":True})
            self.assertNotEqual(r.json()["archive"]["path"],result["path"])
            with mock.patch.object(main.gcode_archive,"QUOTA_BYTES",0):
                r=c.post(path,json={"machine":K4,"archive_gcode":True})
                self.assertEqual(r.status_code,200)
                self.assertEqual(r.json()["archive"]["status"],"error")
                self.assertEqual(c.get(f"/api/jobs/{self.jid}/gcode").status_code,200)
        import os,time
        old=time.time()-main.JOB_RETENTION_SECONDS-10
        os.utime(self.job,(old,old))
        main.prune_old_jobs()
        self.assertFalse(self.job.exists())
        self.assertTrue(archived.exists())

    def test_failed_slice_does_not_create_archive(self):
        with mock.patch.object(main,"run_slice_process",side_effect=self.engine(KX)):
            with self.assertRaises(main.HTTPException):
                main.slice_model(self.jid,{"machine":K4,"archive_gcode":True},"Bearer test")
        self.assertFalse((self.root/"archives").exists())

    def test_multislot_requires_confirmation_and_preserves_error_identity(self):
        from test_project_filaments import fixture, COLORS
        (self.job/"model.stl").unlink()
        (self.job/"model.3mf").write_bytes(fixture())
        main.write_job_metadata(self.job,{"id":self.jid,"status":"uploaded","filename":"Painted.3mf"})
        with mock.patch.object(main,"run_slice_process") as run:
            for opts in ({"machine":KX},{"machine":KX,"confirm_same_filament_all_slots":"true"},{"machine":K4,"confirm_same_filament_all_slots":True}):
                with self.assertRaises(main.HTTPException):
                    main.slice_model(self.jid,opts,"Bearer test")
            run.assert_not_called()
        def engine(command,**kwargs):
            files=command[command.index("--load-filaments")+1].split(";")
            self.assertEqual(len(files),7)
            self.assertTrue(all(json.loads(Path(f).read_text())["name"]=="PLA X @"+KX for f in files))
            self.assertIn("--filament-colour="+";".join(COLORS),command)
            out=Path(command[command.index("--outputdir")+1])
            (out/"plate_1.gcode").write_text(f"; printer_model = Anycubic Kobra X\n; printer_settings_id = {KX}\n; nozzle_diameter = 0.4\n; print_settings_id = 0.20mm Standard @{KX}\n; filament_settings_id = Generic PLA")
            return subprocess.CompletedProcess(command,0,stdout="ok",stderr="")
        with mock.patch.object(main,"run_slice_process",side_effect=engine),self.assertRaises(main.HTTPException):
            main.slice_model(self.jid,{"machine":KX,"confirm_same_filament_all_slots":True},"Bearer test")
        meta=main.read_job_metadata(self.job)
        self.assertEqual(meta["error"],"profile_mismatch")
        self.assertEqual(meta["model_filename"],"Painted.3mf")
        self.assertEqual(meta["machine"],KX)
        self.assertEqual(meta["filament"],"PLA X")
        self.assertEqual(meta["filament_slot_count"],7)
        self.assertTrue(meta["error_detail"])
        self.assertFalse((self.root/"archives").exists())
        with TestClient(main.app) as c:
            self.assertEqual(c.get(f"/api/jobs/{self.jid}/gcode").status_code,409)
            self.assertEqual(c.get(f"/api/jobs/{self.jid}/filament-slots").json()["count"],7)

    def test_explicit_sequence_guard_rejects_stale_unconfirmed_gcode(self):
        main.write_job_metadata(self.job,{"id":self.jid,"status":"uploaded","filename":"Original.stl"})
        with TestClient(main.app) as c, mock.patch.object(main,"run_slice_process",side_effect=self.engine(K4)) as run:
            path=f"/api/jobs/{self.jid}/slice"
            for opts in ({"print_sequence":True},{"print_sequence":"by object"},{"color_mode":False},{"color_mode":"automatic"}):
                self.assertEqual(c.post(path,json={"machine":K4,**opts}).status_code,400)
            run.assert_not_called()
            self.assertTrue(c.get("/health").json()["capabilities"]["print_sequence_override"])
            self.assertTrue(c.get("/health").json()["capabilities"]["color_mode"])
            old=c.post(path,json={"machine":K4});self.assertEqual(old.status_code,200)
            result=c.post(path,json={"machine":K4,"print_sequence":"by layer","archive_gcode":True})
            self.assertEqual(result.status_code,500)
            self.assertEqual(c.get(f"/api/jobs/{self.jid}").json()["error"],"sequence_mismatch")
            self.assertEqual(c.get(f"/api/jobs/{self.jid}/gcode").status_code,409)
            self.assertFalse((self.root/"archives").exists())

    def test_explicit_monochrome_validates_actual_one_tool_and_source_untouched(self):
        from test_project_color import A,B,S
        import zipfile
        source=self.job/"model.3mf";(self.job/"model.stl").unlink()
        with zipfile.ZipFile(source,"w") as z:
            z.writestr("3D/3dmodel.model",A);z.writestr("Metadata/model_settings.config",B);z.writestr("Metadata/project_settings.config",json.dumps(S))
        original=source.read_bytes()
        main.write_job_metadata(self.job,{"id":self.jid,"status":"uploaded","filename":"Color.3mf"})
        path=self.root/"filament"/("PLA 4 @"+K4+".json")
        payload=json.loads(path.read_text());payload.update({"filament_type":["PLA"],"nozzle_temperature":["205"]});path.write_text(json.dumps(payload))
        def fake(secondary):
            def run(command,**kwargs):
                self.assertEqual(command[command.index("--load-filaments")+1].count(";"),0)
                self.assertNotEqual(Path(command[3]),source)
                self.assertEqual(main.project_filaments.inspect(Path(command[3]))["count"],1)
                out=Path(command[command.index("--outputdir")+1])
                text=f"T0\n{'T1' if secondary else ''}\n; printer_model = Anycubic Kobra 4\n; printer_settings_id = {K4}\n; nozzle_diameter = 0.4\n; print_settings_id = 0.20mm Standard @{K4}\n; filament_settings_id = PLA 4 @{K4}\n; filament_colour = #FF0000\n; filament_type = PLA\n; nozzle_temperature = 205\n; print_sequence = by layer"
                (out/"plate_1.gcode").write_text(text)
                return subprocess.CompletedProcess(command,0,stdout="ok",stderr="")
            return run
        opts={"machine":K4,"color_mode":"monochrome","print_sequence":"by layer"}
        with TestClient(main.app) as c:
            with mock.patch.object(main,"run_slice_process",side_effect=fake(True)):
                r=c.post(f"/api/jobs/{self.jid}/slice",json=opts)
                self.assertEqual(r.status_code,500)
                self.assertEqual(main.read_job_metadata(self.job)["error"],"color_mismatch")
                self.assertEqual(c.get(f"/api/jobs/{self.jid}/gcode").status_code,409)
            with mock.patch.object(main,"run_slice_process",side_effect=fake(False)):
                r=c.post(f"/api/jobs/{self.jid}/slice",json=opts);self.assertEqual(r.status_code,200,r.text)
                self.assertTrue(r.json()["monochrome_confirmed"])
                self.assertEqual(r.json()["filament_slot_count"],1)
            self.assertEqual(source.read_bytes(),original)
            self.assertFalse(list(self.job.glob(".slice-*-*")))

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
