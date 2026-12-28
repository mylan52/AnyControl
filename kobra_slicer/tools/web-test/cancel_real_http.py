"""Integration test: real installed Orca process + actual API routing, no HA/printer.

Run with KOBRA_DATA_DIR pointing to fresh temporary storage, ORCA_BIN and
ORCA_PROFILES pointing to the pinned runtime. Auth is mocked only in this test.
"""
import json
import os
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from unittest import mock
from fastapi.testclient import TestClient

sys.path.insert(0,str(Path(__file__).resolve().parents[2]/"server"))
from create_support_fixture import box
BASE = tempfile.TemporaryDirectory(prefix="any-slicer-cancel-real-")
os.environ["KOBRA_DATA_DIR"]=BASE.name
import main

def stl(size):
    faces=box(0,0,0,size,size,size)
    return b"synthetic cancellation test".ljust(80,b" ")+struct.pack("<I",len(faces))+b"".join(struct.pack("<12fH",0,0,0,*(v for point in triangle for v in point),0) for triangle in faces)

def until(check, timeout=30):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        result=check()
        if result:return result
        time.sleep(.025)
    raise AssertionError("Expected condition not reached")

def run():
    assert main.ORCA.is_file(),"Installed OrcaSlicer binary required"
    original_popen=subprocess.Popen
    processes={}
    lock=threading.Lock()
    def observe(command,*args,**kwargs):
        proc=original_popen(command,*args,**kwargs)
        if isinstance(command,list) and "--outputdir" in command:
            job=Path(command[command.index("--outputdir")+1]).parent.name
            with lock:processes[job]=proc
        return proc
    with mock.patch.object(main,"authorize",return_value=None),mock.patch.object(main.subprocess,"Popen",side_effect=observe):
        with TestClient(main.app) as client, ThreadPoolExecutor(max_workers=3) as executor:
            assert client.get("/health").json()["capabilities"]["slice_cancellation"]
            def upload(size):
                return client.post("/api/models",files={"file":("synthetic.stl",stl(size),"application/octet-stream")}).json()["job_id"]
            def status(id):
                return client.get(f"/api/jobs/{id}").json()["status"]
            def slice_job(id,large=False):
                options={"machine":main.MACHINE,"nozzle":"0.4","process":"0.20mm Standard",
                    "filament":"Anycubic PLA","print_sequence":"by layer","archive_gcode":large}
                if large:options.update(layer_height=.08,infill=95,wall_loops=5)
                return client.post(f"/api/jobs/{id}/slice",json=options)
            def cancel(id):
                d=client.post(f"/api/jobs/{id}/cancel")
                assert d.status_code==200,d.text
                assert d.json()["status"] in ("cancel_requested","cancelled")
            active=upload(180);queued=upload(10);survivor=upload(10)
            a=executor.submit(slice_job,active,True)
            until(lambda:active in processes)
            assert not a.done(),"Large actual Orca slice completed before cancel test"
            b=executor.submit(slice_job,queued)
            until(lambda:status(queued)=="slicing");cancel(queued)
            assert b.result(timeout=30).status_code==409
            assert status(queued)=="cancelled" and queued not in processes
            c=executor.submit(slice_job,survivor)
            until(lambda:status(survivor)=="slicing")
            assert not a.done(),"Actual Orca completed before targeted cancellation"
            cancel(active)
            assert a.result(timeout=30).status_code==409
            assert status(active)=="cancelled"
            assert processes[active].returncode is not None and processes[active].returncode!=0
            assert not (main.JOBS/active/"output").exists()
            assert client.get(f"/api/jobs/{active}/gcode").status_code==409
            assert client.post(f"/api/jobs/{active}/cancel").json()["status"]=="cancelled"
            completed=c.result(timeout=120)
            assert completed.status_code==200,completed.text
            gc=completed.json()["gcodes"][0]
            print(json.dumps({"active":status(active),"queued":status(queued),"survivor":status(survivor),"metrics":gc}))
            assert gc["print_time_seconds"]>0 and gc["filament_used_grams"]>0
            assert status(survivor)=="sliced"
            assert client.post(f"/api/jobs/{survivor}/cancel").status_code==409
            assert not (main.ROOT/"archives").exists() or not list((main.ROOT/"archives").iterdir())

if __name__=="__main__":
    try:run()
    finally:BASE.cleanup()
