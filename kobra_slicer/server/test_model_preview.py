"""Read-only preview geometry, limits, and Ingress regression tests."""
import base64
import io
import struct
import tempfile
import unittest
import zipfile
from pathlib import Path
from unittest import mock

import model_preview as preview

CORE="http://schemas.microsoft.com/3dmanufacturing/core/2015/02"
PROD="http://schemas.microsoft.com/3dmanufacturing/production/2015/06"
TRI="<mesh><vertices><vertex x='0' y='0' z='0'/><vertex x='1' y='0' z='0'/><vertex x='0' y='2' z='0'/></vertices><triangles><triangle v1='0' v2='1' v3='2'/></triangles></mesh>"
ASCII=b"solid model\nfacet normal 0 0 1\nouter loop\nvertex 0 0 0\nvertex 1 0 0\nvertex 0 2 0\nendloop\nendfacet\nendsolid model\n"
BINARY=b"solid misleading".ljust(80,b" ")+struct.pack("<I12fH",1,0,0,1,0,0,0,1,0,0,0,2,0,0)


def package(resources,build,extra=None,unit="millimeter"):
    content=f"<model xmlns='{CORE}' xmlns:p='{PROD}' unit='{unit}'><resources>{resources}</resources><build>{build}</build></model>"
    out=io.BytesIO()
    with zipfile.ZipFile(out,"w",compression=zipfile.ZIP_DEFLATED) as z:
        z.writestr("3D/3dmodel.model",content)
        for k,v in (extra or {}).items(): z.writestr(k,v)
    out.seek(0)
    return out


class PreviewTests(unittest.TestCase):
    def test_stl_binary_and_ascii(self):
        for stl in (ASCII,BINARY):
            with self.subTest(stl=stl[:10]):
                data=preview.stl(io.BytesIO(stl),len(stl))
                self.assertEqual(data["triangles"],1)
                self.assertEqual(data["pieces"][0]["bounds"],[[0,0,0],[1,2,0]])
                self.assertEqual(struct.unpack("<9f",base64.b64decode(data["positions"])),(0,0,0,1,0,0,0,2,0))
    def test_malformed_stl_and_limit(self):
        for stl in (ASCII[:-10],BINARY[:-1],BINARY.replace(struct.pack("<f",2),struct.pack("<f",float("nan")))):
            with self.assertRaises(preview.PreviewError): preview.stl(io.BytesIO(stl),len(stl))
        with mock.patch.object(preview,"MAX_TRIANGLES",0),self.assertRaises(preview.PreviewError):
            preview.stl(io.BytesIO(BINARY),len(BINARY))

    def test_multiplate_and_nested_transforms(self):
        resources=f"<object id='1'>{TRI}</object><object id='2'><components><component objectid='1' transform='1 0 0 0 1 0 0 0 1 3 4 0'/></components></object>"
        build="<item objectid='2' transform='0 1 0 -1 0 0 0 0 1 10 20 0'/><item objectid='2' transform='1 0 0 0 1 0 0 0 1 70 0 0'/>"
        config="<config>"+''.join(f"<plate><metadata key='plater_id' value='{i+1}'/><model_instance><metadata key='object_id' value='2'/><metadata key='instance_id' value='{i}'/></model_instance></plate>" for i in range(2))+"</config>"
        p=preview.three_mf(package(resources,build,{"Metadata/model_settings.config":config},unit="centimeter"))
        self.assertEqual(p["plates"],[1,2]); self.assertEqual([x["plate"] for x in p["pieces"]],[1,2])
        self.assertEqual(p["pieces"][0]["bounds"],[[40,230,0],[60,240,0]])
        self.assertEqual(p["pieces"][1]["bounds"],[[730,40,0],[740,60,0]])

    def test_external_production_document_and_unknown_plates(self):
        child=f"<model xmlns='{CORE}'><resources><object id='5'>{TRI}</object></resources></model>"
        resources="<object id='1'><components><component objectid='5' p:path='/3D/Objects/part.model'/></components></object>"
        p=preview.three_mf(package(resources,"<item objectid='1'/>",{"3D/Objects/part.model":child}))
        self.assertEqual(p["triangles"],1); self.assertEqual(p["plates"],[])
        self.assertTrue(any("plateaux" in x for x in p["notes"]))

    def test_cycles_and_invalid_faces_and_references(self):
        for resources in (
            "<object id='1'><components><component objectid='1'/></components></object>",
            "<object id='1'><components><component objectid='9'/></components></object>",
            "<object id='1'><components><component objectid='9' p:path='../evil.model'/></components></object>",
            f"<object id='1'>{TRI.replace('v3=\'2\'','v3=\'20\'')}</object>",
        ):
            with self.subTest(resources=resources), self.assertRaises(preview.PreviewError):
                preview.three_mf(package(resources,"<item objectid='1'/>"))

    def test_zip_path_bomb_dtd_and_ambiguous_plate(self):
        resources=f"<object id='1'>{TRI}</object>"
        build="<item objectid='1'/>"
        for extra in ({"../outside":"x"},{"Metadata/model_settings.config":"<!DOCTYPE x [<!ENTITY z 'abc'>]><config>&z;</config>"}):
            with self.assertRaises(preview.PreviewError): preview.three_mf(package(resources,build,extra))
        with mock.patch.object(preview,"MAX_XML",10),self.assertRaises(preview.PreviewError):
            preview.three_mf(package(resources,build))
        p=preview.three_mf(package(resources,build,{"Metadata/model_settings.config":"<config><plate><metadata key='plater_id' value='1'/></plate></config>"}))
        self.assertEqual(p["plates"],[])
        self.assertTrue(any("non confirmée" in x for x in p["notes"]))
        
    def test_job_link_rejected_without_read(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);(root/"a").write_bytes(BINARY);(root/"model.stl").symlink_to(root/"a")
            with self.assertRaises(preview.PreviewError): preview.preview(root)
