"""Generate a small synthetic overhang STL for real Orca support-preview tests."""
from pathlib import Path
import struct
import sys


def box(x0,y0,z0,x1,y1,z1):
    v=[(x0,y0,z0),(x1,y0,z0),(x1,y1,z0),(x0,y1,z0),(x0,y0,z1),(x1,y0,z1),(x1,y1,z1),(x0,y1,z1)]
    faces=((0,2,1),(0,3,2),(4,5,6),(4,6,7),(0,1,5),(0,5,4),(1,2,6),(1,6,5),(2,3,7),(2,7,6),(3,0,4),(3,4,7))
    return [tuple(v[i] for i in t) for t in faces]


def main(path):
    faces=box(0,0,0,8,10,16)+box(-12,0,15,20,10,19)
    path=Path(path);path.parent.mkdir(parents=True,exist_ok=True)
    with path.open("wb") as file:
        file.write(b"Any Slicer synthetic overhang".ljust(80,b" "))
        file.write(struct.pack("<I",len(faces)))
        for face in faces:file.write(struct.pack("<12fH",0,0,0,*(v for point in face for v in point),0))


if __name__=="__main__":
    main(sys.argv[1])
