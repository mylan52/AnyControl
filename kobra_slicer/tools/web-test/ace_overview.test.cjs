/* Real Ingress page + real WebSocket parser, synthetic HA registry only. */
const {chromium}=require("playwright");
const assert=require("node:assert/strict");
const base="http://127.0.0.1:19808/api/hassio_ingress/"+"a".repeat(48)+"/";
async function eventually(fn,timeout=22000){
 const until=Date.now()+timeout;
 while(Date.now()<until){if(await fn())return;await new Promise(r=>setTimeout(r,200));}
 throw new Error("Visible ACE condition not reached");
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.WEB_CHROME||undefined,headless:true,args:["--no-sandbox","--disable-dev-shm-usage"]});
 try{
  const page=await browser.newPage({viewport:{width:1360,height:950}});
  const errors=[];const writes=[];
  page.on("pageerror",e=>errors.push(String(e)));
  page.on("request",r=>{if(!["GET","HEAD"].includes(r.method()))writes.push(r.url());});
  await page.goto(base);
  await page.click('[data-page="printers"]');
  await eventually(async()=>await page.locator(".printer-tile").count()===3);
  const x=page.locator(".printer-tile").filter({hasText:"Kobra X de démonstration"});
  const k4=page.locator(".printer-tile").filter({hasText:"Kobra 4 de démonstration"});
  const second=page.locator(".printer-tile").filter({hasText:"Seconde Kobra X"});
  assert.match(await x.innerText(),/Changeur multicolore intégré/);
  assert.match(await x.innerText(),/Bobine 1 · TPU/);
  assert.match(await x.innerText(),/100 % restants/);
  assert.equal(await x.locator(".ace-color").first().evaluate(e=>getComputedStyle(e).backgroundColor),"rgb(111, 111, 111)");
  assert.doesNotMatch(await x.locator(".ace-section").innerText(),/Séchage|ACE 2 Pro/);
  assert.match(await k4.locator(".ace-section").innerText(),/ACE 2 Pro.*#1/s);
  assert.match(await k4.locator(".ace-section").innerText(),/présence non confirmée/);
  assert.equal(await k4.locator(".ace-slot").count(),0);
  assert.match(await second.locator(".ace-section").innerText(),/ACE Pro.*55 °C.*23 %.*En cours.*3 h 2 min/s);
  assert.equal(await page.locator(".ace-section button").count(),0);
  // No click: 15-second visible-tab poll picks up both units on a newly added printer.
  await eventually(async()=>await page.locator(".printer-tile").count()===4);
  const newPrinter=page.locator(".printer-tile").filter({hasText:"Nouvelle S1"});
  assert.equal(await newPrinter.locator(".ace-unit").count(),2);
  assert.match(await newPrinter.innerText(),/ACE 2 Pro.*ACE Pro/s);
  assert.match(await page.locator("#printers-status").innerText(),/4 unité\(s\) multicolore\(s\) confirmée/);
  await page.screenshot({path:(process.env.WEB_ARTIFACTS||"/tmp")+"/ace-desktop.png",fullPage:true});
  await page.setViewportSize({width:390,height:844});
  await page.screenshot({path:(process.env.WEB_ARTIFACTS||"/tmp")+"/ace-mobile.png",fullPage:true});
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
  await page.route("**/web-api/printers",r=>r.fulfill({status:503,contentType:"application/json",body:JSON.stringify({detail:"Test indisponible"})}));
  await page.click("#reload-printers");
  await eventually(async()=>await page.locator(".ace-unit").count()===0);
  assert.match(await page.locator("#printers-status").innerText(),/Détection indisponible/);
  assert.deepEqual(errors,[]);assert.deepEqual(writes,[]);
  console.log("ACE web: integrated + external + unconfirmed, slots, live automatic discovery, mobile, connection loss, no writes: PASS");
 }finally{await browser.close();}
})().catch(e=>{console.error(e);process.exit(1);});
