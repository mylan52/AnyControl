"""CI-only mock Home Assistant transport on loopback; never copied to deployment."""
import uvicorn
from fastapi import FastAPI, File, Form, HTTPException, Request, UploadFile
from starlette.responses import JSONResponse
import main
import web_ui
web_ui.SUPERVISOR_IP = "198.51.100.2" # simulated peer only; production resolves supervisor

PREFIX="/api/hassio_ingress/"+"a"*48
TEST_TOKEN="TEST_ONLY_TOKEN_0123456789_ABCDEFGHIJKLMNOPQRSTUVWXYZ"
SERIAL="S1TESTSERIAL123456"
MODEL="Anycubic Kobra S1"
MOCK=FastAPI()
last_file=[]
def authorize(request, serial):
    if request.headers.get("authorization")!="Bearer "+TEST_TOKEN:
        raise HTTPException(401)
    if serial!=SERIAL:
        raise HTTPException(404)

@MOCK.get("/api/anycubic/octoprint/{serial}/api/printerprofiles")
def profiles(request:Request,serial:str):
    authorize(request,serial)
    return {"profiles":{"_default":{"name":MODEL,"model":MODEL}}}

@MOCK.get("/api/anycubic/octoprint/{serial}/api/printer")
def printer(request:Request,serial:str):
    authorize(request,serial)
    return {"state":{"flags":{"operational":True,"ready":True,"printing":False,"paused":False,"cancelling":False,"pausing":False,"error":False,"closedOrError":False}}}

@MOCK.post("/api/anycubic/octoprint/{serial}/api/files/local")
async def upload(request:Request,serial:str,file:UploadFile=File(...),print_:str=Form(...,alias="print"),select:str=Form(...)):
    authorize(request,serial)
    assert print_==select=="false"
    content=await file.read()
    assert b"printer_model = Anycubic Kobra S1" in content and len(content)>1000
    last_file[:]=[{"name":file.filename,"size":len(content),"origin":"local"}]
    return JSONResponse({"done":True,"effectivePrint":False,"anycubic":{"print":False},"files":{"local":{"name":file.filename}}},status_code=201)

@MOCK.get("/api/anycubic/octoprint/{serial}/api/files")
def files(request:Request,serial:str):
    authorize(request,serial)
    return {"files":last_file}

from fastapi import WebSocket
@MOCK.websocket("/api/test-only-registry")
async def registry_typed(socket: WebSocket):
    await socket.accept()
    await socket.send_json({"type":"auth_required"})
    data=await socket.receive_json()
    if data!={"type":"auth","access_token":TEST_TOKEN}:
        await socket.send_json({"type":"auth_invalid"});await socket.close();return
    await socket.send_json({"type":"auth_ok"})
    data=await socket.receive_json()
    assert data=={"id":1,"type":"config/device_registry/list"}
    await socket.send_json({"id":1,"type":"result","success":True,"result":[{"manufacturer":"Anycubic","model":MODEL,"name":"Autre S1","identifiers":[["anycubic","S1OTHERSERIAL123456"]]},{"manufacturer":"Anycubic","model":MODEL,"name":"S1 de test","identifiers":[["anycubic",SERIAL]]},{"manufacturer":"Anycubic","model":"Anycubic Kobra X","name":"Kobra X","identifiers":[["anycubic","KXTESTSERIAL123456"]]}]})
    await socket.close()

# Loopback fixture exercises the real socket parser, never the live HA instance.
import os
import printer_overview as overview
from websockets.sync.client import connect as real_connect
os.environ["SUPERVISOR_TOKEN"] = TEST_TOKEN
def simulated_connect(endpoint, **kwargs):
    assert endpoint == overview.ENDPOINT
    return real_connect("ws://127.0.0.1:19808/test-only-printer-overview", **kwargs)
overview.connect = simulated_connect

overview_reads=0

@MOCK.websocket("/test-only-printer-overview")
async def overview_ws(socket: WebSocket):
    await socket.accept()
    await socket.send_json({"type":"auth_required"})
    assert await socket.receive_json() == {"type":"auth","access_token":TEST_TOKEN}
    await socket.send_json({"type":"auth_ok"})
    global overview_reads
    overview_reads += 1
    devices, entities, states = [], [], []
    printers=[(1,"Anycubic Kobra X","Kobra X de démonstration","printing"),
                                   (2,"Anycubic Kobra 4","Kobra 4 de démonstration","unavailable"),
                                   (3,"Anycubic Kobra X","Seconde Kobra X","idle")]
    dynamic = os.environ.get("TEST_DYNAMIC_ACE") == "1" and overview_reads >= 2
    if dynamic:
        printers.append((7,"Anycubic Kobra S1","Nouvelle S1","idle"))
    for n, model, name, status in printers:
        device_id = str(n)*32
        serial = "TEST_PRINTER_"+str(n)
        devices.append({"id":device_id,"name":name,"manufacturer":"Anycubic","model":model,"identifiers":[["anycubic",serial]]})
        for key, value, unit in [("status",status,None),("nozzle_temperature","215","°C"),("bed_temperature","60","°C"),
                                 ("progress","42","%"),("time_remaining","39","min"),("filename","test-model.gcode",None)]:
            eid = "sensor.custom_"+str(n)+"_"+key
            entities.append({"device_id":device_id,"unique_id":serial+"_"+key,"platform":"anycubic","entity_id":eid})
            states.append({"entity_id":eid,"state":value,"attributes":{"unit_of_measurement":unit}})
    def box(parent, box_id, index, model, live):
        cid=str(box_id)*32
        serial=f"TEST_PRINTER_{parent}_ace{index}"
        devices.append({"id":cid,"name":model,"manufacturer":"Anycubic","model":model,
                        "via_device_id":str(parent)*32,"identifiers":[["anycubic",serial]]})
        for key,value,unit,attrs in [
            ("slot_1","TPU","",{"material":"TPU","color":"#6F6F6F"}),
            ("slot_1_remaining","100","%",{}),("slot_2","Empty","",{}),
            ("loaded_slot","None","",{}),("box_temperature","55","°C",{}),
            ("humidity","23","%",{}),("drying","on","",{}),("drying_remaining","182","min",{})]:
            domain,translation=overview.ACE_SPECS[key]
            eid=f"{domain}.custom_box_{box_id}_{key}"
            entities.append({"device_id":cid,"unique_id":serial+"_"+key,"platform":"anycubic",
                             "translation_key":translation,"entity_id":eid})
            states.append({"entity_id":eid,"state":value if live else "unavailable",
                           "attributes":{"unit_of_measurement":unit,**attrs}})
    box(1,4,-1,"ACE 2",True)
    box(2,5,0,"ACE 2",False)
    box(3,6,0,"ACE Pro",True)
    if dynamic:
        box(7,8,0,"ACE 2",True)
        box(7,9,1,"ACE Pro",True)
    for i, (cmd, result) in enumerate(zip(overview.COMMANDS, (devices,entities,states)), 1):
        assert await socket.receive_json() == {"id":i,"type":cmd}
        await socket.send_json({"id":i,"type":"result","success":True,"result":result})
    await socket.close()

async def fixture(scope,receive,send):
    path=scope.get("path","")
    if scope["type"]=="websocket" and path=="/test-only-printer-overview":
        await MOCK(scope,receive,send);return
    if scope["type"]=="websocket" and path=="/api/websocket":
        scope=dict(scope);scope["path"]="/api/test-only-registry"; scope["raw_path"]=b"/api/test-only-registry"
        await MOCK(scope,receive,send);return
    if scope["type"]=="http" and path.startswith("/api/anycubic/octoprint/"):
        await MOCK(scope,receive,send);return
    if scope["type"]=="http" and path.startswith(PREFIX+"/"):
        scope=dict(scope);scope["path"]=path[len(PREFIX):];scope["raw_path"]=scope["path"].encode()
        scope["client"]=(web_ui.SUPERVISOR_IP,50000)
        scope["headers"]=[(key,value) for key,value in scope["headers"] if key not in (b"x-remote-user-id",b"x-remote-user-groups",b"x-ingress-path")]
        scope["headers"] += [(b"x-remote-user-id",b"a"*32),(b"x-remote-user-groups",b"system-admin"),(b"x-ingress-path",PREFIX.encode())]
    await main.app(scope,receive,send)
if __name__=="__main__":
    uvicorn.run(fixture,host="0.0.0.0",port=19808,proxy_headers=False)
