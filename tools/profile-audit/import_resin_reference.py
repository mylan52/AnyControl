#!/usr/bin/env python3
"""Read the manufacturer's published resin tables, retaining only factual settings.
Supply a locally downloaded copy of the exact official page. No network or printer access.
P1 images are transcribed separately because the HTML contains no tabular P1 numbers.
"""
import json, sys, hashlib
from pathlib import Path
from lxml import html

SOURCE = "https://wiki.anycubic.com/en/filament-and-resin/resin-settings"
src, dest = map(Path, sys.argv[1:3])
doc = html.parse(str(src))
profiles = {}
def add(model, mode, resin, fields, anchor):
    # Reference-only: no parameter completion, normalization, or copy to a different printer.
    entries = profiles.setdefault(model, [])
    assert not any(e["mode"] == mode and e["resin"] == resin for e in entries), (model, mode, resin)
    entries.append(dict(mode=mode, resin=resin, parameters=fields, source=SOURCE+"#"+anchor))
for t in doc.xpath("//table"):
    heading = t.xpath("preceding::h2[1]")[0].get("id")
    if not heading.startswith("printing-settings-for-photon-"):
        continue
    model = heading.removeprefix("printing-settings-for-")
    mode = "Standard"
    for suffix, name in [("-standard-speed-setting","Standard"),("-high-speed-setting","Haute vitesse"),("-fast-printing-mode","Rapide")]:
        if model.endswith(suffix):
            model=model.removesuffix(suffix); mode=name; break
    model=model.replace("-", "_")
    assert not t.xpath(".//*[@colspan or @rowspan]"), heading
    rows=[[" ".join(x.text_content().split()) for x in row.xpath("./th|./td")] for row in t.xpath(".//tr")]
    assert rows[0][0]=="Resin Type" and all(len(r)==len(rows[0]) for r in rows), heading
    for i,resin in enumerate(rows[0][1:],1):
        assert resin
        add(model, mode, resin, {r[0]:r[i] or "—" for r in rows[1:]}, heading)

# Source chart explicitly labels layer height as mm but prints 30.000, 50.000 and
# 100.000. Preserve those values as published and mark the unit ambiguous rather
# than making a potentially dangerous conversion. All P1 entries are reference only.
# Each paired row gives the high-quality/normal exposure and bottom exposure time,
# then bottom layers, light-off and density (both modes).
p1_pairs = [
 ("ABS-Like Resin 2.0",1.4,2,25,1,2,1.2), ("ABS-Like Resin 3.0",1.4,2,25,1,2,1.2),
 ("ABS-Like Resin Pro 2",1.4,2,25,1,2,1.2), ("ABS-Like Resin V2",1.4,2,25,1,2,1.2),
 ("Bio Resin",1.5,1.8,25,1,2,1.2), ("DIY Color Mixing Resin",1.5,1.8,25,1,2,1.2),
 ("DLP Craftsman Resin",1.6,2.1,35,1,2,1.2), ("High Clear Resin",3.9,4.4,30,1,2,1.2),
 ("Plant-Based Resin 2.0",1.5,2,20,1,2,1.2), ("Standard Resin",1.5,2,20,1,2,1.2),
 ("Standard Resin +",1.5,2,20,1,2,1.2), ("Standard Resin V2",1.5,2,20,1,2,1.2),
 ("Texture Resin",1.5,2,25,1,2,1.2), ("Tough Resin 2.0",1.6,2.1,15,1,2,1.2),
 ("Tough Resin Ultra",1.6,2.1,20,1,2,1.2), ("Water-Wash Resin +",1.5,2,30,1,2,1.2),
 ("Water-Wash Resin 2.0",1.5,2,30,1,2,1.2)
]
p1max_pairs = [
 ("ABS-Like Resin 2.0",2.8,3,20,1,2,1.2), ("ABS-Like Resin 3.0",2.8,3,20,1,2,1.2),
 ("ABS-Like Resin Pro 2",2.8,3,20,1,2,1.2), ("ABS-Like Resin V2",2.8,3,20,1,2,1.2),
 ("Bio Resin",2.8,3,25,1,2,1.2), ("DIY Color Mixing Resin",2.5,2.8,25,1,2,1.2),
 ("DLP Craftsman Resin",2.8,3,40,2,4,1.2), ("High Clear Resin",4.2,4.5,25,1,2,1.2),
 ("Plant-Based Resin 2.0",2.8,3,25,1,4,1.2), ("Rigid 100 Resin",2.5,2.8,25,1,2,1.2),
 ("Standard Resin",2.5,2.8,25,1,2,1.2), ("Standard Resin +",2.5,2.8,25,1,2,1.2),
 ("Standard Resin V2",2.5,2.8,25,1,2,1.2), ("Texture Resin",2.8,3,30,1,2,1.2),
 ("Tough Resin 2.0",2.8,3,15,1,4,1.2), ("Tough Resin Ultra",2.8,3,14,1,4,1.2),
 ("Water-Wash Resin +",2.8,3,30,1,4,1.2), ("Water-Wash Resin 2.0",2.8,3,15,1,4,1.2)
]
def p1_row(model,mode,name,layer,exposure,bottom,layers,off,density):
    max_ = model.endswith("_max")
    fields={
        "Layer height (published, ambiguous unit)":f"{layer:.3f}",
        "Exposure Time":f"{exposure}s", "Bottom Exposure Time":f"{bottom}s",
        "Bottom Layer":str(layers),"Light-Off Time":f"{off}s","Density":f"{density} g/cm³",
        "Release film":"NFEP","Target temperature":"20°C" if max_ else "25°C",
        "Anti-Aliasing Level":"16","Z Lift Distance":"12mm" if max_ else "9mm",
        "Z Lift Speed":"6mm/s","Z Retract Speed":"6mm/s",
        "Bottom light-off delay":"150s" if max_ else "30s",
        "Wait before/after lift":"0s / 0s"
    }
    add(model,mode,name,fields,"printing-settings-for-"+model.replace("_","-"))
for model, pairs, standard, bjd, fast, ww in [
    ("photon_p1",p1_pairs,(1.6,2.5,2.8,20,1.2),(2.4,20,2,1.2),(1.1,1.5),(2.3,20,2,1.2)),
    ("photon_p1_max",p1max_pairs,(2.7,3.1,3.4,25,1.1),(3.3,25,4,1.15),(1.9,2),(3.2,25,4,1.09))
]:
    h,n,o,b,d=standard
    for mode,layer,ex in [("Haute qualité",30,h),("Haute qualité (Orange Red)",30,h),("Normal",50,n),("Normal (Orange Red)",50,o)]:
        p1_row(model,mode,"16K Standard Resin",layer,ex,b,1,2,d)
    for name,h,n,b,l,o,d in pairs:
        p1_row(model,"Haute qualité",name,30,h,b,l,o,d)
        p1_row(model,"Normal",name,50,n,b,l,o,d)
    ex,b,o,d=bjd
    p1_row(model,"Normal","BJD Wear-resistant Resin",50,ex,b,1,o,d)
    p1_row(model,"Normal","High Speed Resin 2.0",50,fast[0],15,1,2,1.2)
    p1_row(model,"Rapide","High Speed Resin 2.0",100,fast[1],15,1,2,1.2)
    ex,b,o,d=ww
    p1_row(model,"Normal","Water-Wash ABS-Like Resin 3.0",50,ex,b,1,o,d)

out={"schema":1,"source":SOURCE,"source_sha256":hashlib.sha256(src.read_bytes()).hexdigest(),
     "reference_only":True,"profiles":profiles}
dest.write_text(json.dumps(out,ensure_ascii=False,indent=2)+"\n",encoding="utf-8")
print("Références",sum(map(len,profiles.values())),"modèles",len(profiles),{k:len(v) for k,v in profiles.items()})
