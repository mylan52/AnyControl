"use strict";
// Native WebGL preview, without external libraries, URLs or model modification.
(() => {
  const canvas=document.getElementById("model-preview-canvas"), box=document.getElementById("model-preview"),
    msg=document.getElementById("preview-status"), info=document.getElementById("preview-info"),
    notes=document.getElementById("preview-notes"), select=document.getElementById("preview-plate"),
    plateInput=document.getElementById("plate");
  const controls=[...box.querySelectorAll("button"),select];
  let gl, program, buffer, data=null, generation=0, controller=null, yaw=-0.65,pitch=-0.85,zoom=1,center=[0,0,0],span=1;
  let selectedPieces=[],frame=0,points=new Map(),initial=null;
  function setEnabled(on){for(const c of controls)c.disabled=!on;select.disabled=!on||!data?.plates.length;}
  function status(s){msg.textContent=s;}
  function release(){if(gl&&buffer)gl.deleteBuffer(buffer);buffer=null;data=null;selectedPieces=[];info.textContent="";notes.textContent="";select.replaceChildren(new Option("Projet complet","0"));setEnabled(false);schedule();}
  function reset(){
    generation++;controller?.abort();controller=null;release();box.hidden=true;
  }
  function shader(type, source){
    const sh=gl.createShader(type);gl.shaderSource(sh,source);gl.compileShader(sh);if(!gl.getShaderParameter(sh,gl.COMPILE_STATUS)){gl.deleteShader(sh);throw Error("Rendu 3D indisponible.");}return sh;
  }
  function init(){
    if(gl&&!gl.isContextLost()&&program)return;
    gl=canvas.getContext("webgl",{antialias:true,alpha:false,preserveDrawingBuffer:false});
    if(!gl)throw Error("WebGL n’est pas disponible dans ce navigateur.");
    const v=shader(gl.VERTEX_SHADER,`
       attribute vec3 p; attribute vec3 n; attribute vec3 c;
       uniform vec3 center; uniform vec2 angle; uniform vec2 scale;
       uniform float extent; varying vec3 normal; varying vec3 color;
       vec3 rotate(vec3 v){float a=cos(angle.x),b=sin(angle.x),d=cos(angle.y),e=sin(angle.y);vec3 q=vec3(a*v.x-b*v.y,b*v.x+a*v.y,v.z);return vec3(q.x,d*q.y-e*q.z,e*q.y+d*q.z);}
       void main(){vec3 r=rotate((p-center)/extent);gl_Position=vec4(r.x*scale.x,r.y*scale.y,-r.z*0.8,1.0);normal=rotate(n);color=c;}
    `);
    const f=shader(gl.FRAGMENT_SHADER,`
       precision mediump float; varying vec3 normal; varying vec3 color;
       void main(){vec3 n=normalize(normal);float lit=0.36+0.64*abs(dot(n,normalize(vec3(0.35,0.64,0.7))));gl_FragColor=vec4(color*lit,1.0);}
    `);
    program=gl.createProgram();gl.attachShader(program,v);gl.attachShader(program,f);gl.linkProgram(program);
    gl.deleteShader(v);gl.deleteShader(f);
    if(!gl.getProgramParameter(program,gl.LINK_STATUS))throw Error("Rendu 3D indisponible.");
    gl.enable(gl.DEPTH_TEST);gl.disable(gl.CULL_FACE);
  }
  const colors=[[.32,.66,.96],[.34,.83,.68],[.96,.68,.33],[.78,.53,.95],[.94,.48,.56],[.46,.79,.92]];
  function decode(d){
    if(d.encoding!=="float32-le-base64"||!Number.isInteger(d.triangles)||d.triangles<1||d.triangles>150000||!Array.isArray(d.pieces))throw Error("Aperçu invalide.");
    const raw=atob(d.positions),expected=d.triangles*9*4;if(raw.length!==expected)throw Error("Aperçu incomplet.");
    const b=new Uint8Array(raw.length);for(let i=0;i<raw.length;i++)b[i]=raw.charCodeAt(i);
    const dv=new DataView(b.buffer),pos=new Float32Array(expected/4);
    for(let i=0;i<pos.length;i++){pos[i]=dv.getFloat32(i*4,true);if(!Number.isFinite(pos[i]))throw Error("Coordonnée invalide.");}
    const packed=new Float32Array(d.triangles*27);
    let next=0;
    for(let i=0;i<d.pieces.length;i++){
      const part=d.pieces[i];if(part.start!==next||!Number.isInteger(part.count)||part.count<=0||part.start+part.count>d.triangles)throw Error("Pièce invalide.");
      next+=part.count;
      const color=colors[i%colors.length];
      for(let t=part.start;t<next;t++){
        const j=t*9,x=pos[j+3]-pos[j],y=pos[j+4]-pos[j+1],z=pos[j+5]-pos[j+2],
          a=pos[j+6]-pos[j],c=pos[j+7]-pos[j+1],e=pos[j+8]-pos[j+2];
        let nx=y*e-z*c,ny=z*a-x*e,nz=x*c-y*a,len=Math.hypot(nx,ny,nz)||1;
        nx/=len;ny/=len;nz/=len;
        for(let k=0;k<3;k++){
          let s=j+k*3,o=t*27+k*9;packed.set([pos[s],pos[s+1],pos[s+2],nx,ny,nz,...color],o);
        }
      }
    }
    if(next!==d.triangles)throw Error("Géométrie incomplète.");
    if(buffer)gl.deleteBuffer(buffer);
    buffer=gl.createBuffer();gl.bindBuffer(gl.ARRAY_BUFFER,buffer);gl.bufferData(gl.ARRAY_BUFFER,packed,gl.STATIC_DRAW);
    if(gl.getError()!==gl.NO_ERROR)throw Error("Mémoire graphique insuffisante.");
  }
  function fit(){
    const plate=Number(select.value);
    selectedPieces=data.pieces.filter(p=>!plate||p.plate===plate);
    if(!selectedPieces.length){status("Aucune géométrie confirmée pour ce plateau.");schedule();return;}
    const lo=[Infinity,Infinity,Infinity],hi=[-Infinity,-Infinity,-Infinity];
    for(const p of selectedPieces)for(let k=0;k<3;k++){lo[k]=Math.min(lo[k],p.bounds[0][k]);hi[k]=Math.max(hi[k],p.bounds[1][k]);}
    center=lo.map((x,k)=>(x+hi[k])/2);const dims=lo.map((x,k)=>hi[k]-x);
    span=Math.max(Math.hypot(...dims),0.01)*0.63;
    zoom=1;yaw=-.65;pitch=-.85;
    info.textContent=dims.map(x=>x.toLocaleString("fr-FR",{maximumFractionDigits:2})).join(" × ")+" mm · "+selectedPieces.length+" pièce(s) · "+selectedPieces.reduce((n,p)=>n+p.count,0).toLocaleString("fr-FR")+" triangles";
    status(plate?"Plateau "+plate+" · aperçu original":"Projet complet · aperçu original");schedule();
  }
  function draw(){
    frame=0;if(!gl||gl.isContextLost()||!program)return;
    const rect=canvas.getBoundingClientRect();if(!rect.width||!rect.height)return;
    const pixel=Math.min(window.devicePixelRatio||1,2),w=Math.min(1600,Math.round(rect.width*pixel)),h=Math.min(1200,Math.round(rect.height*pixel));
    if(canvas.width!==w||canvas.height!==h){canvas.width=w;canvas.height=h;}
    gl.viewport(0,0,w,h);gl.clearColor(.075,.12,.19,1);gl.clear(gl.COLOR_BUFFER_BIT|gl.DEPTH_BUFFER_BIT);
    if(!buffer||!selectedPieces.length)return;
    gl.useProgram(program);gl.bindBuffer(gl.ARRAY_BUFFER,buffer);
    for(const [name,off] of [["p",0],["n",12],["c",24]]){const loc=gl.getAttribLocation(program,name);gl.enableVertexAttribArray(loc);gl.vertexAttribPointer(loc,3,gl.FLOAT,false,36,off);}
    gl.uniform3fv(gl.getUniformLocation(program,"center"),center);gl.uniform2f(gl.getUniformLocation(program,"angle"),yaw,pitch);
    gl.uniform1f(gl.getUniformLocation(program,"extent"),span);gl.uniform2f(gl.getUniformLocation(program,"scale"),zoom*Math.min(1,h/w),zoom*Math.min(1,w/h));
    for(const p of selectedPieces)gl.drawArrays(gl.TRIANGLES,p.start*3,p.count*3);
  }
  function schedule(){if(!frame)frame=requestAnimationFrame(draw);}
  function magnify(ratio){zoom=Math.max(.2,Math.min(8,zoom*ratio));schedule();}
  async function load(job){
    reset();box.hidden=false;status("Chargement de l’aperçu 3D…");
    const request=++generation;controller=new AbortController();
    try{
      const response=await fetch(new URL("web-api/jobs/"+encodeURIComponent(job)+"/preview",document.baseURI),{cache:"no-store",credentials:"same-origin",signal:controller.signal});
      const result=await response.json();if(request!==generation)return;
      if(!response.ok)throw Error(typeof result.detail==="string"?result.detail:"Aperçu indisponible.");
      init();decode(result);data=result;
      select.replaceChildren(new Option("Projet complet","0"),...result.plates.map(p=>new Option("Plateau "+p,String(p))));
      notes.textContent=result.notes.join(" ");setEnabled(true);fit();
    }catch(error){if(request!==generation)return;release();status(error.message+" Le modèle original reste disponible au tranchage.");}
  }
  select.addEventListener("change",()=>{if(!data)return;fit();if(data.plates.length)plateInput.value=select.value;});
  // Manual advanced plate field remains authoritative for slicing.
  plateInput.addEventListener("input",()=>{if(data?.plates.includes(Number(plateInput.value))||Number(plateInput.value)===0&&data){select.value=plateInput.value||"0";fit();}});
  document.getElementById("preview-reset").addEventListener("click",()=>{if(data)fit();});
  document.getElementById("preview-zoom-in").addEventListener("click",()=>magnify(1.25));
  document.getElementById("preview-zoom-out").addEventListener("click",()=>magnify(.8));
  document.getElementById("preview-top").addEventListener("click",()=>{yaw=0;pitch=0;schedule();});
  canvas.addEventListener("wheel",e=>{if(!data)return;e.preventDefault();magnify(Math.exp(-Math.max(-100,Math.min(100,e.deltaY))*.006));},{passive:false});
  function gesture(){
    const p=[...points.values()];
    return p.length===1?{x:p[0].x,y:p[0].y}:p.length===2?{distance:Math.max(1,Math.hypot(p[0].x-p[1].x,p[0].y-p[1].y))}:null;
  }
  canvas.addEventListener("pointerdown",e=>{if(!data||points.size>=2)return;canvas.setPointerCapture(e.pointerId);points.set(e.pointerId,{x:e.clientX,y:e.clientY});initial=gesture();});
  canvas.addEventListener("pointermove",e=>{
    if(!points.has(e.pointerId))return;points.set(e.pointerId,{x:e.clientX,y:e.clientY});const view=gesture();
    if(initial&&view){if(view.distance&&initial.distance)magnify(view.distance/initial.distance);else if(view.x!==undefined&&initial.x!==undefined){yaw+=(view.x-initial.x)*.012;pitch=Math.max(-Math.PI,Math.min(Math.PI,pitch+(view.y-initial.y)*.012));schedule();}}initial=view;
  });
  for(const name of ["pointerup","pointercancel","lostpointercapture"])canvas.addEventListener(name,e=>{points.delete(e.pointerId);initial=gesture();});
  canvas.addEventListener("keydown",e=>{if(!data||!["ArrowLeft","ArrowRight","ArrowUp","ArrowDown","+","-","=","Home"].includes(e.key))return;e.preventDefault();if(e.key==="Home")fit();else if(e.key==="+"||e.key==="="||e.key==="-")magnify(e.key==="-"?.8:1.25);else{yaw+=e.key==="ArrowLeft"?-.15:e.key==="ArrowRight"?.15:0;pitch=Math.max(-Math.PI,Math.min(Math.PI,pitch+(e.key==="ArrowUp"?-.15:e.key==="ArrowDown"?.15:0)));schedule();}});
  canvas.addEventListener("webglcontextlost",e=>{e.preventDefault();release();status("Contexte graphique interrompu ; réimportez le modèle pour l’aperçu.");program=null;});
  canvas.addEventListener("webglcontextrestored",()=>{program=null;});
  if("ResizeObserver" in window)new ResizeObserver(schedule).observe(canvas);else window.addEventListener("resize",schedule);
  window.ModelPreview={load,reset,resize:schedule};setEnabled(false);
})();
