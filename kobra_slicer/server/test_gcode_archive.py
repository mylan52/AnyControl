"""Filesystem tests only; never contact a printer or HA."""
import os
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import gcode_archive as archive


class ArchiveTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.output = self.root / "output"
        self.output.mkdir()
        self.plates = []
        for n in (1, 3):
            name = f"plate_{n}.gcode"
            data = f"; plate {n}\nG28\n".encode()
            (self.output / name).write_bytes(data)
            self.plates.append({"plate": n, "filename": name, "size": len(data)})

    def save(self, plates=None):
        with archive.archive(self.root, self.output, "test-job", "../Modèle / échantillon", self.plates if plates is None else plates) as result:
            return result

    def test_atomic_unique_multi_plate_exact_bytes(self):
        first, second = self.save(), self.save()
        self.assertEqual(first["status"], "saved")
        self.assertNotEqual(first["path"], second["path"])
        for src, dst in zip(self.plates, first["plates"]):
            self.assertEqual(src["plate"], dst["plate"])
            self.assertEqual((self.root/first["path"]/dst["filename"]).read_bytes(), (self.output/src["filename"]).read_bytes())
        self.assertEqual(len(list((self.root/"archives").iterdir())), 2)

    def test_quota_no_partial_and_existing_archive_survives(self):
        first = self.save()
        with mock.patch.object(archive, "QUOTA_BYTES", 1):
            fail = self.save()
        self.assertEqual(fail["status"], "error")
        self.assertIn("Quota", fail["error"])
        self.assertEqual(list((self.root/"archives").iterdir()), [self.root/first["path"]])

    def test_symlink_root_refused(self):
        target = self.root/"elsewhere"
        target.mkdir()
        (self.root/"archives").symlink_to(target, target_is_directory=True)
        self.assertEqual(self.save()["status"], "error")
        self.assertEqual(list(target.iterdir()), [])

    def test_symlink_source_and_path_traversal_refused(self):
        source = self.output/"plate_3.gcode"
        source.unlink()
        source.symlink_to(self.output/"plate_1.gcode")
        self.assertEqual(self.save()["status"], "error")
        self.assertEqual(list((self.root/"archives").iterdir()), [])
        self.assertEqual(self.save([dict(self.plates[0], filename="../bad.gcode")])["status"], "error")
        self.assertEqual(list((self.root/"archives").iterdir()), [])

    def test_rollback_copy_failure_and_caller_metadata_failure(self):
        original = archive.copy_plate
        def fail_second(*args):
            if args[2] == "plate_3.gcode":
                raise OSError("disk failure")
            return original(*args)
        with mock.patch.object(archive, "copy_plate", side_effect=fail_second):
            self.assertEqual(self.save()["status"], "error")
        self.assertEqual(list((self.root/"archives").iterdir()), [])
        with self.assertRaises(RuntimeError):
            with archive.archive(self.root, self.output, "job", "sample", self.plates) as state:
                self.assertEqual(state["status"], "saved")
                raise RuntimeError("job metadata not committed")
        self.assertEqual(list((self.root/"archives").iterdir()), [])

    def test_rename_noreplace(self):
        parent = self.root/"archives"
        parent.mkdir()
        (parent/"staging").mkdir()
        (parent/"existing").mkdir()
        fd = os.open(parent, archive.DIR_FLAGS)
        try:
            with self.assertRaises(FileExistsError):
                archive.publish_noreplace(fd, "staging", "existing")
            self.assertTrue((parent/"staging").is_dir())
            self.assertTrue((parent/"existing").is_dir())
        finally:
            os.close(fd)
