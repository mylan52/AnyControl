"""Authenticated re-export of uploaded original only; no physical printer contact."""
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock
from fastapi.testclient import TestClient
_TMP = tempfile.TemporaryDirectory()
os.environ.setdefault("KOBRA_DATA_DIR", _TMP.name)
import main
import web_ui

ADMIN = {"X-Ingress-Path": "/api/hassio_ingress/" + "a" * 48,
         "X-Remote-User-Id": "a" * 32, "X-Remote-User-Groups": "system-admin",
         "X-Any-Control": "1"}

class TransferExportTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root=Path(self.temp.name)
        jobs=self.root/"jobs"; jobs.mkdir()
        patch=mock.patch.object(main,"JOBS",jobs)
        patch.start();self.addCleanup(patch.stop)
        peer=mock.patch.object(web_ui,"SUPERVISOR_IP","198.51.100.2")
        peer.start();self.addCleanup(peer.stop)
        self.admin=TestClient(main.app,client=(web_ui.SUPERVISOR_IP,50000),headers=ADMIN)
        self.lan=TestClient(main.app,client=("198.51.100.3",50000),headers=ADMIN)
        self.addCleanup(self.admin.close);self.addCleanup(self.lan.close)

    def test_exact_original_export_and_safe_name(self):
        payload=b"solid test\nendsolid test"
        res=self.admin.post("/web-api/models",files={"file":("pièce + test.stl",payload)})
        self.assertEqual(res.status_code,200)
        job=res.json()["job_id"]
        response=self.admin.get(f"/web-api/jobs/{job}/model")
        self.assertEqual(response.status_code,200)
        self.assertEqual(response.content,payload)
        self.assertIn("piece-test.stl",response.headers["content-disposition"])
        self.assertEqual(self.lan.get(f"/web-api/jobs/{job}/model").status_code,403)
        self.assertEqual(self.admin.get("/web/transfer.js").status_code,200)

    def test_symlink_and_ambiguous_source_rejected(self):
        job=self.admin.post("/web-api/models",files={"file":("test.stl",b"model")}).json()["job_id"]
        folder=main.JOBS/job
        (folder/"model.3mf").write_bytes(b"second")
        self.assertEqual(self.admin.get(f"/web-api/jobs/{job}/model").status_code,404)
        (folder/"model.3mf").unlink()
        (folder/"model.stl").unlink()
        secret=self.root/"secret";secret.write_text("not a model")
        (folder/"model.stl").symlink_to(secret)
        self.assertEqual(self.admin.get(f"/web-api/jobs/{job}/model").status_code,404)

    def test_missing_and_empty_source(self):
        job=self.admin.post("/web-api/models",files={"file":("test.3mf",b"zip")}).json()["job_id"]
        path=main.JOBS/job/"model.3mf"
        path.write_bytes(b"")
        self.assertEqual(self.admin.get(f"/web-api/jobs/{job}/model").status_code,404)
        path.unlink()
        self.assertEqual(self.admin.get(f"/web-api/jobs/{job}/model").status_code,404)
if __name__=="__main__": unittest.main()
