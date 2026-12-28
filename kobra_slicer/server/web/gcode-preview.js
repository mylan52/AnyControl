"use strict";
// Read-only GPU line rendering of stored G-code. No printer connection or commands.
(()=>{
 const by=id=>document.getElementById(id), panel=by("gcode-preview"), canvas=by("gcode-canvas"),
  status=by("gcode-preview-status"),info=by("gcode-preview-info"),notes=by("gcode-preview-notes"),
  chooser=by("gcode-preview-plate"),slider=by("gcode-layer"),mode=by("gcode-layer-mode"),color=by("gcode-color-mode"),
  modal=by("gcode-preview-dialog"),inline=by("gcode-preview-inline"),host=by("gcode-preview-modal-host");
 const filters=[...panel.querySelectorAll("[data-path-kind]")], buttons=[...panel.querySelectorAll("button")];
 let gl,program,buffer,data=null,sources=[],current=null,seq=0,controller=null,frame=0,selectedCounts=[],
   yaw=-.65,pitch=-.85,zoom=1,center=[0,0,0],extent=1,points=new Map(),initial=null;
 function enabled(on){slider.disabled=!on;mode.disabled=!on;color.disabled=!on||!data?.tool_colors.length;
  for(const x of [...filters,...buttons])x.disabled=!on;chooser.disabled=sources.length<2;}
 function schedule(){if(!frame)frame=requestAnimationFrame(draw);}
 function clear(){if(gl&&buffer)gl.deleteBuffer(buffer);buffer=null;data=null;selectedCounts=[];info.textContent="";notes.textContent="";enabled(false);schedule();}
 function abort(){seq++;controller?.abort();controller=null;}
 function reset(){abort();clear();sources=[];current=null;panel.hidden=true;chooser.replaceChildren();if(modal.open)modal.close();inline.append(panel);}
 function shader(type,source){const s=gl.createShader(type);gl.shaderSource(s,source);gl.compileShader(s);if(!gl.getShaderParameter(s,gl.COMPILE_STATUS)){gl.deleteShader(s);throw Error("Rendu graphique indisponible.");}return s;}
 function init(){
  if(gl&&!gl.isContextLost()&&program)return;
  gl=canvas.getContext("webgl",{antialias:true,alpha:false});
  if(!gl)throw Error("WebGL n’est pas disponible dans ce navigateur.");
  const vs=shader(gl.VERTEX_SHADER,`
   attribute vec3 p;attribute float kind;attribute vec3 toolColor;
   uniform vec3 center;uniform vec2 angles;uniform vec2 screenScale;uniform float extent;
   uniform vec3 showA;uniform vec3 showB;uniform float byTool;uniform float shade;
   varying vec3 lineColor;varying float visible;
   vec3 rot(vec3 v){float a=cos(angles.x),b=sin(angles.x),c=cos(angles.y),d=sin(angles.y);vec3 q=vec3(a*v.x-b*v.y,b*v.x+a*v.y,v.z);return vec3(q.x,c*q.y-d*q.z,d*q.y+c*q.z);}
   void main(){
    vec3 r=rot((p-center)/extent);gl_Position=vec4(r.x*screenScale.x,r.y*screenScale.y,-r.z*.8,1.);
    vec3 c;float on;
    if(kind<.5){c=vec3(.48,.57,.68);on=showA.x;}
    else if(kind<1.5){c=vec3(.28,.67,.95);on=showA.y;}
    else if(kind<2.5){c=vec3(.32,.90,.48);on=showA.z;}
    else if(kind<3.5){c=vec3(.92,.56,.98);on=showB.x;}
    else if(kind<4.5){c=vec3(.98,.65,.31);on=showB.y;}
    else{c=vec3(.98,.87,.33);on=showB.z;}
    if(byTool>.5&&kind>.5&&(kind<1.5||kind>3.5))c=toolColor;
    lineColor=c*shade;visible=on;
   }`);
  const fs=shader(gl.FRAGMENT_SHADER,`
   precision mediump float;varying vec3 lineColor;varying float visible;
   void main(){if(visible<.5)discard;gl_FragColor=vec4(lineColor,1.);}
   `);
  program=gl.createProgram();gl.attachShader(program,vs);gl.attachShader(program,fs);gl.linkProgram(program);
  gl.deleteShader(vs);gl.deleteShader(fs);
  if(!gl.getProgramParameter(program,gl.LINK_STATUS))throw Error("Rendu graphique indisponible.");
  gl.enable(gl.DEPTH_TEST);
 }
 function rgb(hex){
  if(typeof hex!=="string"||!/^#[0-9A-F]{6}(?:[0-9A-F]{2})?$/i.test(hex))return [.36,.69,.96];
  const c=[1,3,5].map(i=>parseInt(hex.slice(i,i+2),16)/255);
  // Very dark filament is lightened solely for contrast against the canvas.
  return Math.max(...c)<.38?c.map(v=>.28+v*.65):c;
 }
 function upload(d){
  if(d.encoding!=="float32-le-base64-8"||!Number.isInteger(d.segments)||d.segments<1||d.segments>220000||!Array.isArray(d.layers)||!d.layers.length||d.layers.length>10000||!Array.isArray(d.tool_colors))throw Error("Données de trajectoires invalides.");
  const raw=atob(d.paths);if(raw.length!==d.segments*32)throw Error("Trajectoires incomplètes.");
  const bytes=new Uint8Array(raw.length);for(let i=0;i<raw.length;i++)bytes[i]=raw.charCodeAt(i);
  const dv=new DataView(bytes.buffer),vertices=new Float32Array(d.segments*14);
  let next=0;selectedCounts=[];
  for(const l of d.layers){
   if(l.start!==next||!Number.isInteger(l.count)||l.count<0||next+l.count>d.segments)throw Error("Index de couche invalide.");
   const counts=[0,0,0,0,0,0];
   for(let i=next;i<next+l.count;i++){
    const values=Array.from({length:8},(_,j)=>dv.getFloat32((i*8+j)*4,true));
    if(values.some(v=>!Number.isFinite(v))||!Number.isInteger(values[6])||values[6]<0||values[6]>5)throw Error("Trajectoire invalide.");
    const kind=values[6],tool=values[7],c=rgb(d.tool_colors[tool]);counts[kind]++;
    vertices.set([values[0],values[1],values[2],kind,...c,values[3],values[4],values[5],kind,...c],i*14);
   }
   next+=l.count;selectedCounts.push(counts);
  }
  if(next!==d.segments)throw Error("Trajectoires incomplètes.");
  if(buffer)gl.deleteBuffer(buffer);buffer=gl.createBuffer();gl.bindBuffer(gl.ARRAY_BUFFER,buffer);gl.bufferData(gl.ARRAY_BUFFER,vertices,gl.STATIC_DRAW);
  if(gl.getError()!==gl.NO_ERROR)throw Error("Mémoire graphique insuffisante.");
  // Keep only metadata in memory, not the base64 geometry after GL upload.
  delete d.paths;
 }
 function fit(){
  if(!data)return;
  const b=filters[0].checked?data.travel_bounds:data.bounds;
  if(!Array.isArray(b)||b.length!==2||b.some(v=>!Array.isArray(v)||v.length!==3||!v.every(Number.isFinite)))throw Error("Dimensions invalides.");
  center=b[0].map((x,i)=>(x+b[1][i])/2);extent=Math.max(.01,Math.hypot(...b[0].map((x,i)=>b[1][i]-x)))*.63;
  yaw=-.65;pitch=-.85;zoom=1;schedule();
 }
 function draw(){
  frame=0;if(!gl||gl.isContextLost()||!program)return;
  const rect=canvas.getBoundingClientRect();if(!rect.width||!rect.height)return;
  const dpr=Math.min(window.devicePixelRatio||1,2),w=Math.max(1,Math.min(1600,Math.round(rect.width*dpr))),h=Math.max(1,Math.min(1200,Math.round(rect.height*dpr)));
  if(canvas.width!==w||canvas.height!==h){canvas.width=w;canvas.height=h;}
  gl.viewport(0,0,w,h);gl.clearColor(.055,.085,.13,1);gl.clear(gl.COLOR_BUFFER_BIT|gl.DEPTH_BUFFER_BIT);
  if(!data||!buffer)return;
  const l=data.layers[Number(slider.value)-1];if(!l)return;
  gl.useProgram(program);gl.bindBuffer(gl.ARRAY_BUFFER,buffer);
  for(const [name,n,offset] of [["p",3,0],["kind",1,12],["toolColor",3,16]]){const loc=gl.getAttribLocation(program,name);if(loc<0)continue;gl.enableVertexAttribArray(loc);gl.vertexAttribPointer(loc,n,gl.FLOAT,false,28,offset);}
  gl.uniform3fv(gl.getUniformLocation(program,"center"),center);gl.uniform2f(gl.getUniformLocation(program,"angles"),yaw,pitch);
  gl.uniform1f(gl.getUniformLocation(program,"extent"),extent);gl.uniform2f(gl.getUniformLocation(program,"screenScale"),zoom*Math.min(1,h/w),zoom*Math.min(1,w/h));
  const mask=filters.map(c=>Number(c.checked));gl.uniform3fv(gl.getUniformLocation(program,"showA"),mask.slice(0,3));gl.uniform3fv(gl.getUniformLocation(program,"showB"),mask.slice(3,6));
  gl.uniform1f(gl.getUniformLocation(program,"byTool"),Number(color.value==="tool"&&data.tool_colors.length>0));
  const shade=gl.getUniformLocation(program,"shade");
  if(mode.value==="cumulative"&&l.start){gl.uniform1f(shade,.68);gl.drawArrays(gl.LINES,0,l.start*2);}
  gl.uniform1f(shade,1);gl.drawArrays(gl.LINES,l.start*2,l.count*2);
 }
 function update(){
  if(!data)return;const index=Number(slider.value)-1,l=data.layers[index];if(!l)return;
  by("gcode-layer-label").textContent="Couche "+(index+1)+" / "+data.layers.length+(Number.isFinite(l.z)?" · Z "+l.z.toLocaleString("fr-FR",{maximumFractionDigits:3})+" mm":"")+(Number.isFinite(l.height)?" · hauteur "+l.height.toLocaleString("fr-FR",{maximumFractionDigits:3})+" mm":"");
  const counts=[0,0,0,0,0,0];for(let i=mode.value==="cumulative"?0:index;i<=index;i++)for(let j=0;j<6;j++)counts[j]+=selectedCounts[i][j];
  const shown=counts.reduce((sum,n,i)=>sum+(filters[i].checked?n:0),0);
  info.textContent=shown.toLocaleString("fr-FR")+" segments affichés • "+counts[2].toLocaleString("fr-FR")+" segments de support"+(filters[2].checked?"":" (masqués)")+" • "+data.total_segments.toLocaleString("fr-FR")+" trajets détectés au total";
  by("gcode-layer-prev").disabled=index===0;by("gcode-layer-next").disabled=index===data.layers.length-1;
  schedule();
 }
 async function load(index){
  if(!sources[index])return;
  if(current===index&&data)return;
  abort();clear();const request=seq;current=index;chooser.value=String(index);controller=new AbortController();
  status.textContent="Analyse du G-code stocké…";
  try{
   const response=await fetch(new URL("web-api/"+sources[index].path,document.baseURI),{cache:"no-store",credentials:"same-origin",signal:controller.signal});
   const d=await response.json();if(request!==seq)return;
   if(!response.ok)throw Error(typeof d.detail==="string"?d.detail:"Aperçu indisponible.");
   init();upload(d);data=d;enabled(true);slider.min="1";slider.max=String(d.layers.length);slider.value=slider.max;mode.value="cumulative";color.value="feature";
   filters.forEach((f,i)=>{f.checked=i!==0;});
   for(let i=0;i<filters.length;i++)filters[i].disabled=!d.categories[i];
   status.textContent=sources[index].label+(d.sampled?" · Aperçu échantillonné":" · Trajectoires du G-code");
   notes.textContent=d.notes.join(" ")+(d.tool_colors.length?" Couleurs : "+d.tool_colors.map((c,i)=>(i+1)+" "+c).join(" · ")+". Les couleurs sombres sont éclaircies pour la lisibilité.":"");
   fit();update();
  }catch(e){if(request!==seq)return;clear();status.textContent=e.message+" Le téléchargement du G-code reste disponible.";}
 }
 function show(list,asModal=false){
  if(!list.length)return;
  // The result is already analysed: reopening the same inline view only
  // scrolls to it, rather than downloading/parsing the G-code a second time.
  if(!asModal&&data&&panel.parentElement===inline&&sources.length===list.length&&sources.every((s,i)=>s.path===list[i].path)){
    panel.scrollIntoView({block:"start"});schedule();return;
  }
  abort();clear();sources=list;current=null;
  if(asModal){host.append(panel);if(!modal.open)modal.showModal();}
  else{if(modal.open)modal.close();inline.append(panel);}
  panel.hidden=false;chooser.replaceChildren(...sources.map((s,i)=>new Option(s.label,String(i))));enabled(false);load(0);
 }
 chooser.addEventListener("change",()=>load(Number(chooser.value)));
 slider.addEventListener("input",update);mode.addEventListener("change",update);color.addEventListener("change",update);
 for(const f of filters)f.addEventListener("change",()=>{if(f===filters[0])fit();update();});
 by("gcode-layer-prev").addEventListener("click",()=>{slider.value=String(Math.max(1,Number(slider.value)-1));update();});
 by("gcode-layer-next").addEventListener("click",()=>{slider.value=String(Math.min(Number(slider.max),Number(slider.value)+1));update();});
 function magnify(ratio){if(data){zoom=Math.max(.2,Math.min(8,zoom*ratio));schedule();}}
 by("gcode-zoom-in").addEventListener("click",()=>magnify(1.25));by("gcode-zoom-out").addEventListener("click",()=>magnify(.8));
 by("gcode-fit").addEventListener("click",fit);by("gcode-top").addEventListener("click",()=>{yaw=0;pitch=0;schedule();});
 canvas.addEventListener("wheel",e=>{if(data){e.preventDefault();magnify(Math.exp(-Math.max(-100,Math.min(100,e.deltaY))*.006));}},{passive:false});
 function gesture(){const p=[...points.values()];return p.length===1?p[0]:p.length===2?{distance:Math.max(1,Math.hypot(p[0].x-p[1].x,p[0].y-p[1].y))}:null;}
 canvas.addEventListener("pointerdown",e=>{if(!data||points.size>=2)return;canvas.setPointerCapture(e.pointerId);points.set(e.pointerId,{x:e.clientX,y:e.clientY});initial=gesture();});
 canvas.addEventListener("pointermove",e=>{if(!points.has(e.pointerId))return;points.set(e.pointerId,{x:e.clientX,y:e.clientY});const g=gesture();
  if(initial&&g){if(g.distance&&initial.distance)magnify(g.distance/initial.distance);else if(g.x!==undefined&&initial.x!==undefined){yaw+=(g.x-initial.x)*.012;pitch=Math.max(-Math.PI,Math.min(Math.PI,pitch+(g.y-initial.y)*.012));schedule();}}initial=g;});
 for(const type of ["pointerup","pointercancel","lostpointercapture"])canvas.addEventListener(type,e=>{points.delete(e.pointerId);initial=gesture();});
 canvas.addEventListener("keydown",e=>{if(!data||!["ArrowLeft","ArrowRight","ArrowUp","ArrowDown","+","-","=","Home"].includes(e.key))return;e.preventDefault();
  if(e.key==="Home")fit();else if(["+","-","="].includes(e.key))magnify(e.key==="-"?.8:1.25);
  else{yaw+=e.key==="ArrowLeft"?-.15:e.key==="ArrowRight"?.15:0;pitch=Math.max(-Math.PI,Math.min(Math.PI,pitch+(e.key==="ArrowUp"?-.15:e.key==="ArrowDown"?.15:0)));schedule();}});
 by("gcode-preview-close").addEventListener("click",()=>modal.close());
 modal.addEventListener("close",()=>{if(panel.parentElement===host){abort();clear();panel.hidden=true;inline.append(panel);sources=[];current=null;}});
 canvas.addEventListener("webglcontextlost",e=>{e.preventDefault();clear();program=null;status.textContent="Contexte graphique interrompu. Rouvrez l’aperçu."});
 if("ResizeObserver" in window)new ResizeObserver(schedule).observe(canvas);else window.addEventListener("resize",schedule);
 window.GcodePreview={show,reset,resize:schedule};enabled(false);
})();
