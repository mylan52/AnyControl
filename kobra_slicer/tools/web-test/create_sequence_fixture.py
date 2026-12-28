"""Add two synthetic close instances and a second plateau to a generated 7-slot cube.

Input must be the test-only output of create_multislot_fixture.py, not a user model.
"""
import argparse
import re
import uuid
import zipfile
from pathlib import Path


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("source",type=Path)
    parser.add_argument("output",type=Path)
    args=parser.parse_args()
    args.output.parent.mkdir(parents=True,exist_ok=True)
    with zipfile.ZipFile(args.source) as z,zipfile.ZipFile(args.output,"w",zipfile.ZIP_DEFLATED) as out:
        for name in z.namelist():
            body=z.read(name)
            if name=="3D/3dmodel.model":
                match=re.search(rb'<item[^>]+/>',body)
                if not match:raise RuntimeError("Synthetic cube build missing")
                item=match.group()
                transform=re.search(rb'transform="([^"]+)"',item)
                identity=re.search(rb'p:UUID="([^"]+)"',item)
                if not transform or not identity:raise RuntimeError("Synthetic cube transform missing")
                vals=transform.group(1).split()
                if len(vals)!=12:raise RuntimeError("Synthetic cube transform invalid")
                def duplicate(x):
                    changed=vals[:];changed[9]=str(x).encode()
                    return item.replace(transform.group(1),b" ".join(changed)).replace(identity.group(1),str(uuid.uuid4()).encode())
                first=float(vals[9]);second=duplicate(first+15);third=duplicate(first+325)
                body=body.replace(item,item+b"\n  "+second+b"\n  "+third,1)
            elif name=="Metadata/model_settings.config":
                body=body.replace(b'<metadata key="plater_id" value="1"/>',b'<metadata key="plater_id" value="1"/>\n    <metadata key="print_sequence" value="by object"/>',1)
                plate=re.search(rb'<plate>.*?</plate>',body,re.S)
                item=re.search(rb'<model_instance>.*?</model_instance>',plate.group(),re.S) if plate else None
                if not item:raise RuntimeError("Synthetic plate metadata missing")
                first=item.group()
                id_match=re.search(rb'key="identify_id" value="(\d+)"',first)
                if not id_match:raise RuntimeError("Synthetic instance identifier missing")
                identifier=int(id_match.group(1))
                def instance(n):
                    return first.replace(b'key="instance_id" value="0"',b'key="instance_id" value="'+str(n).encode()+b'"').replace(b'key="identify_id" value="'+id_match.group(1)+b'"',b'key="identify_id" value="'+str(identifier+n).encode()+b'"')
                plate1=plate.group().replace(first,first+b"\n    "+instance(1),1)
                plate2=plate.group().replace(b'key="plater_id" value="1"',b'key="plater_id" value="2"',1).replace(first,instance(2),1)
                body=body.replace(plate.group(),plate1+b"\n  "+plate2,1)
            out.writestr(name,body)
    print(args.output)


if __name__=="__main__":main()
