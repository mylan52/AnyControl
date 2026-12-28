import json
import os
import unittest
from unittest.mock import patch, MagicMock

import printer_overview as p

SERIAL = "TESTSERIAL1234"
ID = "a"*32
OTHER = "b"*32

def device(model="Anycubic Kobra X", id=ID, serial=SERIAL, **kwargs):
    return {"id":id,"name":"Printer","manufacturer":"Anycubic","model":model,
            "identifiers":[["anycubic",serial]], **kwargs}

def entry(key, id=ID, serial=SERIAL, **kwargs):
    return {"device_id":id,"platform":"anycubic","unique_id":serial+"_"+key,
            "entity_id":p.FIELDS[key]+".renamed_"+id[:1]+"_"+key, **kwargs}

def state(e, value, unit=None, restored=False):
    return {"entity_id":e["entity_id"],"state":value,"attributes":{"unit_of_measurement":unit,"restored":restored}}

class PrinterTests(unittest.TestCase):
    def test_exact_identity_rename_distinct_devices_and_no_secrets(self):
        a,b=entry("status"),entry("status",OTHER,"OTHERSERIAL123")
        x=entry("nozzle_temperature")
        foreign=entry("bed_temperature",OTHER, SERIAL)
        out=p.build_snapshot([device(name_by_user="Kobra cuisine"),device("Anycubic Kobra X",OTHER,"OTHERSERIAL123"),
                              device("ACE 2","c"*32,"ACEBOX1234",via_device_id=ID)],
                             [a,b,x,foreign],[state(a,"printing"),state(b,"idle"),state(x,"212.5","°C"),state(foreign,"90","°C")])
        self.assertEqual(len(out["items"]),2)
        first=next(d for d in out["items"] if d["id"]==ID)
        self.assertEqual((first["name"],first["status"],first["nozzle"],first["bed"]),("Kobra cuisine","printing",212.5,None))
        self.assertNotIn(SERIAL,json.dumps(out))
    def test_offline_hides_old_states_and_restored_unknown(self):
        a,x,b=entry("status"),entry("nozzle_temperature"),entry("progress")
        for raw,restored,expected in [("unavailable",False,"offline"),("offline",False,"offline"),("idle",True,"unknown"),("unknown",False,"unknown")]:
            result=p.build_snapshot([device()],[a,x,b],[state(a,raw,restored=restored),state(x,"210","°C"),state(b,"50","%")])["items"][0]
            self.assertEqual(result["availability"],expected)
            self.assertIsNone(result["nozzle"]); self.assertIsNone(result["progress"])
    def test_progress_only_running_and_convert_units(self):
        fields=["status","printing","progress","time_remaining","nozzle_temperature","filename"]
        es=[entry(k) for k in fields]
        rows=[state(e,v,u) for e,v,u in zip(es,["printing","on","41","1.5","212","part.gcode"],[None,None,"%","h","°F",None])]
        result=p.build_snapshot([device()],es,rows)["items"][0]
        self.assertEqual((result["progress"],result["remaining"],result["nozzle"],result["filename"]),(41,90,100,"part.gcode"))
        rows[0]["state"]="idle";rows[1]["state"]="off"
        self.assertIsNone(p.build_snapshot([device()],es,rows)["items"][0]["progress"])
    def test_disabled_duplicate_and_unknown_model(self):
        a=entry("status")
        e=entry("nozzle_temperature")
        rows=[state(a,"idle"),state(e,"220","°C")]
        self.assertEqual(p.build_snapshot([device(disabled_by="user")],[a,e],rows)["items"],[])
        self.assertEqual(p.build_snapshot([device("Anycubic future")],[a],rows)["items"][0]["image"],None)
        self.assertEqual(p.build_snapshot([device("ACE Pro")],[],[])["items"],[])
        self.assertIsNone(p.build_snapshot([device()],[a,e,e],rows)["items"][0]["nozzle"])
    def test_invalid_units_and_nan(self):
        a,e=entry("status"),entry("bed_temperature")
        for n,u in [("nan","°C"),("6000","°C"),("70","K"),("unknown","°C")]:
            self.assertIsNone(p.build_snapshot([device()],[a,e],[state(a,"idle"),state(e,n,u)])["items"][0]["bed"])
    def test_proxy_fixed_commands_no_token_in_response(self):
        token="TEST_ONLY_SECRET"
        socket=MagicMock()
        socket.recv.side_effect=[json.dumps(x) for x in [{"type":"auth_required"},{"type":"auth_ok"},
            *[{"type":"result","id":i,"success":True,"result":v} for i,v in enumerate([[device()],[entry("status")],[]],1)]]]
        cm=MagicMock();cm.__enter__.return_value=socket
        with patch.dict(os.environ,{"SUPERVISOR_TOKEN":token}),patch.object(p,"connect",return_value=cm) as conn:
            out=p._query()
        self.assertEqual(conn.call_args.args[0],p.ENDPOINT)
        self.assertEqual([json.loads(c.args[0])["type"] for c in socket.send.call_args_list],["auth",*p.COMMANDS])
        self.assertNotIn(token,json.dumps(out))
    def test_no_token_or_proxy_error_fail_closed(self):
        with patch.dict(os.environ,{"SUPERVISOR_TOKEN":""}):
            with self.assertRaises(p.OverviewError):p._query()
        with patch.dict(os.environ,{"SUPERVISOR_TOKEN":"TEST_ONLY_SECRET"}),patch.object(p,"connect",side_effect=RuntimeError("TEST_ONLY_SECRET")):
            with self.assertRaises(p.OverviewError) as ctx:p._query()
            self.assertNotIn("TEST_ONLY_SECRET",str(ctx.exception))
    def test_cached_error_no_stale_success(self):
        with patch.object(p,"_query",return_value={"items":[]}),patch.object(p,"_snapshot",None):
            self.assertEqual(p.snapshot(),{"items":[]})
            p._snapshot_time=0
            with patch.object(p,"_query",side_effect=p.OverviewError("down")):
                with self.assertRaises(p.OverviewError):p.snapshot()
                self.assertIsNone(p._snapshot)
