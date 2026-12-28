/* Upload through the installed Home Assistant integration only. Never contacts printer LAN endpoints. */
"use strict";
(function(root,factory){const value=factory();if(typeof module==="object"&&module.exports)module.exports=value;else root.AnyControlTransfer=value;})(typeof globalThis==="object"?globalThis:this,function(){
  const LIMIT=100*1024*1024, supported=new Set(["Anycubic Kobra S1","Anycubic Kobra S1 Max"]);
  const keys=["printer_settings_id","printer_model","nozzle_diameter","print_settings_id","filament_settings_id"];
  const err=message=>new Error(message);
  const validToken=t=>typeof t==="string"&&t.length>=32&&t.length<=4096&&/^[!-~]+$/.test(t);
  const serialOk=s=>typeof s==="string"&&/^[A-Za-z0-9][A-Za-z0-9_-]{5,63}$/.test(s);
  const normalize=s=>String(s||"").toLowerCase().replace(/[^a-z0-9]/g,"");
  const isSupported=model=>supported.has(model);
  function identity(text,machines,expected){
    const sets=Object.fromEntries(keys.map(k=>[k,new Set()]));
    for(const line of text.split(/\r?\n/)){
      const match=/^; (printer_settings_id|printer_model|nozzle_diameter|print_settings_id|filament_settings_id) = (.+)$/.exec(line);
      if(match){const value=match[2].trim().replace(/^"|"$/g,"");if(value)sets[match[1]].add(value);}
    }
    if(keys.some(k=>sets[k].size!==1))throw err("Le G-code ne confirme pas ses profils exacts.");
    const v=k=>[...sets[k]][0], machine=v("printer_settings_id"), model=v("printer_model"), nozzle=v("nozzle_diameter");
    const known=machines.find(m=>m.machine===machine&&m.model===model&&String(m.nozzle)===nozzle);
    if(!known||(expected&&expected!==machine))throw err("Machine ou buse du G-code incompatible avec le catalogue.");
    const filament=v("filament_settings_id");
    if(filament.includes(";")||filament.includes('"'))throw err("Le transfert multi-emplacements n’est pas validé. Téléchargez le G-code localement.");
    return {machine,model,nozzle,process:v("print_settings_id"),filament};
  }
  async function inspect(blob,machines,expected){
    if(!(blob instanceof Blob)||blob.size<1||blob.size>LIMIT)throw err("Fichier vide ou supérieur à 100 Mio.");
    const head=await blob.slice(0,1024*1024).text(),tail=await blob.slice(Math.max(0,blob.size-2*1024*1024)).text();
    return identity(head+"\n"+tail,machines,expected);
  }
  function devices(registry,model){
    if(!Array.isArray(registry))throw err("Registre Home Assistant non confirmé.");
    const all=registry.filter(d=>d&&typeof d==="object"&&Array.isArray(d.identifiers)&&String(d.manufacturer).toLowerCase()==="anycubic"&&!d.via_device_id&&!d.disabled_by);
    const candidates=[];
    for(const d of all){
      const ids=d.identifiers.filter(i=>Array.isArray(i)&&i[0]==="anycubic"&&serialOk(i[1]));
      if(ids.length===1&&d.model===model&&all.filter(x=>x.identifiers.some(i=>Array.isArray(i)&&i[0]==="anycubic"&&normalize(i[1])===normalize(ids[0][1]))).length===1)
        candidates.push({serial:ids[0][1],name:String(d.name_by_user||d.name||d.model),model});
    }
    return candidates;
  }
  function endpoint(origin,serial,path){
    const u=new URL(origin);
    if(u.protocol!=="https:"&&!(u.protocol==="http:"&&["localhost","127.0.0.1","[::1]"].includes(u.hostname)))throw err("Ouvre Home Assistant en HTTPS pour envoyer un fichier.");
    if(!serialOk(serial))throw err("Numéro de série invalide : utilise l’identifiant Anycubic exact.");
    if(!["/api/printerprofiles","/api/printer","/api/files/local","/api/files"].includes(path))throw err("Route interdite.");
    return new URL("/api/anycubic/octoprint/"+encodeURIComponent(serial)+path,u.origin).href;
  }
  async function request(fetchFn,origin,serial,path,token,options={}){
    if(!validToken(token))throw err("Jeton administrateur Home Assistant requis.");
    const url=endpoint(origin,serial,path),controller=new AbortController();
    const timer=setTimeout(()=>controller.abort(),options.method==="POST"?16*60*1000:12000);
    try{
      const response=await fetchFn(url,{...options,headers:{Authorization:"Bearer "+token,Accept:"application/json"},credentials:"same-origin",cache:"no-store",redirect:"error",signal:controller.signal});
      if(!response.ok){
        const hints={401:"Jeton Home Assistant invalide.",403:"Un compte administrateur est requis.",404:"Envoi indisponible : vérifie l’intégration, le numéro de série et « Allow slicer uploads ».",409:"L’intégration refuse le transfert ou l’imprimante n’est pas opérationnelle.",413:"Fichier trop volumineux."};
        throw err(hints[response.status]||"Home Assistant a refusé la requête (HTTP "+response.status+").");
      }
      let result;try{result=await response.json();}catch{throw err("Réponse Home Assistant non reconnue.");}return {status:response.status,data:result};
    }catch(e){if(e.name==="AbortError")throw err("Délai dépassé : vérifie la machine avant toute nouvelle tentative.");if(e instanceof TypeError)throw err("Connexion à Home Assistant impossible. Aucun nouvel envoi automatique.");throw e;}
    finally{clearTimeout(timer);}
  }
  async function verify(fetchFn,origin,serial,token,expected){
    if(!isSupported(expected.model))throw err("L’intégration Anycubic ne permet pas l’envoi à ce modèle.");
    const profiles=(await request(fetchFn,origin,serial,"/api/printerprofiles",token)).data?.profiles;
    const values=Object.values(profiles||{});
    if(values.length!==1||values[0].model!==expected.model||values[0].name!==expected.model)throw err("Le modèle retourné ne correspond pas au G-code.");
    const state=(await request(fetchFn,origin,serial,"/api/printer",token)).data?.state?.flags;
    if(state?.operational!==true||state?.ready!==true||state.printing!==false||state.paused!==false||state.cancelling!==false||state.pausing!==false||state.error!==false||state.closedOrError!==false)throw err("Imprimante non confirmée libre et joignable.");
    return true;
  }
  function uniqueFilename(name,plate,nonce){
    const stem=String(name||"modele").replace(/\.[^.]+$/,"").normalize("NFKD").replace(/[\u0300-\u036f]/g,"").replace(/[^A-Za-z0-9_-]+/g,"-").replace(/^[-_]+|[-_]+$/g,"").slice(0,50)||"modele";
    if(!/^[a-f0-9]{12}$/.test(nonce))throw err("Nom unique invalide.");
    const n=Number.isInteger(plate)&&plate>=1&&plate<=99?plate:1;
    return stem+"-p"+String(n).padStart(2,"0")+"-"+nonce+".gcode";
  }
  async function upload(fetchFn,origin,serial,token,expected,blob,filename){
    if(!isSupported(expected.model)||!validToken(token)||!serialOk(serial)||!(blob instanceof Blob)||blob.size<1||blob.size>LIMIT||!/^[-A-Za-z0-9_]{1,90}\.gcode$/.test(filename))throw err("Transfert non validé.");
    await verify(fetchFn,origin,serial,token,expected);
    const body=new FormData();
    // Never set print or select to true. Transfer only, independent from physical start.
    body.append("print","false");body.append("select","false");body.append("file",blob,filename);
    const answer=await request(fetchFn,origin,serial,"/api/files/local",token,{method:"POST",body});
    const d=answer.data;
    if(answer.status!==201||d?.done!==true||d.effectivePrint!==false||d.anycubic?.print!==false||d.files?.local?.name!==filename)throw err("Réponse de transfert ambiguë : contrôle l’imprimante. Aucun renvoi automatique.");
    try{
      const files=(await request(fetchFn,origin,serial,"/api/files",token)).data?.files;
      const verified=Array.isArray(files)&&files.some(f=>f.name===filename&&f.size===blob.size&&f.origin==="local");
      return {accepted:true,verified,name:filename};
    }catch{return {accepted:true,verified:false,name:filename};}
  }
  async function connectRegistry(origin,token,WebSocketCtor=WebSocket){
    if(!validToken(token))throw err("Jeton administrateur Home Assistant requis.");
    const url=new URL("/api/websocket",origin);
    if(url.protocol!=="https:"&&!(url.protocol==="http:"&&["localhost","127.0.0.1"].includes(url.hostname)))throw err("Utilise Home Assistant en HTTPS.");
    url.protocol=url.protocol==="https:"?"wss:":"ws:";
    return new Promise((resolve,reject)=>{
      let socket,settled=false,phase="initial";
      const finish=(error,result)=>{if(settled)return;settled=true;clearTimeout(timer);if(socket)socket.close();error?reject(error):resolve(result);};
      const timer=setTimeout(()=>finish(err("Registre Home Assistant indisponible.")),12000);
      try{socket=new WebSocketCtor(url.href);}catch{finish(err("Registre Home Assistant indisponible."));return;}
      socket.onerror=()=>finish(err("Connexion au registre impossible."));
      socket.onclose=()=>finish(err("Connexion au registre fermée."));
      socket.onmessage=event=>{
        let msg;try{msg=JSON.parse(event.data);}catch{finish(err("Réponse Home Assistant invalide."));return;}
        if(msg.type==="auth_required"&&phase==="initial"){phase="auth";socket.send(JSON.stringify({type:"auth",access_token:token}));}
        else if(msg.type==="auth_ok"&&phase==="auth"){phase="list";socket.send(JSON.stringify({id:1,type:"config/device_registry/list"}));}
        else if(msg.type==="auth_invalid")finish(err("Jeton Home Assistant invalide."));
        else if(msg.type==="result"&&msg.id===1&&phase==="list"){if(msg.success===true&&Array.isArray(msg.result))finish(null,msg.result);else finish(err("Lecture du registre refusée."));}
      };
    });
  }
  return {LIMIT,isSupported,inspect,identity,devices,verify,upload,uniqueFilename,connectRegistry};
});
