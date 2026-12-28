const {test}=require("node:test");
const assert=require("node:assert/strict");
const t=require("../../server/web/transfer.js");
const model="Anycubic Kobra S1", machine=model+" 0.4 nozzle", meta={machine,model,nozzle:"0.4",process:"Standard",filament:"PLA"};
const catalog=[{machine,model,nozzle:"0.4"},{machine:"Anycubic Kobra X 0.4 nozzle",model:"Anycubic Kobra X",nozzle:"0.4"}];
const raw="; printer_settings_id = "+machine+"\n; printer_model = "+model+"\n; nozzle_diameter = 0.4\n; print_settings_id = Standard\n; filament_settings_id = PLA\n";
const blob=new Blob([raw+"G90\n"]);
const token="TEST_ONLY_TOKEN_0123456789_ABCDEFGHIJKLMNOPQRSTUVWXYZ";
const origin="https://ha.example.invalid";
const serial="S1ABC123456789", filename="cube-p01-012345abcdef.gcode";
const profile={profiles:{_default:{name:model,model}}};
const idle={state:{flags:{operational:true,ready:true,printing:false,paused:false,cancelling:false,pausing:false,error:false,closedOrError:false}}};
function fake(handler){
 const calls=[];
 const fn=async (url,options)=>{calls.push({url,options});return handler(new URL(url),options,calls);};
 return {fn,calls};
}
const json=(data,status=200)=>new Response(JSON.stringify(data),{status,headers:{"Content-Type":"application/json"}});
test("STL sliced G-code metadata is exact, including nozzle",async()=>{
 assert.deepEqual(await t.inspect(blob,catalog,machine),meta);
 await assert.rejects(t.inspect(blob,catalog,"Anycubic Kobra X 0.4 nozzle"),/incompatible/);
});
test("metadata rejects absent, conflicting or unknown values",async()=>{
 for(const bad of [raw+"; nozzle_diameter = 0.6\n",raw.replace("; printer_model = "+model+"\n",""),raw.replace("Anycubic Kobra S1","Anycubic Kobra 4")])
  await assert.rejects(t.inspect(new Blob([bad]),catalog,null));
});
test("multi-slot G-code fails closed even when every material name is identical",async()=>{
 const multi=raw.replace("filament_settings_id = PLA",'filament_settings_id = "PLA";"PLA";"PLA"');
 await assert.rejects(t.inspect(new Blob([multi]),catalog,machine),/multi-emplacements/);
});
test("legacy KX/K4 explicitly blocked without contacting HA",async()=>{
 const f=fake(()=>{throw Error("unexpected network");});
 for(const m of ["Anycubic Kobra X","Anycubic Kobra 4","Anycubic Kobra 3"]){
  assert.equal(t.isSupported(m),false);
  await assert.rejects(t.upload(f.fn,origin,serial,token,{...meta,model:m},blob,filename),/non validé/);
 }
 assert.equal(f.calls.length,0);
});
test("only exact unambiguous printer serials, no ACE devices",()=>{
 const valid={identifiers:[["anycubic",serial]],manufacturer:"Anycubic",model,name:"My S1"};
 assert.deepEqual(t.devices([valid,{...valid,via_device_id:"parent",identifiers:[["anycubic","ACE12345"]]}],model),[{serial,name:"My S1",model}]);
 assert.deepEqual(t.devices([valid,{...valid,name:"Duplicate"}],model),[]);
 assert.deepEqual(t.devices([{...valid,model:"Anycubic Kobra S1 Max"}],model),[]);
});
test("successful upload with no print/select and confirmed storage",async()=>{
 const f=fake((u,o)=>{
  assert.equal(u.origin,origin);assert.ok(u.pathname.startsWith("/api/anycubic/octoprint/"+serial+"/api/"));assert.equal(o.headers.Authorization,"Bearer "+token);assert.equal(o.redirect,"error");
  if(u.pathname.endsWith("/printerprofiles"))return json(profile);
  if(u.pathname.endsWith("/printer"))return json(idle);
  if(u.pathname.endsWith("/files/local")){
   assert.equal(o.method,"POST");assert.equal(o.body.get("print"),"false");assert.equal(o.body.get("select"),"false");
   assert.equal(o.body.get("file").name,filename);assert.equal(o.body.get("file").size,blob.size);
   return json({done:true,effectivePrint:false,anycubic:{print:false},files:{local:{name:filename}}},201);
  }
  return json({files:[{name:filename,size:blob.size,origin:"local"}]});
 });
 assert.deepEqual(await t.upload(f.fn,origin,serial,token,meta,blob,filename),{accepted:true,verified:true,name:filename});assert.equal(f.calls.length,4);
});
test("wrong printer model refuses before upload",async()=>{
 const f=fake(()=>json({profiles:{_default:{model:"Anycubic Kobra S1 Max",name:"Anycubic Kobra S1 Max"}}}));
 await assert.rejects(t.upload(f.fn,origin,serial,token,meta,blob,filename),/modèle/);assert.equal(f.calls.length,1);
});
test("busy printer refuses before POST",async()=>{
 const f=fake(u=>u.pathname.endsWith("printerprofiles")?json(profile):json({state:{flags:{...idle.state.flags,printing:true}}}));
 await assert.rejects(t.upload(f.fn,origin,serial,token,meta,blob,filename),/libre/);assert.equal(f.calls.length,2);
});
test("API refusal or malformed response never retries or reads upstream body",async()=>{
 const f=fake(u=>u.pathname.endsWith("printerprofiles")?json(profile):u.pathname.endsWith("/printer")?json(idle):new Response("unsafe token-like text",{status:409}));
 await assert.rejects(t.upload(f.fn,origin,serial,token,meta,blob,filename),/refuse/);assert.equal(f.calls.length,3);
});
test("ambiguous response never retries",async()=>{
 const f=fake(u=>u.pathname.endsWith("printerprofiles")?json(profile):u.pathname.endsWith("/printer")?json(idle):json({done:true,effectivePrint:true},201));
 await assert.rejects(t.upload(f.fn,origin,serial,token,meta,blob,filename),/ambiguë/);assert.equal(f.calls.length,3);
});
test("accepted but missing independent storage indication is not confirmed",async()=>{
 const f=fake(u=>u.pathname.endsWith("printerprofiles")?json(profile):u.pathname.endsWith("/printer")?json(idle):u.pathname.endsWith("files/local")?json({done:true,effectivePrint:false,anycubic:{print:false},files:{local:{name:filename}}},201):json({files:[]}));
 assert.equal((await t.upload(f.fn,origin,serial,token,meta,blob,filename)).verified,false);
});
test("reject non-HTTPS origin and invalid serial or credential without network",async()=>{
 const f=fake(()=>{throw Error("unexpected network");});
 await assert.rejects(t.verify(f.fn,"http://ha.example.invalid",serial,token,meta),/HTTPS/);
 await assert.rejects(t.verify(f.fn,origin,"../../bad",token,meta),/série/);
 await assert.rejects(t.verify(f.fn,origin,serial,"short",meta),/Jeton/);
 assert.equal(f.calls.length,0);
});
test("read-only registry auth and request only",async()=>{
 const sent=[];
 class Socket{
  constructor(url){assert.equal(url,"wss://ha.example.invalid/api/websocket");queueMicrotask(()=>this.onmessage({data:JSON.stringify({type:"auth_required"})}));}
  send(raw){const msg=JSON.parse(raw);sent.push(msg);queueMicrotask(()=>this.onmessage({data:JSON.stringify(msg.type==="auth"?{type:"auth_ok"}:{type:"result",id:1,success:true,result:[]})}));}
  close(){}
 }
 assert.deepEqual(await t.connectRegistry(origin,token,Socket),[]);
 assert.deepEqual(sent,[{type:"auth",access_token:token},{id:1,type:"config/device_registry/list"}]);
});
test("safe distinct file names",()=>{
 assert.equal(t.uniqueFilename("Pièce + modèle.stl",5,"012345abcdef"),"Piece-modele-p05-012345abcdef.gcode");
 assert.notEqual(t.uniqueFilename("Pièce + modèle.stl",5,"012345abcdef"),t.uniqueFilename("Pièce + modèle.stl",5,"123456abcdef"));
});
test("two same-model printers remain selectable separately, different models excluded",()=>{
 const a={identifiers:[["anycubic","S1DEVICE001"]],manufacturer:"Anycubic",model,name:"Atelier"};
 const b={identifiers:[["anycubic","S1DEVICE002"]],manufacturer:"Anycubic",model,name:"Garage"};
 const other={identifiers:[["anycubic","KXDEVICE001"]],manufacturer:"Anycubic",model:"Anycubic Kobra X",name:"Kobra X"};
 assert.deepEqual(t.devices([a,b,other],model).map(x=>x.serial),["S1DEVICE001","S1DEVICE002"]);
});
