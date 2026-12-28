"""Read-only toolpath interpretation and bounded preview regression tests."""
import base64
import math
import struct
import tempfile
import unittest
from unittest import mock
import gcode_preview as p

HEADER="G90\nG1 X0 Y0 Z0\nM83\n;LAYER_CHANGE\n;Z:0.2\n;HEIGHT:0.2\nG1 Z0.2\n"
FOOTER="; EXECUTABLE_BLOCK_END\n; filament_colour = #FF0000;#00FF00\n; filament_settings_id = \"Exact PLA\";\"Exact PLA\"\n"


def parse(text):
    with tempfile.TemporaryFile() as f:
        f.write(text.encode());f.seek(0);return p.parse(f)


def segments(result):
    return list(struct.iter_unpack("<8f",base64.b64decode(result["paths"])))


class GcodePreviewTests(unittest.TestCase):
    def test_xyz_extrusion_retraction_absolute_relative_and_reset(self):
        result=parse(HEADER+"""M82
G92 E0
;TYPE:Outer wall
G1 X10 E1
G1 E0
G1 X20 E1
G1 X30 E3
G92 E0
G91
M83
G1 X5 E1
G90
G92 X0
G1 X5 E1
;LAYER_CHANGE
;Z:0.4
G1 Z0.4
T1
;TYPE:Support interface
G1 Y2 E1
G1 X6
"""+FOOTER)
        data=segments(result)
        wall=[s for s in data if s[6]==p.WALL]
        travel=[s for s in data if s[6]==p.TRAVEL]
        support=[s for s in data if s[6]==p.SUPPORT]
        self.assertEqual(len(result["layers"]),2)
        self.assertEqual(len(wall),4)
        self.assertEqual(wall[0][0:4],(0,0,wall[0][2],10))
        self.assertTrue(any(s[0]==10 and s[3]==20 for s in travel)) # E consumed by retract
        self.assertTrue(any(s[0]==30 and s[3]==35 for s in wall))
        self.assertTrue(any(s[0]==35 and s[3]==40 for s in wall)) # G92 X relative origin, no teleport
        self.assertEqual(len(support),1)
        self.assertEqual(support[0][7],1)
        self.assertEqual(result["tool_colors"],["#FF0000","#00FF00"])

    def test_relative_motion_and_partial_unretraction_split(self):
        r=parse(HEADER+"G1 E-1\nG1 X10 E2\nG91\nG1 Y5 E1\n")
        d=segments(r);travel=[s for s in d if s[6]==p.TRAVEL];e=[s for s in d if s[6]==p.EXTRUSION]
        self.assertTrue(any(s[0]==0 and s[3]==5 for s in travel))
        self.assertTrue(any(s[0]==5 and s[3]==10 for s in e))
        self.assertTrue(any(s[3]==10 and s[4]==5 for s in e))

    def test_arc_xy_i_j_R_direction_and_non_xy_rejection(self):
        r=parse(HEADER+"G3 X10 Y10 I0 J10 E1\nG2 X20 Y20 R10 E1\n")
        d=[s for s in segments(r) if s[6]!=p.TRAVEL]
        self.assertGreater(len(d),10)
        self.assertAlmostEqual(d[0][0],0)
        self.assertAlmostEqual(d[-1][3],20);self.assertAlmostEqual(d[-1][4],20)
        with self.assertRaises(p.PreviewError):parse(HEADER+"G18\nG2 X10 Z2 I5 K1 E1\n")
        with self.assertRaises(p.PreviewError):parse(HEADER+"G2 X10 Y0 R1 E1\n")

    def test_orca_alternate_comment_style_and_stop_before_park(self):
        r=parse("G90\nG1 X0 Y0 Z0\nM83\n; CHANGE_LAYER\n; Z_HEIGHT:0.2\n; LAYER_HEIGHT:0.2\nG1 Z.2\n; FEATURE: Support\nG1 X10 E1\n; EXECUTABLE_BLOCK_END\nG1 X999 Y999 E10\n")
        self.assertEqual(r["layers"][0]["z"],.2)
        self.assertEqual(r["categories"][p.SUPPORT],1)
        self.assertEqual(r["bounds"][1][0],10)

    def test_sampling_preserves_layers_categories_and_bounds(self):
        source=HEADER+";TYPE:Support\n"+"\n".join(f"G1 X{i} E.1" for i in range(1,101))
        source+="\n;LAYER_CHANGE\n;Z:0.4\nG1 Z.4\n;TYPE:Outer wall\n"+"\n".join(f"G1 X{i} E.1" for i in range(101,201))
        with mock.patch.object(p,"MAX_SEGMENTS",24):r=parse(source)
        self.assertTrue(r["sampled"]);self.assertLessEqual(r["segments"],24)
        self.assertEqual(len(r["layers"]),2)
        self.assertGreater(r["layers"][0]["count"],0);self.assertGreater(r["layers"][1]["count"],0)
        self.assertEqual(r["categories"][p.SUPPORT],100)
        self.assertEqual(r["categories"][p.WALL],100)
        self.assertEqual(r["bounds"][1][0],200)

    def test_unknown_colors_and_explicit_limits(self):
        r=parse(HEADER+"G1 X1 E1\nT1\nG1 X2 E1\n; filament_colour = #FF0000\n")
        self.assertEqual(r["tool_colors"],[])
        for text in ("G1 X1 E1",HEADER+"G1 XBAD E1",HEADER+"G1 X1 E1\nG54",HEADER+"G1 X1 E1\nG1 A5"):
            with self.subTest(text=text),self.assertRaises(p.PreviewError):parse(text)
        for key in ("MAX_FILE","MAX_LINES","MAX_LINE"):
            with mock.patch.object(p,key,1),self.assertRaises(p.PreviewError):parse(HEADER+"G1 X1 E1\n")
