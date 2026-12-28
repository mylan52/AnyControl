"""Generate an original 7-slot painted 3MF with the installed Orca engine.

Test-only; never imports a user's model, contacts a printer, or invokes slicing
against a real machine. Run inside the same test container as the pinned engine.
"""
import argparse
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import zipfile

COLORS=["#FF0000","#00FF00","#0000FF","#EEEEEE","#111111","#FF00FF","#00FFFF"]


def cube(path):
    v=[(0,0,0),(10,0,0),(10,10,0),(0,10,0),(0,0,10),(10,0,10),(10,10,10),(0,10,10)]
    faces=((0,2,1),(0,3,2),(4,5,6),(4,6,7),(0,1,5),(0,5,4),(1,2,6),(1,6,5),(2,3,7),(2,7,6),(3,0,4),(3,4,7))
    with path.open("wb") as file:
        file.write(b"Any Slicer synthetic multislot".ljust(80,b" "))
        file.write(struct.pack("<I",len(faces)))
        for face in faces:file.write(struct.pack("<12fH",0,0,0,*(n for i in face for n in v[i]),0))


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("output",type=Path)
    parser.add_argument("--orca",default="/usr/local/bin/orca-slicer")
    parser.add_argument("--profiles",type=Path,default=Path("/opt/orca-profiles/Anycubic"))
    parser.add_argument("--server",type=Path,default=Path("/app"))
    parser.add_argument("--xvfb",action="store_true",help="Use xvfb-run for the installed engine")
    args=parser.parse_args()
    sys.path.insert(0,str(args.server))
    import slicer_profiles as p
    installed=p.resolve(p.LEGACY_MACHINE,args.profiles/"machine",args.profiles/"process",args.profiles/"filament")
    if installed is None or not installed.ready:raise RuntimeError("Exact Kobra X 0.4 test profiles unavailable")
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="any-slicer-multislot-") as directory:
        root=Path(directory);cube(root/"cube.stl")
        for name,value in (("machine",p.prepared_machine(installed.machine_file)),
                           ("process",p.flatten_preset(installed.processes[installed.default_process])),
                           ("filament",p.prepared_filament(installed.filaments["Anycubic PLA"]))):
            (root/(name+".json")).write_text(json.dumps(value))
        prefix=["xvfb-run","-a"] if args.xvfb else []
        subprocess.run(prefix+[args.orca,str(root/"cube.stl"),"--load-settings",str(root/"process.json")+";"+str(root/"machine.json"),
                        "--load-filaments",";".join([str(root/"filament.json")]*7),"--export-3mf","seed.3mf","--outputdir",str(root)],
                       cwd=root,check=True,timeout=120,capture_output=True)
        changed={ "settings":False, "objects":False, "paint":False}
        with zipfile.ZipFile(root/"seed.3mf") as source,zipfile.ZipFile(args.output,"w",zipfile.ZIP_DEFLATED) as output:
            for name in source.namelist():
                body=source.read(name)
                if name=="Metadata/project_settings.config":
                    settings=json.loads(body)
                    if len(settings["filament_settings_id"])!=7:raise RuntimeError("Unexpected generated slot count")
                    settings["filament_settings_id"]=["Generic PLA"]*7
                    settings["filament_colour"]=COLORS
                    settings["enable_prime_tower"]="1"
                    body=json.dumps(settings).encode();changed["settings"]=True
                if name=="Metadata/model_settings.config":
                    old=body;body=body.replace(b'key="extruder" value="1"',b'key="extruder" value="7"')
                    changed["objects"]=(body!=old)
                if name.startswith("3D/Objects/") and name.endswith(".model"):
                    old=body;body=body.replace(b"<triangle ",b'<triangle paint_color="4" ',2)
                    changed["paint"]=(body!=old) or changed["paint"]
                output.writestr(name,body)
        if not all(changed.values()):
            args.output.unlink(missing_ok=True)
            raise RuntimeError("Could not construct exact synthetic painted project")
    print(args.output)


if __name__=="__main__":
    main()
