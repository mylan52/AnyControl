"""Cancellation, source labels and exact per-file metrics, no physical printer."""
import pathlib
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from unittest import mock
import main
import plate_metrics

class CancellationTests(unittest.TestCase):
    def setUp(self):
        self.temp=tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root=pathlib.Path(self.temp.name)
        patch=mock.patch.multiple(main,JOBS=self.root,ACTIVE_JOBS=set(),CANCEL_EVENTS={})
        patch.start();self.addCleanup(patch.stop)
        self.a="aaaaaaaaaaaaaaaa";self.b="bbbbbbbbbbbbbbbb"
        for job in (self.a,self.b):
            folder=self.root/job;folder.mkdir()
            main.write_job_metadata(folder,{"id":job,"status":"slicing","model_filename":"model.3mf","gcodes":[{"plate":1}]})
            (folder/"output").mkdir();(folder/"output"/"stale.gcode").write_text("stale")
    def test_running_process_only_and_idempotence(self):
        with self.assertRaises(main.HTTPException) as error:
            with main.slice_guard(self.a) as event, mock.patch.object(main,"job_folder",wraps=main.job_folder):
                unrelated=subprocess.Popen([sys.executable,"-c","import time;time.sleep(30)"],start_new_session=True)
                def stop():
                    time.sleep(.35)
                    self.assertEqual(main.cancel_data(self.a)["status"],"cancel_requested")
                    self.assertEqual(main.cancel_data(self.a)["status"],"cancel_requested")
                thread=threading.Thread(target=stop);thread.start()
                try:
                    with self.assertRaises(main.SliceCancelled):
                        main.run_slice_process([sys.executable,"-c","import time;time.sleep(30)"],event,timeout=5)
                    self.assertIsNone(unrelated.poll())
                finally:
                    thread.join();unrelated.kill();unrelated.wait()
        self.assertEqual(error.exception.status_code,409)
        self.assertEqual(main.job_data(self.a)["status"],"cancelled")
        self.assertEqual(main.cancel_data(self.a)["status"],"cancelled")
        self.assertFalse((self.root/self.a/"output").exists())
        self.assertTrue((self.root/self.b/"output"/"stale.gcode").exists())
        self.assertNotIn("gcodes",main.job_data(self.a))
        with self.assertRaises(main.HTTPException): main.gcode_data(self.a,1)
    def test_queued_cancel_releases_job_without_engine(self):
        main.SLICE_LOCK.acquire()
        try:
            with self.assertRaises(main.HTTPException):
                with main.slice_guard(self.a) as event:
                    t=threading.Timer(.15,main.cancel_data,args=(self.a,));t.start()
                    try:
                        with self.assertRaises(main.SliceCancelled):
                            with main.cancellable_engine_lock(event):
                                self.fail("queued slice entered engine")
                    finally:t.join()
        finally:main.SLICE_LOCK.release()
        self.assertEqual(main.job_data(self.a)["status"],"cancelled")
        self.assertFalse(main.ACTIVE_JOBS)
    def test_restart_and_terminal_conflict(self):
        folder=self.root/self.a
        main.write_job_metadata(folder,{"id":self.a,"status":"cancel_requested","gcode":"stale.gcode"})
        self.assertEqual(main.job_data(self.a)["status"],"cancelled")
        self.assertEqual(main.read_job_metadata(folder)["status"],"cancelled")
        self.assertNotIn("gcode",main.read_job_metadata(folder))
        self.assertEqual(main.job_data(self.b)["status"],"interrupted")
        with self.assertRaises(main.HTTPException) as error:main.cancel_data(self.b)
        self.assertEqual(error.exception.status_code,409)
    def test_queue_bound_leaves_capacity_for_cancel(self):
        with mock.patch.object(main,"MAX_ACTIVE_SLICE_JOBS",1):
            with main.slice_guard(self.a):
                with self.assertRaises(main.HTTPException) as error:
                    with main.slice_guard(self.b): self.fail("queue was full")
                self.assertEqual(error.exception.status_code,429)

    def test_timeout_and_completed_conflict(self):
        with self.assertRaises(subprocess.TimeoutExpired):
            main.run_slice_process([sys.executable,"-c","import time;time.sleep(30)"],threading.Event(),timeout=.1)
        folder=self.root/self.a
        with main.slice_guard(self.a):
            main.write_job_metadata(folder,{"id":self.a,"status":"sliced"})
            with self.assertRaises(main.HTTPException):main.cancel_data(self.a)
        self.assertEqual(main.job_data(self.a)["status"],"sliced")

class MetricTests(unittest.TestCase):
    def test_values_unknown_and_duplicate(self):
        with tempfile.TemporaryDirectory() as d:
            path=pathlib.Path(d)/"plate_2.gcode"
            data="; estimated printing time (normal mode) = 1h 2m 3s\n; total filament used [g] = 7.25\n"
            path.write_text(data)
            self.assertEqual(plate_metrics.read_metrics(path),{"print_time_seconds":3723,"filament_used_grams":7.25})
            path.write_text(data+data)
            self.assertEqual(plate_metrics.read_metrics(path),{"print_time_seconds":None,"filament_used_grams":None})
            path.write_text("; estimated printing time (normal mode) = undefined\n")
            self.assertEqual(plate_metrics.read_metrics(path),{"print_time_seconds":None,"filament_used_grams":None})
