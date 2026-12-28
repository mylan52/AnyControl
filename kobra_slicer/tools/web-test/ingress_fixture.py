"""CI-only mock Home Assistant transport on loopback; never copied to deployment."""
import uvicorn
from fastapi import FastAPI, File, Form, HTTPException, Request, UploadFile
from starlette.responses import JSONResponse
import main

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

async def fixture(scope,receive,send):
    path=scope.get("path","")
    if scope["type"]=="websocket" and path=="/api/websocket":
        scope=dict(scope);scope["path"]="/api/test-only-registry"; scope["raw_path"]=b"/api/test-only-registry"
        await MOCK(scope,receive,send);return
    if scope["type"]=="http" and path.startswith("/api/anycubic/octoprint/"):
        await MOCK(scope,receive,send);return
    if scope["type"]=="http" and path.startswith(PREFIX+"/"):
        scope=dict(scope);scope["path"]=path[len(PREFIX):];scope["raw_path"]=scope["path"].encode()
        scope["client"]=("172.30.32.2",50000)
        scope["headers"]=[(key,value) for key,value in scope["headers"] if key not in (b"x-remote-user-id",b"x-remote-user-groups",b"x-ingress-path")]
        scope["headers"] += [(b"x-remote-user-id",b"a"*32),(b"x-remote-user-groups",b"system-admin"),(b"x-ingress-path",PREFIX.encode())]
    await main.app(scope,receive,send)
if __name__=="__main__":
    uvicorn.run(fixture,host="0.0.0.0",port=19808,proxy_headers=False)
