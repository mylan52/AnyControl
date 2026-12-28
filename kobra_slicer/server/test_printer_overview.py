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

def accessory(parent=ID, serial=SERIAL, index=0, cid="c"*32, model="ACE 2", **kwargs):
    return device(model,cid,f"{serial}_ace{index}",via_device_id=parent,**kwargs)

def ace_entry(key, index=0, cid="c"*32, serial=SERIAL, **kwargs):
    domain, translation=p.ACE_SPECS[key]
    return {"device_id":cid,"platform":"anycubic","translation_key":translation,
            "unique_id":f"{serial}_ace{index}_{key}",
            "entity_id":f"{domain}.renamed_{cid[0]}_{key}",**kwargs}

class AccessoryTests(unittest.TestCase):
    def snap(self, children, entries, rows, status="idle", parents=None):
        root=entry("status")
        return p.build_snapshot((parents or [device()])+children,[root]+entries,[state(root,status)]+rows)

    def test_exact_parent_and_all_telemetry(self):
        keys=["box_temperature","humidity","drying","drying_remaining","auto_feed","loaded_slot","slot_1","slot_1_remaining","slot_2"]
        es=[ace_entry(k) for k in keys]
        rows=[state(e,v,u) for e,v,u in zip(es,["55","23","on","182","on","None","TPU","100","Empty"],["°C","%",None,"min",None,None,None,"%",None])]
        rows[6]["attributes"].update(material="TPU",color="#6F6F6F")
        other=accessory(parent=OTHER,serial="OTHERSERIAL123",cid="d"*32,model="ACE Pro")
        foreign=ace_entry("slot_1",cid="d"*32,serial="OTHERSERIAL123")
        result=self.snap([accessory(),other],es+[foreign],rows+[state(foreign,"PLA")],
                         parents=[device(),device("Anycubic Kobra 4",OTHER,"OTHERSERIAL123")])
        first=next(d for d in result["items"] if d["id"]==ID)
        unit=first["accessories"][0]
        self.assertEqual((unit["kind"],unit["availability"],unit["temperature"],unit["humidity"],unit["drying"],
                          unit["drying_remaining"],unit["auto_feed"],unit["loaded_slot"]),
                         ("ace_2_pro","reported",55,23,True,182,True,"None"))
        self.assertEqual(unit["slots"][0],{"slot":1,"status":"loaded","material":"TPU","color":"#6F6F6F","remaining":100})
        self.assertEqual([x["status"] for x in unit["slots"]],["loaded","empty","unknown","unknown"])
        second=next(d for d in result["items"] if d["id"]==OTHER)
        self.assertEqual(second["accessories"][0]["kind"],"ace_pro")
        self.assertNotIn(SERIAL,json.dumps(result))
        self.assertNotIn("unique_id",json.dumps(result))
        self.assertNotIn("renamed_c",json.dumps(result))

    def test_integrated_external_and_multiple_future_boxes(self):
        children=[accessory(index=-1,cid="c"*32),accessory(index=0,cid="d"*32),accessory(index=1,cid="e"*32,model="ACE Pro"),accessory(index=2,cid="f"*32,model="Future box")]
        es=[ace_entry("slot_1",index=i,cid=c*32) for i,c in [(-1,"c"),(0,"d"),(1,"e"),(2,"f")]]
        temp=ace_entry("box_temperature",index=-1)
        result=self.snap(children,es+[temp],[state(e,"Empty") for e in es]+[state(temp,"40","°C")])["items"][0]
        self.assertEqual([x["kind"] for x in result["accessories"]],["integrated","ace_2_pro","ace_pro","unknown"])
        self.assertTrue(all(x["availability"]=="reported" for x in result["accessories"]))
        self.assertIsNone(result["accessories"][0]["temperature"])

    def test_placeholder_offline_restored_and_switch_only(self):
        dry,slot=ace_entry("drying"),ace_entry("slot_1")
        for value,restored,status in [("unavailable",False,"idle"),("unknown",False,"idle"),("PLA",True,"idle"),("PLA",False,"offline")]:
            result=self.snap([accessory()],[dry,slot],[state(dry,"off"),state(slot,value,restored=restored)],status)["items"][0]["accessories"][0]
            self.assertEqual(result["availability"],"unconfirmed")
            self.assertEqual(result["slots"],[])
            self.assertIsNone(result["drying"])
        self.assertEqual(self.snap([accessory()],[],[])["items"][0]["accessories"][0]["availability"],"unconfirmed")

    def test_conflicting_parent_disabled_duplicate_and_ambiguous(self):
        wrong=accessory(serial="OTHERSERIAL123",cid="d"*32)
        disabled=accessory(index=2,cid="e"*32,disabled_by="user")
        duplicated=accessory(index=3,cid="f"*32)
        result=self.snap([wrong,disabled,duplicated,duplicated],[],[])["items"][0]
        self.assertEqual(result["accessories"],[])
        self.assertEqual(result["accessories_uncertain"],3)
        e=ace_entry("slot_1")
        duplicate=dict(e,device_id=OTHER)
        result=self.snap([accessory()],[e,duplicate],[state(e,"PLA")])["items"][0]
        self.assertEqual(result["accessories"][0]["availability"],"unconfirmed")

    def test_bad_values_and_wrong_translation(self):
        slot,temp,humidity,remaining=[ace_entry(k) for k in ("slot_1","box_temperature","humidity","slot_1_remaining")]
        s=state(slot,"PLA");s["attributes"].update(material="PLA",color="url(javascript:bad)",remaining=101)
        temp["translation_key"]="not_a_temperature"
        result=self.snap([accessory()],[slot,temp,humidity,remaining],[s,state(temp,"55","°C"),state(humidity,"nan","%"),state(remaining,"3","g")])["items"][0]["accessories"][0]
        self.assertIsNone(result["temperature"]);self.assertIsNone(result["humidity"])
        self.assertIsNone(result["slots"][0]["color"]);self.assertIsNone(result["slots"][0]["remaining"])

    def test_new_and_removed_registry_devices_follow_refresh(self):
        first=self.snap([],[],[])["items"][0]
        self.assertEqual(first["accessories"],[])
        e=ace_entry("loaded_slot")
        second=self.snap([accessory()],[e],[state(e,"None")])["items"][0]
        self.assertEqual(second["accessories"][0]["availability"],"reported")
        third=self.snap([],[],[])["items"][0]
        self.assertEqual(third["accessories"],[])
