/* True browser/Orca sequence+color regression using synthetic two-plate project only. */
const {chromium}=require("playwright"),fs=require("fs"),path=require("path"),assert=require("node:assert/strict");
const {execFileSync}=require("node:child_process");
const out=process.env.WEB_ARTIFACTS||"/tmp/sequence-color-artifacts";
const base=process.env.WEB_BASE||"http://127.0.0.1:19808/api/hassio_ingress/"+"a".repeat(48)+"/";
fs.mkdirSync(out,{recursive:true});
let fixture=process.env.WEB_SEQUENCE_FIXTURE;
if(!fixture){
 const source=process.env.WEB_MULTI_SLOT_FIXTURE;if(!source)throw Error("WEB_SEQUENCE_FIXTURE or WEB_MULTI_SLOT_FIXTURE required");
 fixture=path.join(out,"synthetic-sequence-color.3mf");
 execFileSync("python3",[path.join(__dirname,"create_sequence_fixture.py"),source,fixture]);
}
async function eventually(fn,timeout=90000){const limit=Date.now()+timeout;while(Date.now()<limit){if(await fn())return;await new Promise(r=>setTimeout(r,150));}throw Error("Visible UI condition not reached");}
async function importProject(page){
 await page.locator("#model").setInputFiles(fixture);await page.click("#upload");
 await page.locator("#color-mode-dialog").waitFor({state:"visible"});
 assert.equal(await page.locator("#color-mode").inputValue(),"");
 assert(await page.locator("#slice-button").isDisabled());
 assert((await page.locator("#color-mode-dialog-info").innerText()).includes("7"));
 assert((await page.locator("#print-sequence-status").innerText()).includes("plateau"));
}
async function finished(page){await eventually(async()=>(await page.locator("#slice-status").innerText()).includes("terminé"));}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.WEB_CHROME||undefined,headless:true,args:["--no-sandbox","--enable-unsafe-swiftshader","--use-gl=angle","--use-angle=swiftshader"]});
 const errors=[],requests=[],results={};
 try{
  const page=await browser.newPage({viewport:{width:1360,height:950},acceptDownloads:true});
  page.on("pageerror",e=>errors.push(String(e)));page.on("request",r=>requests.push([r.method(),r.url()]));
  await page.goto(base);await eventually(async()=>await page.locator("#machine-count").innerText()==="45");
  await page.selectOption("#machine","Anycubic Kobra X 0.4 nozzle");
  await importProject(page);await page.screenshot({path:path.join(out,"color-mode-popup.png"),fullPage:true});
  await page.click("#choose-colors-cancel");assert(await page.locator("#slice-button").isDisabled());
  await page.selectOption("#color-mode","keep");await page.check("#confirm-slots");
  await page.uncheck("#arrange");assert.equal(await page.locator("#print-sequence").inputValue(),"project");
  await page.click("#slice-button");
  await eventually(async()=>(await page.locator("#slice-status").innerText()).includes("collision en impression par objet"));
  assert.equal(await page.locator("#print-sequence").inputValue(),"project");assert(await page.locator("#result").isHidden());
  await page.screenshot({path:path.join(out,"sequential-collision.png"),fullPage:true});
  await page.selectOption("#print-sequence","by layer");await page.click("#slice-button");await finished(page);
  assert((await page.locator("#result-body").innerText()).includes("Ordre par couche confirmé"));
  assert((await page.locator("#result-body").innerText()).includes("7 emplacements confirmés"));
  assert.equal(await page.locator("#result-body a").count(),2);results.collisionThenByLayer=true;
  // Explicit mode change on the same original; preserve selected plate and exact G-code.
  await page.selectOption("#color-mode","monochrome");assert(await page.locator("#confirm-slots-label").isHidden());
  await eventually(async()=>await page.locator("#preview-plate option").count()===3);
  await page.selectOption("#preview-plate","2");assert.equal(await page.locator("#plate").inputValue(),"2");
  await page.click("#slice-button");await finished(page);
  assert((await page.locator("#result-body").innerText()).includes("Monocouleur confirmé"));
  assert.equal(await page.locator("#result-body a").count(),1);
  assert((await page.locator("#result-body a").first().innerText()).includes("Plateau 2"));
  const dlPromise=page.waitForEvent("download");await page.locator("#result-body a").first().click();const dl=await dlPromise;
  const gcode=await fs.promises.readFile(await dl.path(),"utf8");
  assert(/^; print_sequence = by layer$/m.test(gcode));
  assert(/^; filament_settings_id = "?Anycubic PLA @Anycubic Kobra X 0.4 nozzle"?$/m.test(gcode));
  assert(!/^T[1-9]\d*(?:\s|$)/m.test(gcode));results.monoExactPlate=true;
  await page.selectOption("#preview-plate","0");
  await page.selectOption("#machine","Anycubic Kobra 4 0.4 nozzle");await eventually(()=>page.locator("#slice-button").isEnabled());
  await page.click("#slice-button");await finished(page);assert.equal(await page.locator("#result-body a").count(),2);
  assert((await page.locator("#result-body").innerText()).includes("Monocouleur confirmé"));results.kobra4MonoBothPlates=true;
  // Mobile prompt and independent explicit choices.
  const mobile=await browser.newPage({viewport:{width:390,height:844},isMobile:true,hasTouch:true,colorScheme:"dark"});
  mobile.on("pageerror",e=>errors.push(String(e)));mobile.on("request",r=>requests.push([r.method(),r.url()]));
  await mobile.goto(base);await eventually(async()=>await mobile.locator("#machine-count").innerText()==="45");
  await mobile.selectOption("#machine","Anycubic Kobra X 0.4 nozzle");await importProject(mobile);
  await mobile.screenshot({path:path.join(out,"color-mode-popup-mobile.png"),fullPage:true});
  await mobile.click("#choose-colors-mono");await mobile.selectOption("#print-sequence","by layer");await mobile.uncheck("#arrange");
  await mobile.click("#slice-button");await finished(mobile);
  assert((await mobile.locator("#result-body").innerText()).includes("Monocouleur confirmé"));
  assert(await mobile.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth));
  assert.equal(await mobile.locator("#result-body a").count(),2);results.mobile=true;
  assert.deepEqual(errors,[]);assert(!requests.some(([method,u])=>/\/api\/anycubic\/|\/api\/printer\/|\/api\/services\//.test(u)));results.noPrinterRequests=true;
  console.log(JSON.stringify(results));
 }finally{await browser.close();}
})().catch(err=>{console.error(err);process.exit(1);});
