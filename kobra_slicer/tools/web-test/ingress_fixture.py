"""Loopback-only test harness emulating HA ingress on synthetic file storage.
Never distribute/install this harness as part of the production server.
"""
import uvicorn
import main

PREFIX="/api/hassio_ingress/"+"a"*48
async def ingress_fixture(scope, receive, send):
    if scope["type"]=="http" and scope["path"].startswith(PREFIX+"/"):
        scope=dict(scope)
        scope["path"]=scope["path"][len(PREFIX):]
        scope["raw_path"]=scope["path"].encode()
        scope["client"]=("172.30.32.2", 50000)
        scope["headers"]=[(key,value) for key,value in scope["headers"] if key not in (b"x-remote-user-id",b"x-remote-user-groups",b"x-ingress-path")]
        scope["headers"] += [(b"x-remote-user-id",b"a"*32),(b"x-remote-user-groups",b"system-admin"),(b"x-ingress-path",PREFIX.encode())]
    await main.app(scope,receive,send)
if __name__=="__main__":
    uvicorn.run(ingress_fixture,host="0.0.0.0",port=19808,proxy_headers=False)
