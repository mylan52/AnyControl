"use strict";
const $ = id => document.getElementById(id);
const state = {machines:[], profile:null, file:null, job:null, pending:false, importing:false, page:"slice", offsets:{jobs:0,archives:0}, profileRequest:0,slots:null,slotsRequest:0,sequenceInfo:null,canCancel:false,cancelStatus:null,cancelBusy:false,sliceGeneration:0};
const bytes = n => !Number.isFinite(n) ? "—" : n >= 1024**3 ? (n/1024**3).toFixed(1)+" Gio" : n >= 1024**2 ? (n/1024**2).toFixed(1)+" Mio" : n===0?"0 octet":Math.max(1,Math.round(n/1024))+" Kio";
const url = path => new URL("web-api/"+path,document.baseURI).href;
const text = (tag,value,cls) => {const e=document.createElement(tag);e.textContent=value??"";if(cls)e.className=cls;return e;};
const el = (tag,cls) => text(tag,"",cls);
const notice=(message,error=false)=>{$("notice").hidden=!message;$("notice").textContent=message;$("notice").className=error?"notice error":"notice";};
const statuses={uploaded:"Importé",slicing:"Tranchage en cours",sliced:"Tranché",error:"Erreur",interrupted:"Interrompu",cancel_requested:"Annulation demandée",cancelled:"Annulé"};
async function api(path,options={}){
  const headers=new Headers(options.headers||{}); headers.set("X-Any-Control","1");
  const response=await fetch(url(path),{...options,headers,credentials:"same-origin",cache:"no-store"});
  if(!response.ok){let detail;try{detail=(await response.json()).detail;}catch{}throw new Error(typeof detail==="string"?detail:"Le serveur a répondu "+response.status);}
  return response.json();
}
function updateButtons(){
  $("cancel-slice").hidden=!state.pending||!state.canCancel;
  $("cancel-slice").disabled=state.cancelBusy||state.cancelStatus!=="slicing";
  $("cancel-slice").textContent=state.cancelStatus==="cancel_requested"?"Annulation demandée…":"Annuler le tranchage";
  $("upload").disabled=!state.file||state.pending||state.importing;
  const multi=state.slots?.count>1,mode=$("color-mode").value;
  const supported=!multi||mode==="monochrome"||state.profile?.machine==="Anycubic Kobra X 0.4 nozzle";
  const chosen=!multi||mode==="keep"||mode==="monochrome";
  $("color-mode").disabled=state.pending||state.importing;
  $("print-sequence").disabled=state.pending||state.importing;
  $("confirm-slots-label").hidden=mode!=="keep";
  $("confirm-slots").disabled=state.pending||state.importing||!supported||mode!=="keep";
  $("color-mode-note").textContent=mode==="monochrome"?"Une seule couleur, celle de la bobine choisie : peinture couleur retirée de la copie de tranchage, géométrie et projet original conservés.":"Export G-code multicolore local uniquement. Vérifiez les bobines et leurs couleurs réelles.";
  $("slice-button").disabled=!state.job||!state.profile||!state.slots||state.pending||state.importing||!supported||!chosen||(multi&&mode==="keep"&&!$("confirm-slots").checked);
  if(multi&&!chosen)$("filament-slot-status").textContent="Choisissez conserver les couleurs ou imprimer en une seule couleur.";
  else if(multi&&!supported)$("filament-slot-status").textContent="Conserver plusieurs emplacements est actuellement validé pour Kobra X avec buse 0,4 mm uniquement. Vous pouvez choisir une impression monocouleur.";
  else if(state.slots)$("filament-slot-status").textContent="";
  $("model").disabled=state.pending||state.importing;
  for(const field of ["machine","quality","filament"])$(field).disabled=state.pending||state.importing||(!state.profile&&field!=="machine")||!state.machines.length;
}
function setConnection(ok){
  $("connection").textContent=ok?"Connecté à HA":"Service indisponible";$("connection").className="pill "+(ok?"ok":"bad");
}
async function overview(){
  try{const d=await api("overview");setConnection(true);state.canCancel=d.capabilities?.slice_cancellation===true;
    const missing=["slice_cancellation","print_sequence_override","color_mode","source_filament_profiles","plate_metrics","filament_preheat_profiles"].filter(k=>d.capabilities?.[k]!==true);
    const parsed=/^(\d+)\.(\d+)\.(\d+)(?:[-+].*)?$/.exec(d.addon_version||"");
    const versionOK=!!parsed&&(Number(parsed[1])>0||(Number(parsed[2])>6)||(Number(parsed[2])===6&&Number(parsed[3])>=22));
    $("compatibility-status").textContent=missing.length||!versionOK?"Module incompatible ou ancien ("+(d.addon_version||"version inconnue")+"). Mettez Any Slicer à jour dans Home Assistant pour les fonctions récentes.":"";
    updateButtons();$("engine").textContent=d.ok?"Opérationnel":"À vérifier";$("version").textContent="Module "+d.addon_version;$("active").textContent=d.active;$("storage").textContent=bytes(d.storage.free);$("capacity").textContent="Sur "+bytes(d.storage.total);$("limit").textContent="STL · 3MF · "+d.max_upload_mb+" Mo maximum";}catch(e){state.canCancel=false;updateButtons();setConnection(false);$("compatibility-status").textContent="Compatibilité du module non confirmée."; $("engine").textContent="Indisponible";$("active").textContent="—";$("storage").textContent="—";}
}
function fillSelect(id,values,selected){
  const sel=$(id);sel.replaceChildren(...values.map(v=>{const o=text("option",typeof v==="string"?v:v.label);o.value=typeof v==="string"?v:v.value;return o;}));
  if(values.some(v=>(typeof v==="string"?v:v.value)===selected))sel.value=selected;
}
async function catalogue(){
  const old=$("machine").value;
  try{
    const d=await api("machines");state.machines=d.machines||[];$("machine-count").textContent=state.machines.length;
    fillSelect("machine",state.machines.map(m=>({value:m.machine,label:m.model+" · "+m.nozzle+" mm"})),old);
    if(!state.machines.length)notice("Aucun profil FDM exact disponible.",true);
    await loadProfile();renderProfiles();if(printerRows.length)renderPrinters(printerRows);
  }catch(e){state.machines=[];state.profile=null;$("machine-count").textContent="—";notice(e.message,true);updateButtons();}
}
async function loadProfile(){
  const requested=++state.profileRequest;state.profile=null;$("confirm-slots").checked=false;fillSelect("quality",[]);fillSelect("filament",[]);updateButtons();
  const machine=$("machine").value;if(!machine)return;
  try{
    const p=await api("profiles?machine="+encodeURIComponent(machine));if(requested!==state.profileRequest)return;
    const exact=state.machines.find(m=>m.machine===machine);
    if(!exact||p.machine!==machine||p.nozzle!==exact.nozzle)throw new Error("Le profil reçu ne correspond pas à la machine sélectionnée.");
    state.profile=p;fillSelect("quality",p.processes,p.default_process);fillSelect("filament",p.filaments,p.default_filament);
    $("height").min=p.layer_height_min;$("height").max=p.layer_height_max;$("height").value="";$("bed-temp").max=p.bed_temperature_max;$("bed-temp").value="";$("nozzle-temp").value="";
    notice("");
  }catch(e){if(requested===state.profileRequest)notice(e.message,true);}
  updateButtons();
}
function renderPrintSequence(){
  const sequenceInfo=state.sequenceInfo,mode=$("print-sequence").value;
  const affected=(sequenceInfo?.plates||[]).filter(p=>p.sequence==="by object").map(p=>p.plate);
  const root=$("original-print-order");root.replaceChildren();
  if(sequenceInfo){
    const labels={"by layer":"Par couche","by object":"Par objet — risque de collision"};
    root.append(text("p","Ordre global d’origine : "+(labels[sequenceInfo.global]||"Non renseigné")));
    for(const entry of sequenceInfo.plates||[])root.append(text("p","Plateau "+entry.plate+" : "+(labels[entry.sequence]||"Non renseigné"),entry.sequence==="by object"?"badge error":""));
  }else root.append(text("p","Ordre d’origine non confirmé."));
  const detected=affected.length?" Ordre par objet détecté sur le(s) plateau(x) "+affected.join(", ")+".":sequenceInfo?.global==="by object"?" Ordre par objet détecté dans le projet.":"";
  $("print-sequence-status").textContent=mode==="project"?"Respect de l’ordre du projet : les contrôles de collision restent actifs."+detected+(detected?" Choisissez Par couche si OrcaSlicer signale une collision.":""):"Par couche sélectionné automatiquement. Cet ordre s’applique aux plateaux ciblés, sans modifier l’original ni désactiver les contrôles de collision."+detected;
}
$("print-sequence").addEventListener("change",renderPrintSequence);
function resetSlots(){
  ++state.slotsRequest;state.slots=null;state.sequenceInfo=null;
  $("confirm-slots").checked=false;$("color-mode").value="";$("filament-slots").hidden=true;$("filament-slot-status").textContent="";
  $("print-sequence").value="by layer";renderPrintSequence();
  if($("color-mode-dialog").open)$("color-mode-dialog").close();
}
async function loadSlots(job){
  resetSlots();const sequence=state.slotsRequest;$("filament-slot-status").textContent="Vérification des emplacements filament…";updateButtons();
  try{
    const [d,sequenceInfo]=await Promise.all([
      api("jobs/"+encodeURIComponent(job)+"/filament-slots"),
      api("jobs/"+encodeURIComponent(job)+"/print-sequence").catch(()=>null)
    ]);
    if(sequence!==state.slotsRequest||state.job!==job)return;
    if(!Number.isInteger(d.count)||d.count<1||d.count>19||!Array.isArray(d.colors)||(d.count>1&&d.colors.length!==d.count))throw Error("Emplacements filament non confirmés.");
    state.slots=d;
    $("filament-slots").hidden=false;$("multi-color-options").hidden=d.count===1;
    $("filament-slot-title").textContent=d.count===1?"1 emplacement filament détecté":d.count+" emplacements filament détectés";
    const chips=$("filament-slot-colors");chips.replaceChildren();
    for(let i=0;i<d.count;i++){
      const label=el("span","filament-chip"),color=d.source_colors?.[i]||d.colors[i];
      if(typeof color==="string"&&/^#[a-fA-F0-9]{6}(?:[a-fA-F0-9]{2})?$/.test(color)){const swatch=el("span","filament-swatch");swatch.style.backgroundColor=color.slice(0,7);swatch.setAttribute("aria-label",color);label.append(swatch);}
      label.append(text("span",(i+1)+" · "+(typeof d.source_profiles?.[i]==="string"?d.source_profiles[i]:"Profil d’origine non renseigné")+(color?" · "+color:" · couleur inconnue")));chips.append(label);
    }
    state.sequenceInfo=sequenceInfo;
    renderPrintSequence();
    if(d.count>1){$("import-status").textContent="Modèle importé. Choisissez le mode de couleurs avant tranchage.";}
    if(d.count>1&&state.page==="slice"){
      $("color-mode-dialog-info").textContent=d.count+" emplacements filament détectés.";
      if(!$("color-mode-dialog").open)$("color-mode-dialog").showModal();
    }
  }catch(e){if(sequence===state.slotsRequest)$("filament-slot-status").textContent=e.message;}
  finally{if(sequence===state.slotsRequest)updateButtons();}
}
function chooseColor(mode){
  $("color-mode").value=mode;$("confirm-slots").checked=false;
  if(state.slots?.count>1)$("import-status").textContent=mode==="keep"?"Couleurs conservées. Confirmez le profil filament.":mode==="monochrome"?"Mode monocouleur sélectionné.":"Modèle importé. Choisissez le mode de couleurs avant tranchage.";
  if($("color-mode-dialog").open)$("color-mode-dialog").close();updateButtons();
}
$("choose-colors-keep").addEventListener("click",()=>chooseColor("keep"));
$("choose-colors-mono").addEventListener("click",()=>chooseColor("monochrome"));
$("choose-colors-cancel").addEventListener("click",()=>chooseColor(""));
$("color-mode").addEventListener("change",()=>chooseColor($("color-mode").value));
$("confirm-slots").addEventListener("change",updateButtons);
$("filament").addEventListener("change",()=>{$("confirm-slots").checked=false;updateButtons();});
function chooseFile(file){
  if(state.pending||state.importing)return;
  state.job=null;window.GcodePreview.reset();resetSlots();window.ModelPreview.reset();$("plate").value="0";state.file=file&&/\.(stl|3mf)$/i.test(file.name)?file:null;
  $("file-info").textContent=state.file?state.file.name+" · "+bytes(state.file.size):"Aucun modèle STL / 3MF valide";
  $("import-status").textContent="";$("slice-status").textContent="";$("result").hidden=true;updateButtons();
}
$("model").addEventListener("change",e=>chooseFile(e.target.files[0]));
for(const t of ["dragover","dragleave","drop"])$("drop-zone").addEventListener(t,e=>{e.preventDefault();$("drop-zone").classList.toggle("drag",t==="dragover");if(t==="drop")chooseFile(e.dataTransfer.files[0]);});
$("upload").addEventListener("click",async()=>{
  if(!state.file||state.importing||state.pending)return;
  state.importing=true;updateButtons();notice("");$("import-status").textContent="Import en cours…";
  try{const form=new FormData();form.append("file",state.file);const d=await api("models",{method:"POST",body:form});state.job=d.job_id;$("import-status").textContent="Modèle importé. Prêt à trancher.";window.ModelPreview.load(state.job);await loadSlots(state.job);}
  catch(e){state.job=null;resetSlots();$("import-status").textContent="Import échoué.";notice(e.message,true);}
  finally{state.importing=false;updateButtons();}
});
function download(path,label){const a=text("a",label,"download");a.href=url(path);a.download="";return a;}
function jobGcodeSources(job){
  return (job.gcodes||[]).filter(g=>Number.isInteger(g.plate)&&g.plate>0&&g.plate<=99).map(g=>({label:"Plateau "+g.plate,path:"jobs/"+encodeURIComponent(job.id)+"/gcode-preview?plate="+encodeURIComponent(g.plate)}));
}
function gcodePreviewButton(sources,asModal=true){
  const button=text("button","Aperçu G-code","secondary");button.type="button";button.addEventListener("click",()=>window.GcodePreview.show(sources,asModal));return button;
}
function plateComparison(gcodes){
  const root=el("div","plate-comparison");
  root.append(text("h3","Comparaison par plateau — estimations OrcaSlicer"));
  for(const gc of gcodes||[]){
    const seconds=gc.print_time_seconds,grams=gc.filament_used_grams;
    const duration=Number.isFinite(seconds)?Math.floor(seconds/3600)+" h "+Math.floor(seconds%3600/60)+" min "+Math.round(seconds%60)+" s":"Durée inconnue";
    root.append(text("p","Plateau "+gc.plate+" · "+duration+" · "+(Number.isFinite(grams)?grams.toFixed(2)+" g":"Masse inconnue")));
  }
  return root;
}
async function requestCancel(id){
  if(!state.canCancel)return;
  state.cancelBusy=true;updateButtons();
  try{
    const d=await api("jobs/"+encodeURIComponent(id)+"/cancel",{method:"POST"});
    if(d.id!==id||!["cancel_requested","cancelled"].includes(d.status))throw Error("Annulation non confirmée.");
    if(state.pending&&state.job===id){state.cancelStatus=d.status;$("slice-status").textContent=d.status==="cancelled"?"Tranchage annulé.":"Annulation demandée…";}
    if(state.page==="jobs")listJobs();
  }catch(e){notice(e.message,true);}
  finally{state.cancelBusy=false;updateButtons();}
}
$("cancel-slice").addEventListener("click",()=>requestCancel(state.job));
async function monitorPending(id,generation){
  while(state.pending&&state.job===id&&state.sliceGeneration===generation){
    try{
      const data=await api("jobs/"+encodeURIComponent(id));
      if(state.pending&&state.job===id&&state.sliceGeneration===generation){state.cancelStatus=data.status;updateButtons();}
    }catch{}
    await new Promise(resolve=>setTimeout(resolve,300));
  }
}
function renderResult(d){
  $("result").hidden=false;const root=$("result-body");root.replaceChildren();
  root.append(text("h3",d.machine||"Modèle"),text("p",(d.model_filename||"")+" · "+(d.plate_count||0)+" plateau(x)"));
  const actions=el("div","actions");
  for(const item of d.gcodes||[]){
    const gcodePath="jobs/"+encodeURIComponent(d.id)+"/gcode?plate="+encodeURIComponent(item.plate);
    actions.append(download(gcodePath,"Plateau "+item.plate+" · "+bytes(item.size)));
    if(d.filament_slot_count===1)actions.append(transferButton({path:gcodePath,name:d.model_filename||item.filename,plate:item.plate,size:item.size,machine:d.machine,job:d.id}));
  }
  const sources=jobGcodeSources(d);if(sources.length)actions.append(gcodePreviewButton(sources,false));
  root.append(actions);
  if(sources.length)window.GcodePreview.show(sources,false);
  if(d.filament_slot_count>1)root.append(text("p",d.filament_slot_count+" emplacements confirmés · "+d.filament+" · téléchargement local uniquement."));
  if(d.monochrome_confirmed)root.append(text("p","Monocouleur confirmé : un seul filament, géométrie originale conservée."));
  if(d.print_sequence_confirmed==="by layer")root.append(text("p","Ordre par couche confirmé dans le G-code."));
  root.append(plateComparison(d.gcodes));
  const stats=d.statistics?.summary;
  if(d.plate_count===1 && stats && Number.isFinite(stats.time) && Number.isFinite(stats.weight)){
    const minutes=Math.ceil(stats.time/60), duration=minutes>=60?Math.floor(minutes/60)+" h "+minutes%60+" min":minutes+" min";
    root.append(text("p","Estimation OrcaSlicer : "+duration+" · "+stats.weight.toFixed(2)+" g"+(Number.isFinite(stats.layer_count)?" · "+stats.layer_count+" couches":"")));
  }
  if(d.archive?.status==="saved")root.append(text("p","Sauvegarde : "+d.archive.path));
  if(d.archive?.status==="error")root.append(text("p","Tranchage réussi mais archive non enregistrée : "+d.archive.error,"badge error"));
  if(d.archive?.status==="disabled")root.append(text("p","Archivage non demandé."));
}
$("slice-form").addEventListener("submit",async e=>{
  e.preventDefault();if(!state.profile||!state.job||state.pending||!state.slots||$("slice-button").disabled)return;
  const profile=state.profile, id=state.job;
  const options={machine:profile.machine,nozzle:profile.nozzle,process:$("quality").value,filament:$("filament").value,infill:Number($("infill").value),infill_pattern:$("pattern").value,wall_loops:Number($("walls").value),speed_percent:Number($("speed").value),plate:Number($("plate").value),supports:$("supports").checked,arrange:$("arrange").checked,archive_gcode:$("archive").checked};
  options.print_sequence=$("print-sequence").value;
  if(state.slots.count>1){
    options.color_mode=$("color-mode").value;
    if(options.color_mode==="keep")options.confirm_same_filament_all_slots=true;
  }
  for(const [field,key] of [["height","layer_height"],["nozzle-temp","nozzle_temperature"],["bed-temp","bed_temperature"]])if($(field).value!=="")options[key]=Number($(field).value);
  state.pending=true;state.cancelStatus=null;updateButtons();monitorPending(id,++state.sliceGeneration);notice("");window.GcodePreview.reset();$("result").hidden=true;
  $("slice-status").replaceChildren(el("span","busy"),document.createTextNode("Tranchage en cours… La tâche reste visible dans l’historique."));
  try{const d=await api("jobs/"+encodeURIComponent(id)+"/slice",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(options)});if(d.status!=="sliced"||d.machine!==profile.machine||d.nozzle!==profile.nozzle||(options.print_sequence==="by layer"&&d.print_sequence_confirmed!=="by layer"))throw new Error("Résultat ou ordre d’impression non confirmé.");renderResult(d);$("slice-status").textContent="Tranchage terminé.";if(state.page==="slice")$("result").scrollIntoView({block:"start"});}
  catch(e){if(e.message.includes("Tranchage annulé"))$("slice-status").textContent="Tranchage annulé.";else {$("slice-status").textContent="Tranchage bloqué : "+e.message;notice(e.message,true);}
    if(e.message.includes("collision en impression par objet")&&state.page==="slice")$("print-sequence").scrollIntoView({block:"center"});}

  finally{state.pending=false;state.cancelStatus=null;updateButtons();overview();}
});
function badge(status){return text("span",statuses[status]||"Inconnu","badge "+(status==="sliced"?"ok":status==="error"||status==="interrupted"?"error":""));}
function pager(section,total){
  const offset=state.offsets[section];$(section+"-page").textContent=total?Math.floor(offset/50)+1+" / "+Math.ceil(total/50):"0 résultat";
  $(section+"-prev").disabled=offset===0;$(section+"-next").disabled=offset+50>=total;
}
async function listJobs(){
  const root=$("jobs-list");try{
    const d=await api("jobs?offset="+state.offsets.jobs);root.replaceChildren();
    for(const job of d.items){
      const row=el("div","row"), info=el("div");info.append(text("h3",job.filename),badge(job.status),text("p",job.machine||"Machine non sélectionnée"),text("p",new Date(job.modified*1000).toLocaleString("fr-FR")));if(job.error_detail)info.append(text("p",job.error_detail));row.append(info);
      const actions=el("div","actions");if(job.status==="sliced")for(const gc of job.gcodes||[]){
        const gcodePath="jobs/"+encodeURIComponent(job.id)+"/gcode?plate="+encodeURIComponent(gc.plate);
        actions.append(download(gcodePath,"Plateau "+gc.plate));
        if(job.filament_slot_count===1)actions.append(transferButton({path:gcodePath,name:job.filename,plate:gc.plate,size:gc.size,machine:job.machine,job:job.id}));
      }
      if(job.status==="sliced"&&jobGcodeSources(job).length)actions.append(gcodePreviewButton(jobGcodeSources(job)));
      if(job.status==="uploaded"||job.status==="interrupted"||job.status==="cancelled"||job.status==="error"||job.status==="sliced"){const b=text("button",job.status==="sliced"?"Aperçu / reprendre":"Reprendre","secondary");b.type="button";b.addEventListener("click",()=>{if(state.pending||state.importing){notice("Un travail est déjà en cours.",true);return;}state.job=job.id;state.file=null;window.GcodePreview.reset();$("plate").value="0";window.ModelPreview.load(state.job);loadSlots(state.job);$("file-info").textContent=job.filename;$("model").value="";$("import-status").textContent=job.status==="sliced"?"Modèle et aperçu récupérés. Un nouveau tranchage remplacera les G-code temporaires.":"Modèle récupéré depuis l’historique.";$("result").hidden=true;if(state.machines.some(m=>m.machine===job.machine)){$("machine").value=job.machine;loadProfile();}show("slice");updateButtons();});actions.append(b);}
      if(job.status==="slicing"&&state.canCancel){const cancel=text("button","Annuler le tranchage","secondary");cancel.type="button";cancel.addEventListener("click",()=>requestCancel(job.id));actions.append(cancel);}
      if(job.gcodes?.length&&job.status==="sliced")info.append(plateComparison(job.gcodes));
      row.append(actions);root.append(row);
    }
    if(!d.items.length)root.append(text("p","Aucun tranchage sur cette page."));
    pager("jobs",d.total);
  }catch(e){root.replaceChildren(text("p",e.message,"muted"));}
}
async function listArchives(){
  const root=$("archives-list");try{
    const d=await api("archives?offset="+state.offsets.archives);root.replaceChildren();
    for(const a of d.items){const row=el("div","row"),info=el("div"),actions=el("div","actions");info.append(text("h3",a.name),text("p",a.files.length+" fichier(s) · "+bytes(a.files.reduce((s,f)=>s+f.size,0))));for(const f of a.files){
      const path="archives/"+encodeURIComponent(a.name)+"/"+encodeURIComponent(f.filename);
      const plate=Number(/-plateau-(\d{2})\.gcode$/.exec(f.filename)?.[1])||1;
      actions.append(download(path,f.filename),transferButton({path,name:f.filename,plate,size:f.size}));
    }const sources=a.files.map(f=>({label:f.filename,path:"archives/"+encodeURIComponent(a.name)+"/"+encodeURIComponent(f.filename)+"/preview"}));
    if(sources.length)actions.append(gcodePreviewButton(sources));row.append(info,actions);root.append(row);}
    if(!d.items.length)root.append(text("p","Aucune archive permanente. Activez la sauvegarde lors d’un tranchage."));
    pager("archives",d.total);
  }catch(e){root.replaceChildren(text("p",e.message,"muted"));}
}
function renderProfiles(){
  const root=$("profiles-list"),q=$("search").value.toLowerCase();root.replaceChildren();let matches=0;
  for(const m of state.machines){if(!m.machine.toLowerCase().includes(q))continue;matches++;const row=el("div","row"),info=el("div"),b=text("button","Utiliser","secondary");info.append(text("h3",m.model+" · "+m.nozzle+" mm"),text("p",m.process_count+" qualités · "+m.filament_count+" filaments · "+m.layer_height_min+"–"+m.layer_height_max+" mm"));b.addEventListener("click",()=>{if(state.pending||state.importing){notice("Un travail est déjà en cours.",true);return;}$("machine").value=m.machine;loadProfile();show("slice");});row.append(info,b);root.append(row);}
  if(!matches)root.append(text("p","Aucun profil correspondant."));
}
function show(page){state.page=page;for(const tab of document.querySelectorAll(".tab")){const selected=tab.dataset.page===page;tab.classList.toggle("selected",selected);if(selected)tab.setAttribute("aria-current","page");else tab.removeAttribute("aria-current");}for(const section of document.querySelectorAll(".page"))section.hidden=section.id!==page;if(page==="slice"){window.ModelPreview.resize();window.GcodePreview.resize();}if(page==="jobs")listJobs();if(page==="archives")listArchives();if(page==="profiles")renderProfiles();if(page==="printers")loadPrinters();}
for(const tab of document.querySelectorAll(".tab"))tab.addEventListener("click",()=>show(tab.dataset.page));
$("machine").addEventListener("change",loadProfile);$("search").addEventListener("input",renderProfiles);
$("reload-jobs").addEventListener("click",listJobs);$("reload-archives").addEventListener("click",listArchives);
for(const section of ["jobs","archives"])for(const [direction,delta] of [["prev",-50],["next",50]])$(section+"-"+direction).addEventListener("click",()=>{state.offsets[section]=Math.max(0,state.offsets[section]+delta);section==="jobs"?listJobs():listArchives();});
$("refresh").addEventListener("click",()=>{overview();if(!state.pending&&!state.importing)catalogue();if(state.page==="jobs")listJobs();if(state.page==="archives")listArchives();loadPrinters();});
const printerStates={idle:"Au repos",printing:"Impression en cours",preheating:"Préchauffage",auto_leveling:"Nivellement",vibrating:"Calibration des vibrations",flow_calibrating:"Calibration du débit",pausing:"Mise en pause",paused:"En pause",resuming:"Reprise",resumed:"Reprise",finished:"Terminée",finish:"Terminée",completed:"Terminée",stopping:"Arrêt en cours",stopped:"Arrêtée",stoped:"Arrêtée",busy:"Occupée",error:"Erreur",offline:"Hors ligne"};
let printersPending=false,printersLast=0,printerRows=[];
const printerTemp=value=>Number.isFinite(value)?value.toLocaleString("fr-FR")+" °C":"—";
const aceNames={integrated:"Changeur multicolore intégré",ace_pro:"ACE Pro",ace_2_pro:"ACE 2 Pro",unknown:"Unité multicolore · type inconnu"};
const aceMinutes=value=>Number.isFinite(value)?(value>=60?Math.floor(value/60)+" h "+value%60+" min":value+" min"):"—";
const aceBool=value=>value===true?"Activé":value===false?"Désactivé":"—";
function renderAccessories(d){
  const area=el("section","ace-section");
  area.append(text("h4","Unités multicolores et ACE"));
  const units=Array.isArray(d.accessories)?d.accessories:[];
  if(!units.length)area.append(text("small","Aucune unité détectée pour cette imprimante."));
  for(const a of units){
    const box=el("div","ace-unit");
    const title=aceNames[a.kind]||aceNames.unknown;
    box.append(text("strong",title+(a.kind!=="integrated"&&Number.isInteger(a.index)&&a.index>=0?" · #"+(a.index+1):"")));
    const reported=a.availability==="reported";
    box.append(text("span",reported?"Détecté dans Home Assistant":"Enregistré · présence non confirmée","badge "+(reported?"ok":"")));
    if(!reported){box.append(text("small","En attente de données de l’unité."));area.append(box);continue;}
    const metrics=el("div","ace-metrics");
    const fields=[["Emplacement actif",a.loaded_slot===null||a.loaded_slot===undefined?"—":String(a.loaded_slot).toLowerCase()==="none"?"Aucun":String(a.loaded_slot)],["Alimentation auto",aceBool(a.auto_feed)]];
    if(a.kind!=="integrated")fields.push(["Température",printerTemp(a.temperature)],["Humidité",Number.isFinite(a.humidity)?a.humidity.toLocaleString("fr-FR")+" %":"—"],["Séchage",a.drying===true?"En cours":a.drying===false?"Arrêté":"—"],["Temps restant",aceMinutes(a.drying_remaining)]);
    for(const [label,value] of fields){const metric=el("div");metric.append(text("small",label),text("strong",value));metrics.append(metric);}
    box.append(metrics);
    const slots=el("div","ace-slots");
    for(const slot of Array.isArray(a.slots)?a.slots:[]){
      const spool=el("div","ace-slot");
      const dot=el("span","ace-color");
      if(slot.status==="loaded"&&/^#[a-fA-F0-9]{6}$/.test(slot.color||""))dot.style.backgroundColor=slot.color;
      else dot.classList.add("unknown");
      dot.setAttribute("aria-label",slot.color&&/^#[a-fA-F0-9]{6}$/.test(slot.color)?slot.color:"Couleur inconnue");
      const details=el("div");
      const name=slot.status==="empty"?"Vide":slot.status==="loaded"?(slot.material||"Matière inconnue"):"Indisponible";
      details.append(text("strong","Bobine "+slot.slot+" · "+name));
      if(slot.status==="loaded")details.append(text("small",(slot.color&&/^#[a-fA-F0-9]{6}$/.test(slot.color)?slot.color+" · ":"")+(Number.isFinite(slot.remaining)?slot.remaining.toLocaleString("fr-FR")+" % restants":"Quantité inconnue")));
      spool.append(dot,details);slots.append(spool);
    }
    box.append(slots);area.append(box);
  }
  if(d.accessories_uncertain>0)area.append(text("small","Association non confirmée : "+d.accessories_uncertain+" unité(s) ignorée(s)."));
  return area;
}
function renderPrinters(items){
  const root=$("printers-list");const choices=new Map([...root.querySelectorAll("select[data-printer]")].map(s=>[s.dataset.printer,s.value]));const focused=document.activeElement?.dataset?.printer;root.replaceChildren();
  if(!items.length){root.append(text("p","Aucune imprimante Anycubic détectée dans le registre Home Assistant."));return;}
  for(const d of items){
    const card=el("article","printer-tile");
    const picture=el("div","printer-picture"+(d.availability==="offline"?" unavailable":""));
    if(d.image&&/^printer_kobra_[a-z0-9_]+\.webp$/.test(d.image)){
      const img=document.createElement("img");img.src=new URL("web/"+d.image,document.baseURI);img.alt="Illustration "+d.model;img.loading="lazy";picture.append(img);
      img.addEventListener("error",()=>{picture.replaceChildren(text("span","▣","printer-placeholder"));});
    }else picture.append(text("span","▣","printer-placeholder"));
    const heading=el("div","printer-heading");heading.append(text("h3",d.name),text("small",d.model));
    const label=d.availability==="offline"?"Hors ligne / indisponible":d.availability!=="reported"?"État non confirmé":printerStates[d.status]||"État : "+d.status;
    heading.append(text("span",label,"badge "+(d.availability==="offline"?"error":d.availability==="reported"&&d.status!=="error"?"ok":"")));
    card.append(picture,heading);
    const readings=el("div","printer-readings");
    for(const [name,value] of [["Buse",printerTemp(d.nozzle)],["Plateau",printerTemp(d.bed)]]){
      const metric=el("div");metric.append(text("small",name),text("strong",value));readings.append(metric);
    }
    card.append(readings);
    if(Number.isFinite(d.progress)){
      const bar=document.createElement("progress");bar.max=100;bar.value=d.progress;bar.setAttribute("aria-label","Progression de "+d.name);
      const time=Number.isFinite(d.remaining)?" · "+(d.remaining>=60?Math.floor(d.remaining/60)+" h "+d.remaining%60+" min":d.remaining+" min")+" restantes":"";
      card.append(text("p",d.progress.toLocaleString("fr-FR")+" %"+time,"printer-progress-text"),bar);
    }
    if(d.filename)card.append(text("p",d.filename,"printer-file"));
    card.append(renderAccessories(d));
    const profiles=state.machines.filter(m=>m.model===d.model);
    if(profiles.length){
      const label=el("label");label.append(document.createTextNode("Diamètre de buse à utiliser"));
      const sel=document.createElement("select");sel.dataset.printer=d.id;const placeholder=text("option","Choisir une buse");placeholder.value="";sel.append(placeholder);
      for(const m of profiles){const opt=text("option",m.nozzle+" mm");opt.value=m.machine;sel.append(opt);}
      const btn=text("button","Trancher pour ce modèle","secondary");btn.type="button";sel.value=choices.get(d.id)||"";btn.disabled=!sel.value;
      sel.addEventListener("change",()=>{btn.disabled=!sel.value;});
      btn.addEventListener("click",()=>{if(state.pending||state.importing){notice("Attends la fin de la tâche en cours.",true);return;}if(!state.machines.some(m=>m.machine===sel.value&&m.model===d.model))return;show("slice");$("machine").value=sel.value;loadProfile();});
      label.append(sel);card.append(label,btn);
    }else card.append(text("small","Aucun profil exact disponible pour ce modèle."));
    root.append(card);
    if(focused===d.id)card.querySelector("select")?.focus({preventScroll:true});
  }
}
async function loadPrinters(){
  if(printersPending)return;printersPending=true;
  $("reload-printers").disabled=true;
  try{
    const data=await api("printers",{signal:AbortSignal.timeout(18000)});
    if(!Array.isArray(data.items)||!Number.isFinite(Date.parse(data.checked_at)))throw new Error("Liste non confirmée.");
    printerRows=data.items;
    $("printers-tab-count").textContent="("+data.items.length+")";
    const confirmed=data.items.reduce((n,d)=>n+(Array.isArray(d.accessories)?d.accessories.filter(a=>a.availability==="reported").length:0),0);
    $("printers-status").textContent=data.items.length+" imprimante(s) détectée(s) · "+confirmed+" unité(s) multicolore(s) confirmée(s) par HA · Actualisé à "+new Date(data.checked_at).toLocaleTimeString("fr-FR");
    renderPrinters(data.items);
  }catch(e){
    printerRows=[];$("printers-list").replaceChildren();$("printers-tab-count").textContent="";
    $("printers-status").textContent="Détection indisponible : "+e.message+" Les anciens états ne sont pas affichés.";
  }finally{printersPending=false;printersLast=Date.now();$("reload-printers").disabled=false;}
}
$("reload-printers").addEventListener("click",loadPrinters);
loadPrinters();
setInterval(()=>{if(document.visibilityState==="visible"&&state.page==="printers"&&Date.now()-printersLast>=14000)loadPrinters();},15000);
overview();catalogue();setInterval(()=>{if(document.visibilityState==="visible"){overview();if(state.page==="jobs")listJobs();}},10000);

const transfer={file:null,identity:null,blob:null,verified:null,generation:0,busy:false};
function transferButton(file){const b=text("button","Envoyer…","secondary");b.type="button";b.addEventListener("click",()=>openTransfer(file));return b;}
function transferMessage(message,error=false){$("transfer-status").textContent=message;$("transfer-status").className=error?"notice error":"notice";}
function invalidateTransfer(){transfer.verified=null;$("transfer-confirm").checked=false;$("transfer-confirm").disabled=true;$("transfer-send").disabled=true;}
function targetSerial(){return $("transfer-serial").value.trim()||$("transfer-device").value;}
function transferButtons(){
  const network=Boolean(transfer.identity&&AnyControlTransfer.isSupported(transfer.identity.model));
  $("transfer-network").hidden=!network;
  $("transfer-discover").disabled=transfer.busy||!network;
  $("transfer-check").disabled=transfer.busy||!network;
  $("transfer-confirm").disabled=transfer.busy||!transfer.verified;
  $("transfer-send").disabled=transfer.busy||!transfer.verified||!$("transfer-confirm").checked;
  $("transfer-close").disabled=transfer.busy;
  for(const id of ["transfer-token","transfer-device","transfer-serial"])$(id).disabled=transfer.busy;
}
async function boundedBlob(path,size){
  if(!Number.isFinite(size)||size<=0||size>AnyControlTransfer.LIMIT)throw new Error("Fichier indisponible ou supérieur à 100 Mio.");
  const response=await fetch(url(path),{credentials:"same-origin",cache:"no-store",redirect:"error"});
  if(!response.ok||!response.body)throw new Error("G-code introuvable.");
  const reader=response.body.getReader(), chunks=[];let total=0;
  try{while(true){const {done,value}=await reader.read();if(done)break;total+=value.byteLength;if(total>AnyControlTransfer.LIMIT||total>size){await reader.cancel();throw new Error("Taille du G-code modifiée.");}chunks.push(value);}}finally{reader.releaseLock();}
  if(total!==size)throw new Error("Le G-code est incomplet ou modifié.");
  return new Blob(chunks,{type:"application/octet-stream"});
}
async function openTransfer(file){
  if(transfer.busy)return;
  transfer.generation++;const generation=transfer.generation;
  transfer.file=file;transfer.identity=null;transfer.blob=null;transfer.verified=null;
  $("transfer-token").value="";$("transfer-serial").value="";fillSelect("transfer-device",[{value:"",label:"-- Choisir --"}],"");
  $("transfer-info").textContent=file.name+" · Plateau "+file.plate+" · "+bytes(file.size);
  const links=$("transfer-links");links.replaceChildren(download(file.job?file.path+"&export=true":file.path,"Télécharger le G-code"));
  if(file.job)links.append(download("jobs/"+encodeURIComponent(file.job)+"/model","Récupérer le modèle original"));
  $("transfer-export-info").textContent=file.job?"Conserve le profil exact de la machine. Le modèle original est disponible tant que la tâche n’a pas expiré.":"Cette archive contient le G-code. Le modèle original reste accessible dans l’historique si sa tâche n’a pas expiré.";
  transferMessage("Lecture et contrôle du fichier…");invalidateTransfer();transferButtons();$("transfer-dialog").showModal();
  try{
    const blob=await boundedBlob(file.path,file.size);if(generation!==transfer.generation)return;
    const info=await AnyControlTransfer.inspect(blob,state.machines,file.machine);if(generation!==transfer.generation)return;
    transfer.blob=blob;transfer.identity=info;
    $("transfer-info").textContent=file.name+" · "+info.model+" · buse "+info.nozzle+" mm · Plateau "+file.plate;
    if(AnyControlTransfer.isSupported(info.model))transferMessage("G-code compatible détecté. Vérifie la destination Home Assistant avant transfert.");
    else transferMessage("L’intégration Anycubic Home Assistant ne prend pas encore en charge le transfert vers "+info.model+". Utilise l’export ci-dessous. Aucun transfert automatique.");
  }catch(e){if(generation===transfer.generation)transferMessage(e.message,true);}
  if(generation===transfer.generation)transferButtons();
}
$("transfer-dialog").addEventListener("cancel",e=>{if(transfer.busy)e.preventDefault();});
$("transfer-dialog").addEventListener("close",()=>{transfer.generation++;transfer.blob=null;transfer.identity=null;transfer.file=null;invalidateTransfer();$("transfer-token").value="";$("transfer-serial").value="";});
$("transfer-close").addEventListener("click",()=>{if(!transfer.busy)$("transfer-dialog").close();});
for(const id of ["transfer-token","transfer-device","transfer-serial"])$(id).addEventListener("input",()=>{invalidateTransfer();transferButtons();});
$("transfer-confirm").addEventListener("change",transferButtons);
$("transfer-discover").addEventListener("click",async()=>{
  if(transfer.busy||!transfer.identity)return;transfer.busy=true;invalidateTransfer();transferButtons();transferMessage("Lecture du registre Home Assistant…");
  try{
    const registry=await AnyControlTransfer.connectRegistry(location.origin,$("transfer-token").value);
    const candidates=AnyControlTransfer.devices(registry,transfer.identity.model);
    fillSelect("transfer-device",[{value:"",label:"-- Choisir --"},...candidates.map(d=>({label:d.name+" · "+d.serial.slice(-6),value:d.serial}))],"");
    $("transfer-serial").value="";
    transferMessage(candidates.length?"Imprimantes compatibles détectées. Sélectionne la destination.":"Aucune imprimante compatible détectée. Vérifie le modèle ou renseigne son numéro de série.",!candidates.length);
  }catch(e){transferMessage(e.message+" Tu peux renseigner le numéro de série manuellement.",true);}
  finally{transfer.busy=false;transferButtons();}
});
$("transfer-check").addEventListener("click",async()=>{
  if(transfer.busy||!transfer.identity)return;transfer.busy=true;invalidateTransfer();transferButtons();transferMessage("Vérification du modèle et de l’état…");
  try{const serial=targetSerial();await AnyControlTransfer.verify(fetch,location.origin,serial,$("transfer-token").value,transfer.identity);transfer.verified=serial;transferMessage("Cible vérifiée : "+transfer.identity.model+" · série "+serial.slice(-6)+". Confirme la buse et le filament sur la machine.");}
  catch(e){transferMessage(e.message,true);}
  finally{transfer.busy=false;transferButtons();}
});
$("transfer-send").addEventListener("click",async()=>{
  if(transfer.busy||!transfer.verified||!$("transfer-confirm").checked||targetSerial()!==transfer.verified||!transfer.blob)return;
  transfer.busy=true;transferButtons();transferMessage("Transfert en cours, sans lancement de l’impression…");
  try{
    const nonce=Array.from(crypto.getRandomValues(new Uint8Array(6)),b=>b.toString(16).padStart(2,"0")).join("");
    const name=AnyControlTransfer.uniqueFilename(transfer.file.name,transfer.file.plate,nonce);
    const result=await AnyControlTransfer.upload(fetch,location.origin,transfer.verified,$("transfer-token").value,transfer.identity,transfer.blob,name);
    transferMessage(result.verified?"Fichier stocké et confirmé par Home Assistant : "+result.name+". Impression non lancée.":"Transfert accepté mais stockage non confirmé. Vérifie l’écran de l’imprimante avant toute nouvelle tentative.");
  }catch(e){transferMessage(e.message+" Aucun renvoi automatique.",true);}
  finally{transfer.busy=false;invalidateTransfer();$("transfer-token").value="";transferButtons();}
});
