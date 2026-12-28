"""Ingress security and shared web/Android API regression tests."""
import json
import os
import tempfile
import time
import unittest
from pathlib import Path
from unittest import mock

from fastapi.testclient import TestClient

_TMP = tempfile.TemporaryDirectory()
os.environ.setdefault("KOBRA_DATA_DIR", _TMP.name)
import main
import web_ui

BASE = "/api/hassio_ingress/" + "a" * 48
ADMIN = {"X-Ingress-Path": BASE, "X-Remote-User-Id": "a" * 32,
         "X-Remote-User-Groups": "system-admin", "X-Any-Control": "1"}
ARCHIVE = "20261228-030000Z-model-0123456789abcdef-" + "0" * 32
FILENAME = "model-plateau-01.gcode"


class IngressTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        jobs = self.root / "jobs"
        jobs.mkdir()
        for key, value in [("ROOT", self.root), ("JOBS", jobs), ("CONFIG", self.root)]:
            p = mock.patch.object(main, key, value)
            p.start()
            self.addCleanup(p.stop)
        peer = mock.patch.object(web_ui, "SUPERVISOR_IP", "198.51.100.2")
        peer.start()
        self.addCleanup(peer.stop)
        self.admin = TestClient(main.app, client=(web_ui.SUPERVISOR_IP, 50000), headers=ADMIN)
        self.lan = TestClient(main.app, client=("198.51.100.3", 50000), headers=ADMIN)
        self.addCleanup(self.admin.close)
        self.addCleanup(self.lan.close)

    def test_proxy_resolution_pins_single_private_address_and_fails_closed(self):
        def answer(addr):
            return [(web_ui.socket.AF_INET,web_ui.socket.SOCK_STREAM,6,"",(addr,80))]
        # Standard test-network addresses, not real network records.
        for value in (answer("127.0.0.1"),answer("8.8.8.8"),answer("0.0.0.0"),[],answer("198.51.100.2")+answer("198.51.100.3")):
            with mock.patch.object(web_ui.socket,"getaddrinfo",return_value=value):
                self.assertIsNone(web_ui.resolve_supervisor_peer())
        with mock.patch.object(web_ui.socket,"getaddrinfo",side_effect=OSError):
            self.assertIsNone(web_ui.resolve_supervisor_peer())
        with mock.patch.object(web_ui.socket,"getaddrinfo",return_value=answer("198.51.100.2")):
            self.assertEqual(web_ui.resolve_supervisor_peer(),"198.51.100.2")
        with mock.patch.object(web_ui,"SUPERVISOR_IP",None):
            self.assertEqual(self.admin.get("/").status_code,403)
            self.assertEqual(self.lan.get("/health").status_code,200)

    def test_direct_lan_cannot_spoof_admin_or_forwarded_ip(self):
        for path in ["/","/web/app.js","/web/model-preview.js","/web-api/jobs/abcdef0123456789/preview","/web-api/overview","/web-api/printers","/web-api/machines","/web-api/jobs","/web-api/archives"]:
            with self.subTest(path=path):
                r = self.lan.get(path, headers={"X-Forwarded-For": web_ui.SUPERVISOR_IP, "Forwarded": "for="+web_ui.SUPERVISOR_IP})
                self.assertEqual(r.status_code, 403)

    def test_missing_user_group_or_malformed_prefix_rejected(self):
        for header, value in [("X-Remote-User-Id", ""), ("X-Remote-User-Groups","system-users"),
                              ("X-Remote-User-Groups","not-system-admin"), ("X-Ingress-Path","//external.example"),
                              ("X-Ingress-Path",BASE + '/" onclick="alert(1)')]:
            self.assertEqual(self.admin.get("/", headers={header:value}).status_code, 403)

    def test_request_without_csrf_rejected_before_upload(self):
        with mock.patch.object(main, "upload_data") as upload:
            response = self.admin.post("/web-api/models", headers={"X-Any-Control":""}, files={"file":("a.stl", b"a")})
            self.assertEqual(response.status_code, 403)
            upload.assert_not_called()

    def test_cancel_ingress_security_and_terminal_conflict(self):
        job="abcdef1234567890";folder=main.JOBS/job;folder.mkdir()
        main.write_job_metadata(folder,{"id":job,"status":"slicing"})
        path=f"/web-api/jobs/{job}/cancel"
        with self.assertRaises(main.HTTPException):
            with main.slice_guard(job):
                self.assertEqual(self.lan.post(path).status_code,403)
                self.assertEqual(self.admin.post(path,headers={"X-Any-Control":""}).status_code,403)
                self.assertEqual(self.admin.post(path).json(),{"id":job,"status":"cancel_requested"})
                self.assertEqual(self.admin.get(f"/web-api/jobs/{job}").json()["status"],"cancel_requested")
        self.assertEqual(self.admin.post(path).json(),{"id":job,"status":"cancelled"})
        main.write_job_metadata(folder,{"id":job,"status":"sliced"})
        self.assertEqual(self.admin.post(path).status_code,409)

    def test_gcode_preview_exact_job_plate_and_archive_read_only(self):
        from test_gcode_preview import HEADER
        job="abcdef1234567890"
        folder=main.JOBS/job;folder.mkdir();(folder/"output").mkdir()
        gc=(HEADER+";TYPE:Support\nG1 X10 E1\n").encode()
        other=(HEADER+";TYPE:Outer wall\nG1 Y20 E1\n").encode()
        first=folder/"output/plate_1.gcode";first.write_bytes(gc)
        second=folder/"output/plate_2.gcode";second.write_bytes(other)
        main.write_job_metadata(folder,{"id":job,"status":"sliced","gcode":first.name,"gcodes":[
            {"plate":1,"filename":first.name,"size":len(gc)},{"plate":2,"filename":second.name,"size":len(other)}]})
        path=f"/web-api/jobs/{job}/gcode-preview"
        self.assertEqual(self.lan.get(path+"?plate=1").status_code,403)
        a=self.admin.get(path+"?plate=1");b=self.admin.get(path+"?plate=2")
        self.assertEqual(a.status_code,200);self.assertEqual(b.status_code,200)
        self.assertEqual(a.json()["categories"][2],1);self.assertEqual(b.json()["categories"][5],1)
        self.assertNotEqual(a.json()["paths"],b.json()["paths"])
        self.assertEqual(self.admin.get(path+"?plate=3").status_code,404)
        self.assertEqual(self.admin.get(path+"?plate=0").status_code,400)
        self.assertEqual(first.read_bytes(),gc);self.assertEqual(second.read_bytes(),other)
        archive=self.root/"archives"/ARCHIVE;archive.mkdir(parents=True)
        archived=archive/FILENAME;archived.write_bytes(gc)
        archive_path=f"/web-api/archives/{ARCHIVE}/{FILENAME}/preview"
        self.assertEqual(self.lan.get(archive_path).status_code,403)
        self.assertEqual(self.admin.get(archive_path).json()["paths"],a.json()["paths"])
        archived.unlink();archived.symlink_to(first)
        self.assertEqual(self.admin.get(archive_path).status_code,404)
        first.unlink();first.symlink_to(second)
        self.assertEqual(self.admin.get(path+"?plate=1").status_code,404)
        self.assertEqual(second.read_bytes(),other)
        self.assertEqual(self.admin.post(path+"?plate=2",json={}).status_code,405)

    def test_ui_and_assets_use_safe_base_and_headers(self):
        r = self.admin.get("/")
        self.assertEqual(r.status_code, 200)
        self.assertIn(f'<base href="{BASE}/">', r.text)
        self.assertIn("<title>Any Slicer · Atelier</title>", r.text)
        self.assertIn("Partagés avec Any Control", r.text)
        self.assertIn("frame-ancestors 'self'", r.headers["content-security-policy"])
        for asset in ["app.js","style.css","model-preview.js","gcode-preview.js"]:
            r = self.admin.get("/web/"+asset)
            self.assertEqual(r.status_code, 200)
            self.assertEqual(r.headers["cache-control"], "no-store")
        self.assertEqual(self.admin.get("/web/main.py").status_code, 404)

    def test_printer_overview_private_read_only_and_image(self):
        with mock.patch("printer_overview.snapshot", return_value={"items":[], "checked_at":"2026-12-28T04:11:00Z"}) as read:
            self.assertEqual(self.lan.get("/web-api/printers").status_code,403)
            read.assert_not_called()
            self.assertEqual(self.admin.get("/web-api/printers").json()["items"],[])
            read.assert_called_once()
            self.assertEqual(self.admin.post("/web-api/printers").status_code,405)
        with mock.patch("printer_overview.snapshot",side_effect=web_ui.printer_overview.OverviewError("HA indisponible")):
            self.assertEqual(self.admin.get("/web-api/printers").status_code,503)
        self.assertEqual(self.admin.get("/web/printer_kobra_x.webp").headers["content-type"],"image/webp")
        self.assertEqual(self.lan.get("/web/printer_kobra_x.webp").status_code,403)

    def test_original_api_bearer_required_even_from_ingress(self):
        for path in ["/api/machines","/api/profiles"]:
            self.assertEqual(self.admin.get(path).status_code, 401)
        self.assertEqual(self.lan.get("/health").status_code, 200)

    def test_job_listing_without_retention_touch(self):
        folder = main.JOBS / "abcdef0123456789"
        folder.mkdir()
        (folder/"job.json").write_text(json.dumps({"id":folder.name,"status":"slicing","model_filename":"<img>.stl"}))
        old = time.time() - 86400
        os.utime(folder,(old,old))
        outside = self.root/"outside"
        outside.mkdir()
        (outside/"job.json").write_text('{"status":"sliced"}')
        (main.JOBS/"1234567890abcdef").symlink_to(outside,target_is_directory=True)
        data = self.admin.get("/web-api/jobs").json()
        self.assertEqual(data["total"],1)
        self.assertEqual(data["items"][0]["status"],"interrupted")
        self.assertEqual(data["items"][0]["filename"],"<img>.stl")
        self.assertAlmostEqual(folder.stat().st_mtime,old,places=3)
        self.assertEqual(self.admin.get("/web-api/jobs?offset=-1").status_code,400)

    def test_upload_and_shared_jobs_visible(self):
        r=self.admin.post("/web-api/models",files={"file":("model.stl",b"solid model\nendsolid model")})
        self.assertEqual(r.status_code,200)
        job=r.json()["job_id"]
        self.assertEqual(self.admin.get("/web-api/jobs/"+job).json()["status"],"uploaded")
        self.assertEqual(self.admin.get("/web-api/jobs").json()["items"][0]["id"],job)
        self.assertEqual(self.admin.post("/web-api/models",files={"file":("file.exe",b"no")}).status_code,415)
        self.assertEqual(self.admin.post("/web-api/models",files={"file":("file.stl",b"")}).status_code,422)

    def test_preview_requires_ingress_preserves_original_and_handles_errors(self):
        from test_model_preview import BINARY, package, TRI
        for filename, body, triangles in (
            ("sample.stl",BINARY,1),
            ("sample.3mf",package(f"<object id='1'>{TRI}</object>","<item objectid='1'/>").getvalue(),1),
        ):
            upload=self.admin.post("/web-api/models",files={"file":(filename,body)})
            job=upload.json()["job_id"]
            path=f"/web-api/jobs/{job}/preview"
            self.assertEqual(self.lan.get(path).status_code,403)
            r=self.admin.get(path)
            self.assertEqual(r.status_code,200)
            self.assertEqual(r.json()["triangles"],triangles)
            self.assertEqual((main.JOBS/job/("model"+Path(filename).suffix)).read_bytes(),body)
        upload=self.admin.post("/web-api/models",files={"file":("broken.stl",b"bad model")})
        self.assertEqual(self.admin.get("/web-api/jobs/"+upload.json()["job_id"]+"/preview").status_code,422)

    def test_slice_requires_explicit_machine_and_nozzle_then_shared_validation(self):
        with mock.patch.object(main,"slice_data",return_value={"status":"sliced"}) as core:
            path="/web-api/jobs/abcdef0123456789/slice"
            self.assertEqual(self.admin.post(path,json={}).status_code,400)
            self.assertEqual(self.admin.post(path,json={"machine":"fake"}).status_code,400)
            core.assert_not_called()
            self.assertEqual(self.admin.post(path,json={"machine":"exact","nozzle":0.4}).status_code,200)
            core.assert_called_once_with("abcdef0123456789",{"machine":"exact","nozzle":0.4})

    def test_archive_list_and_download_reject_links_and_traversal(self):
        archive = self.root / "archives" / ARCHIVE
        archive.mkdir(parents=True)
        payload = b"G90\n; exact bytes\n"
        (archive/FILENAME).write_bytes(payload)
        secret = self.root / "secret.txt"
        secret.write_text("secret")
        (archive/"evil-plateau-02.gcode").symlink_to(secret)
        (archive/"notes.txt").write_text("not a gcode")
        (self.root/"archives"/".staging-unpublished").mkdir()
        data = self.admin.get("/web-api/archives").json()
        self.assertEqual(data["total"],1)
        self.assertEqual(data["items"][0]["files"],[{"filename":FILENAME,"size":len(payload)}])
        r=self.admin.get(f"/web-api/archives/{ARCHIVE}/{FILENAME}")
        self.assertEqual(r.content,payload)
        self.assertIn("attachment",r.headers["content-disposition"])
        self.assertEqual(self.admin.get(f"/web-api/archives/{ARCHIVE}/evil-plateau-02.gcode").status_code,404)
        self.assertEqual(self.admin.get(f"/web-api/archives/{ARCHIVE}/notes.txt").status_code,404)
        self.assertEqual(self.lan.get(f"/web-api/archives/{ARCHIVE}/{FILENAME}").status_code,403)
        self.assertEqual(self.admin.get("/web-api/archives/../secret.txt").status_code,404)

    def test_archive_root_symlink_rejected(self):
        external=self.root/"outside"
        external.mkdir()
        (self.root/"archives").symlink_to(external,target_is_directory=True)
        self.assertEqual(self.admin.get("/web-api/archives").status_code,503)

    def test_web_does_not_expose_printer_actions(self):
        for path in ["/web-api/printer/status","/web-api/printer/identify","/web-api/printer/certificate"]:
            self.assertEqual(self.admin.get(path).status_code,404)

if __name__=="__main__":
    unittest.main()
