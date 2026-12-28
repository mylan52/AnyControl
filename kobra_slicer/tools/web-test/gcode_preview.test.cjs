/* Real browser + actual Orca through the test-only Ingress fixture; no printer API. */
const {chromium}=require("playwright"), fs=require("fs"), path=require("path"), assert=require("node:assert/strict");
const {execFileSync}=require("node:child_process");
const input=process.env.WEB_INPUTS||"/tmp", out=process.env.WEB_ARTIFACTS||"/tmp/gcode-preview-artifacts";
const base=process.env.WEB_BASE||"http://127.0.0.1:19808/api/hassio_ingress/"+"a".repeat(48)+"/";
const support=path.join(out,"gcode-preview-support.stl");
fs.mkdirSync(out,{recursive:true});
execFileSync("python3",[path.join(__dirname,"create_support_fixture.py"),support]);
async function eventually(fn,timeout=90000){const limit=Date.now()+timeout;while(Date.now()<limit){if(await fn())return;await new Promise(r=>setTimeout(r,150));}throw Error("Condition UI non atteinte");}
const archivedButton=page=>page.locator("#archives-list .row").filter({hasText:"gcode-preview-support"}).getByRole("button",{name:"Aperçu G-code"});
async function importModel(page,file){
 await page.locator("#model").setInputFiles(file);await page.click("#upload");
 await eventually(()=>page.locator("#slice-button").isEnabled());
}
async function sliced(page){
 await page.click("#slice-button");await eventually(async()=>(await page.locator("#slice-status").innerText()).includes("terminé"));
 await eventually(async()=>(await page.locator("#gcode-preview-status").innerText()).includes("Trajectoires du G-code"));
}
const visibleCount=async page=>Number((await page.locator("#gcode-preview-info").innerText()).split(" segments affichés")[0].replace(/[\s\u202f\u00a0]/g,""));
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.WEB_CHROME||undefined,headless:true,args:["--no-sandbox","--enable-unsafe-swiftshader","--use-gl=angle","--use-angle=swiftshader"]});
 const results={},requests=[],errors=[];
 try{
  const page=await browser.newPage({viewport:{width:1360,height:950},acceptDownloads:true});
  page.on("pageerror",e=>errors.push(String(e)));page.on("request",r=>requests.push([r.method(),r.url()]));
  await page.goto(base);await eventually(async()=>await page.locator("#machine-count").innerText()==="45");
  await page.selectOption("#machine","Anycubic Kobra X 0.4 nozzle");
  await importModel(page,support);await page.check("#supports");await page.check("#archive");await sliced(page);
  const c=page.locator("#gcode-canvas"),supportToggle=page.locator('[data-path-kind="2"]');
  assert(await supportToggle.isEnabled());assert(await supportToggle.isChecked());
  const total=await visibleCount(page),top=await c.screenshot();assert(total>1000);
  await supportToggle.uncheck();await eventually(async()=>await visibleCount(page)<total);
  const without=await c.screenshot();assert(!top.equals(without),"masquer supports doit modifier le rendu");
  await supportToggle.check();await eventually(async()=>await visibleCount(page)===total);
  const max=Number(await page.locator("#gcode-layer").getAttribute("max"));assert(max>20);
  await page.selectOption("#gcode-layer-mode","single");assert(await visibleCount(page)<total);
  await page.locator("#gcode-layer").fill(String(Math.floor(max/2)));assert((await page.locator("#gcode-layer-label").innerText()).includes("Couche "+Math.floor(max/2)+" /"));
  await page.selectOption("#gcode-layer-mode","cumulative");await page.locator("#gcode-layer").fill(String(max));
  assert.equal(await visibleCount(page),total);
  await page.locator('[data-path-kind="0"]').check();assert(await visibleCount(page)>total);
  await page.locator('[data-path-kind="0"]').uncheck();
  const before=await c.screenshot();await c.press("ArrowRight");await page.click("#gcode-zoom-in");const after=await c.screenshot();assert(!before.equals(after));
  await page.click("#gcode-fit");await page.screenshot({path:path.join(out,"gcode-support-desktop.png"),fullPage:true});
  results.supports={layers:max,segments:total,toggle:true,layerNavigation:true,rotationZoom:true};
  // History/archives open the same real geometry via the private read-only API.
  await page.click('[data-page="jobs"]');await eventually(()=>page.locator("#jobs-list .row").filter({hasText:"gcode-preview-support.stl"}).count());
  await page.locator("#jobs-list .row").filter({hasText:"gcode-preview-support.stl"}).getByRole("button",{name:"Aperçu G-code"}).first().click();
  await eventually(async()=>await page.locator("#gcode-preview-dialog").isVisible()&&(await page.locator("#gcode-preview-status").innerText()).includes("Trajectoires"));
  assert.equal(await visibleCount(page),total);await page.click("#gcode-preview-close");
  await page.click('[data-page="archives"]');await eventually(()=>archivedButton(page).count());
  await archivedButton(page).first().click();await eventually(async()=>await page.locator("#gcode-preview-dialog").isVisible()&&(await page.locator("#gcode-preview-status").innerText()).includes("Trajectoires"));
  assert.equal(await visibleCount(page),total);await page.click("#gcode-preview-close");results.historyArchive=true;
  // Exact plateau chooser, not model mesh preview.
  await page.click('[data-page="slice"]');await page.uncheck("#supports");await page.uncheck("#archive");await page.uncheck("#arrange");
  await importModel(page,path.join(input,"orca-test-two-plates.3mf"));await sliced(page);
  assert.equal(await page.locator("#gcode-preview-plate option").count(),2);
  const layers1=await page.locator("#gcode-layer").getAttribute("max");
  await page.selectOption("#gcode-preview-plate","1");await eventually(async()=>(await page.locator("#gcode-preview-status").innerText()).includes("Plateau 2 · Trajectoires"));
  const layers2=await page.locator("#gcode-layer").getAttribute("max");
  assert.notEqual(layers1,layers2);results.plateaux=[Number(layers1),Number(layers2)];
  // Optional synthetic painted multi-slot fixture supplied by local/CI caller.
  const multi=process.env.WEB_MULTI_SLOT_FIXTURE;
  if(multi){
    await page.locator("#model").setInputFiles(multi);await page.click("#upload");
    await page.locator("#color-mode-dialog").waitFor({state:"visible"});await page.click("#choose-colors-keep");
    await eventually(()=>page.locator("#confirm-slots").isEnabled());
    await page.check("#confirm-slots");await sliced(page);
    assert(await page.locator("#gcode-color-mode").isEnabled());
    const feature=await c.screenshot();await page.selectOption("#gcode-color-mode","tool");assert(!(await c.screenshot()).equals(feature));
    assert((await page.locator("#gcode-preview-notes").innerText()).includes("#00FFFF"));results.multiSlotColors=true;
  }
  const mobile=await browser.newPage({viewport:{width:390,height:844},isMobile:true,hasTouch:true,colorScheme:"dark"});
  mobile.on("pageerror",e=>errors.push(String(e)));mobile.on("request",r=>requests.push([r.method(),r.url()]));
  await mobile.goto(base);await eventually(async()=>await mobile.locator("#machine-count").innerText()==="45");
  await mobile.selectOption("#machine","Anycubic Kobra X 0.4 nozzle");await importModel(mobile,support);await mobile.check("#supports");await sliced(mobile);
  assert(await mobile.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth));
  const mc=mobile.locator("#gcode-canvas"),mBefore=await mc.screenshot(),mTotal=await visibleCount(mobile);
  await mobile.locator('[data-path-kind="2"]').uncheck();assert(await visibleCount(mobile)<mTotal);
  assert(!(await mc.screenshot()).equals(mBefore));await mobile.locator('[data-path-kind="2"]').check();
  await mobile.click("#gcode-top");await mc.scrollIntoViewIfNeeded();
  const old=await mc.screenshot(),box=await mc.boundingBox(),x=box.x+box.width/2,y=box.y+box.height/2,cdp=await mobile.context().newCDPSession(mobile);
  await cdp.send("Input.dispatchTouchEvent",{type:"touchStart",touchPoints:[{x:x-30,y,id:1},{x:x+30,y,id:2}]});
  await cdp.send("Input.dispatchTouchEvent",{type:"touchMove",touchPoints:[{x:x-60,y,id:1},{x:x+60,y,id:2}]});
  await cdp.send("Input.dispatchTouchEvent",{type:"touchEnd",touchPoints:[]});
  assert(!(await mc.screenshot()).equals(old));results.mobile=true;
  await mobile.screenshot({path:path.join(out,"gcode-support-mobile.png"),fullPage:true});
  assert.deepEqual(errors,[]);
  // No printer transfer/motion endpoints were used by any preview operation.
  assert(!requests.some(([method,u])=>/\/api\/anycubic\/|\/api\/printer\/|\/api\/services\//.test(u)));
  assert(requests.filter(([method,u])=>u.includes("gcode-preview")||u.endsWith("/preview")).every(([method])=>method==="GET"));
  results.noPrinterRequests=true;console.log(JSON.stringify(results));
 }finally{await browser.close();}
})().catch(err=>{console.error(err);process.exit(1);});
