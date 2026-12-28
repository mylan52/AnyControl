"""Read-only, bounded geometric preview of an OrcaSlicer G-code file.

No G-code is ever executed or forwarded. Unsupported path modes fail clearly.
"""
from array import array
import base64
import csv
import math
import os
import re
import stat
import sys
import threading
import time

MAX_FILE = 160 * 1024**2
MAX_LINE = 128 * 1024
MAX_LINES = 2_500_000
MAX_LAYERS = 10000
MAX_SEGMENTS = 220000
MAX_PATH_SEGMENTS = 5_000_000
MAX_COORD = 100_000.0
MAX_PARAMETER = 100_000_000.0
MAX_SECONDS = 35
LOCK = threading.BoundedSemaphore(1)
# Numeric codes shared with the UI.
TRAVEL, EXTRUSION, SUPPORT, PRIME, INFILL, WALL = range(6)
NUMBER = r"[+-]?(?:\d+(?:\.\d*)?|\.\d+)"
COMMAND = re.compile(r"^(?:N\d+\s+)?([GMT])\s*(\d+(?:\.\d+)?)(?=\s|[A-Z]|$)", re.I)
PARAM = re.compile(r"([A-Z])\s*(" + NUMBER + r")", re.I)
Z_COMMENT = re.compile(r"^(?:Z|Z_HEIGHT)\s*:\s*(" + NUMBER + r")$", re.I)
HEIGHT_COMMENT = re.compile(r"^(?:HEIGHT|LAYER_HEIGHT)\s*:\s*(" + NUMBER + r")$", re.I)
COLOR = re.compile(r"#[0-9A-Fa-f]{6}(?:[0-9A-Fa-f]{2})?\Z")


class PreviewError(ValueError):
    pass


def fail(message):
    raise PreviewError(message)


def finite(n):
    if not math.isfinite(n) or abs(n)>MAX_COORD:
        fail("Une coordonnée G-code dépasse les limites de l’aperçu.")
    return n


def feature(comment):
    value=comment.lower()
    if "support" in value: return SUPPORT
    if "prime tower" in value or "wipe tower" in value or "purge" in value: return PRIME
    if "infill" in value or "surface" in value or "bridge" in value: return INFILL
    if "wall" in value or "perimeter" in value: return WALL
    return EXTRUSION


def params(text):
    # Ignore whitespace, require actual coordinate words (no dynamic expressions).
    values={}
    offset=0
    for hit in PARAM.finditer(text):
        if text[offset:hit.start()].strip(): fail("Paramètre de déplacement G-code non pris en charge.")
        key=hit.group(1).upper()
        if key in values: fail("Paramètre de déplacement G-code dupliqué.")
        number=float(hit.group(2))
        if not math.isfinite(number) or abs(number)>MAX_PARAMETER:fail("Paramètre G-code hors limites.")
        values[key]=number
        offset=hit.end()
    if text[offset:].strip(): fail("Paramètre de déplacement G-code non pris en charge.")
    return values


def bounds():
    return [[math.inf]*3,[-math.inf]*3]


def include(b, *points):
    for p in points:
        for i,v in enumerate(p):
            b[0][i]=min(b[0][i],v)
            b[1][i]=max(b[1][i],v)


def is_bounds(b):
    return math.isfinite(b[0][0])


class Layer:
    def __init__(self):
        self.z=None
        self.height=None
        self.data=array("f")
        self.ids=array("I")
        self.seen=set()
        self.total=0
        self.categories=[0]*6

    def compact(self,stride):
        out=array("f")
        ids=array("I")
        for i,ident in enumerate(self.ids):
            if ident&1 or (ident>>1)%stride==0:
                out.extend(self.data[i*8:i*8+8])
                ids.append(ident)
        self.data,self.ids=out,ids


class Preview:
    def __init__(self):
        self.layers=[]
        self.total=self.shown=0
        self.stride=1
        self.print_bounds=bounds()
        self.all_bounds=bounds()
        self.categories=[0]*6
        self.tools=set()
        self.marker=None
        self.feature=EXTRUSION
        self.color_variants=set()
        self.filament_variants=set()
        self.tool_warning=False

    def new_layer(self,style):
        if self.marker is not None and style!=self.marker: return
        self.marker=style
        if len(self.layers)>=MAX_LAYERS: fail("Aperçu limité à 10 000 couches.")
        self.layers.append(Layer())
        self.feature=EXTRUSION

    def add(self,a,b,kind,tool):
        if not self.layers or all(abs(a[i]-b[i])<1e-8 for i in range(3)): return
        for v in (*a,*b): finite(v)
        self.total+=1
        if self.total>MAX_PATH_SEGMENTS: fail("Trop de déplacements G-code pour l’aperçu.")
        layer=self.layers[-1]
        layer.total+=1;layer.categories[kind]+=1;self.categories[kind]+=1
        include(self.all_bounds,a,b)
        if kind!=TRAVEL:
            include(self.print_bounds,a,b);self.tools.add(tool)
            if layer.z is None: layer.z=b[2]
        first=kind not in layer.seen
        layer.seen.add(kind)
        ident=(self.total<<1)|int(first)
        if first or self.total%self.stride==0:
            layer.data.extend((*a,*b,kind,tool));layer.ids.append(ident);self.shown+=1
        if self.shown>MAX_SEGMENTS:
            # Preserve the first path in each layer/category and deterministically
            # thin the rest. No invented chords or merged unrelated moves.
            previous=self.shown
            self.stride*=2
            for item in self.layers: item.compact(self.stride)
            self.shown=sum(len(item.ids) for item in self.layers)
            if self.shown>=previous: fail("Trop de catégories/couches pour la limite de segments.")

    def response(self):
        if not self.layers: fail("Le G-code ne contient pas de marqueurs de couches reconnus.")
        if not is_bounds(self.print_bounds): fail("Aucun trajet d’extrusion confirmé dans les couches du G-code.")
        data=array("f");layers=[]
        for i,layer in enumerate(self.layers):
            start=len(data)//8;count=len(layer.ids)
            data.extend(layer.data)
            layers.append({"number":i+1,"z":layer.z,"height":layer.height,"start":start,"count":count,
                           "total":layer.total,"categories":layer.categories})
        if sys.byteorder!="little": data.byteswap()
        colors=[]
        if len(self.color_variants)==1 and len(self.filament_variants)==1 and not self.tool_warning:
            candidate=next(iter(self.color_variants))
            if len(candidate)==len(next(iter(self.filament_variants))) and self.tools and min(self.tools)>=0 and max(self.tools)<len(candidate):
                colors=list(candidate)
        notes=["Trajets du G-code uniquement ; les macros et les mouvements de démarrage avant la première couche ne sont pas simulés. Les supports sont identifiés par les commentaires de type ; les arcs XY sont approchés par de petits segments.",
               "Cet aperçu ne valide ni la compatibilité physique ni la sécurité d’une impression."]
        if self.shown<self.total: notes.append("Aperçu échantillonné : certains segments ne sont pas représentés. Toutes les couches détectées sont conservées.")
        if not colors and len(self.tools)>1: notes.append("Couleurs d’outil non confirmées : affichage par type de trajet uniquement.")
        return {"encoding":"float32-le-base64-8","segments":self.shown,"total_segments":self.total,
                "sampled":self.shown<self.total,"bounds":self.print_bounds,"travel_bounds":self.all_bounds,
                "layers":layers,"categories":self.categories,"tool_colors":colors,"tools":sorted(v for v in self.tools if v>=0),
                "paths":base64.b64encode(data.tobytes()).decode("ascii"),"notes":notes}


class Motion:
    def __init__(self,viewer):
        self.viewer=viewer
        self.world=[None]*3
        self.offset=[0.0]*3
        self.relative=False
        self.e_relative=None
        self.scale=1.0
        self.tool=0
        self.e={}
        self.debt={}
        self.plane=17
        self.arc_absolute=False
        self.ended=False

    def comment(self,text):
        u=text.upper()
        if u.startswith("FILAMENT_COLOUR ="):
            try:
                fields=tuple(x.upper() for x in next(csv.reader([text.split("=",1)[1].strip()],delimiter=";",quotechar='"',strict=True)))
                if 1<=len(fields)<=19 and all(COLOR.fullmatch(x) for x in fields):
                    self.viewer.color_variants.add(fields)
                else: self.viewer.tool_warning=True
            except (csv.Error,StopIteration): self.viewer.tool_warning=True
        if u.startswith("FILAMENT_SETTINGS_ID ="):
            try:
                fields=tuple(next(csv.reader([text.split("=",1)[1].strip()],delimiter=";",quotechar='"',strict=True)))
                if 1<=len(fields)<=19 and all(fields): self.viewer.filament_variants.add(fields)
                else:self.viewer.tool_warning=True
            except (csv.Error,StopIteration):self.viewer.tool_warning=True
        if self.ended:return
        if u in ("LAYER_CHANGE","CHANGE_LAYER"):
            self.viewer.new_layer(u);return
        if re.fullmatch(r"LAYER:\s*\d+",u):
            self.viewer.new_layer("LAYER");return
        if u in ("EXECUTABLE_BLOCK_END","END_GCODE","MACHINE_END_GCODE"):
            self.ended=True;return
        if not self.viewer.layers:return
        m=Z_COMMENT.fullmatch(text)
        if m:
            self.viewer.layers[-1].z=finite(float(m.group(1))*self.scale);return
        m=HEIGHT_COMMENT.fullmatch(text)
        if m:
            # Orca can repeat HEIGHT for path-specific extrusion widths; retain
            # the first layer height declaration, not a later feature override.
            height=finite(float(m.group(1))*self.scale)
            if self.viewer.layers[-1].height is None:self.viewer.layers[-1].height=height
            return
        if u.startswith(("TYPE:","FEATURE:")):
            self.viewer.feature=feature(text.split(":",1)[1])

    def command(self,line):
        if self.ended:return
        line=line.split("*",1)[0].strip()
        match=COMMAND.match(line)
        if not match:
            if re.match(r"^T\s*-",line,re.I):self.tool=-1;self.viewer.tool_warning=True;return
            # Vendor macros are not executed. Explicit Klipper offset/motion
            # transforms within the model make path coordinates ambiguous.
            if self.viewer.layers and line.upper().startswith(("SET_GCODE_OFFSET", "SET_KINEMATIC_POSITION", "GCODE_OFFSET", "SKEW_PROFILE LOAD")):
                fail("Transformation de coordonnées G-code non prise en charge.")
            if line.upper().startswith("ACTIVATE_EXTRUDER"):
                self.tool=-1;self.viewer.tool_warning=True
            return
        letter,num=match.groups();letter=letter.upper()
        code=float(num)
        if not math.isfinite(code):fail("Commande G-code invalide.")
        text=line[match.end():]
        if letter=="T":
            if code.is_integer() and 0<=code<19:self.tool=int(code)
            else:self.tool=-1;self.viewer.tool_warning=True
            return
        if letter=="M":
            if code==82:self.e_relative=False
            elif code==83:self.e_relative=True
            return
        if code==90:self.relative=False;return
        if code==91:self.relative=True;return
        if code==90.1:self.arc_absolute=True;return
        if code==91.1:self.arc_absolute=False;return
        if code==20:self.scale=25.4;return
        if code==21:self.scale=1.0;return
        if code in (17,18,19):self.plane=int(code);return
        if code==28:
            axes=[k for k in "XYZ" if k in text.upper()]
            for i,k in enumerate("XYZ"):
                if not axes or k in axes:self.world[i]=None;self.offset[i]=0
            return
        if code in (5,5.1,5.2,6,53,54,55,56,57,58,59,68,69) and self.viewer.layers:
            fail("Système de coordonnées G-code non pris en charge.")
        if code==92:
            values=params(text)
            for i,k in enumerate("XYZ"):
                if k in values:
                    logical=values[k]*self.scale
                    if self.world[i] is None:self.world[i]=logical
                    self.offset[i]=self.world[i]-logical
            if "E" in values:self.e[self.tool]=values["E"]*self.scale
            return
        if code not in (0,1,2,3):return
        values=params(text)
        if self.viewer.layers and any(k in values for k in ("A","B","C","U","V","W")):
            fail("Axe de déplacement non pris en charge.")
        a=tuple(self.world);b=list(a)
        for i,k in enumerate("XYZ"):
            if k in values:
                delta=values[k]*self.scale
                b[i]=(None if a[i] is None else a[i]+delta) if self.relative else self.offset[i]+delta
                if b[i] is not None:finite(b[i])
        if "E" in values:
            e=values["E"]*self.scale
            rel=self.relative if self.e_relative is None else self.e_relative
            old=self.e.get(self.tool,0.0)
            delta=e if rel else e-old
            # Preserve the logical E position across M82/M83 mode changes.
            logical_e=old+delta if rel else e
            if not math.isfinite(logical_e) or abs(logical_e)>MAX_PARAMETER*100:fail("Coordonnée d’extrusion hors limites.")
            self.e[self.tool]=logical_e
        else:delta=0
        # Track unretraction: E-only moves contribute no path; a partially
        # unretracted XY movement contributes only its deposited portion.
        debt=self.debt.get(self.tool,0.0)
        if delta<0:self.debt[self.tool]=min(MAX_COORD,debt-delta)
        elif delta>0:self.debt[self.tool]=max(0.0,debt-delta)
        split=min(1.,debt/delta) if delta>0 else 1.
        self.world=b
        if not self.viewer.layers or any(v is None for v in (*a,*b)):
            return
        b=tuple(b)
        if code in (2,3):
            if self.plane!=17 or values.get("K",0)!=0:fail("Arc G2/G3 hors plan XY non pris en charge.")
            chain=arc_points(a,b,values,self.scale,code==2,self.arc_absolute,self.offset)
        else:
            chain=[(1.0,b)]
        start=a;prior=0.0
        for fraction,end in chain:
            if split>prior and split<fraction:
                ratio=(split-prior)/(fraction-prior)
                mid=tuple(start[i]+ratio*(end[i]-start[i]) for i in range(3))
                self.viewer.add(start,mid,TRAVEL,self.tool)
                self.viewer.add(mid,end,self.viewer.feature,self.tool)
            else:self.viewer.add(start,end,self.viewer.feature if split<=prior else TRAVEL,self.tool)
            start=end;prior=fraction


def arc_points(a,b,values,scale,clockwise,absolute,offset):
    x,y,z=a;bx,by,bz=b
    if "R" in values and ("I" in values or "J" in values):fail("Arc G-code ambigu.")
    if "R" in values:
        r=values["R"]*scale;rad=abs(r);dist=math.hypot(bx-x,by-y)
        if dist<1e-8 or rad<dist/2-1e-5:fail("Rayon d’arc G-code invalide.")
        perp=math.sqrt(max(0.,rad**2-(dist/2)**2))
        direction=(-1 if clockwise else 1)*(-1 if r<0 else 1)
        cx=(x+bx)/2-direction*(by-y)/dist*perp;cy=(y+by)/2+direction*(bx-x)/dist*perp
    elif "I" in values or "J" in values:
        cx=(values["I"]*scale+offset[0] if "I" in values else x) if absolute else x+values.get("I",0)*scale
        cy=(values["J"]*scale+offset[1] if "J" in values else y) if absolute else y+values.get("J",0)*scale
        rad=math.hypot(x-cx,y-cy)
    else:fail("Centre d’arc G-code manquant.")
    if not math.isfinite(rad) or rad<1e-8 or abs(math.hypot(bx-cx,by-cy)-rad)>max(.05,rad*.001):
        fail("Arc G-code géométriquement invalide.")
    begin=math.atan2(y-cy,x-cx);end=math.atan2(by-cy,bx-cx)
    angle=(begin-end)%(2*math.pi) if clockwise else (end-begin)%(2*math.pi)
    if angle<1e-8:
        if math.hypot(bx-x,by-y)>1e-5:fail("Arc G-code ambigu.")
        angle=2*math.pi
    # Chord approximation is bounded to 0.05 mm sagitta, at most 10° step.
    step=min(math.pi/18,2*math.acos(max(-1.,1-.05/rad)))
    n=max(1,math.ceil(angle/max(step,1e-9)))
    if n>4096:fail("Arc G-code trop complexe pour l’aperçu.")
    sign=-1 if clockwise else 1
    return ((i/n,b if i==n else (cx+rad*math.cos(begin+sign*angle*i/n),cy+rad*math.sin(begin+sign*angle*i/n),z+(bz-z)*i/n)) for i in range(1,n+1))


def parse(stream):
    info=os.fstat(stream.fileno())
    if not stat.S_ISREG(info.st_mode) or not 0<info.st_size<=MAX_FILE:
        fail("Aperçu limité aux G-code de 160 Mio ou moins ; le téléchargement reste disponible.")
    if not LOCK.acquire(blocking=False):fail("Un autre aperçu est en cours ; réessayez dans quelques secondes.")
    start=time.monotonic()
    try:
        viewer=Preview();motion=Motion(viewer)
        count=0;consumed=0
        while raw:=stream.readline(MAX_LINE+1):
            count+=1;consumed+=len(raw)
            if len(raw)>MAX_LINE or b"\x00" in raw:fail("Ligne G-code trop longue ou invalide.")
            if count>MAX_LINES or consumed>MAX_FILE:fail("G-code trop volumineux pour l’aperçu.")
            if count%2048==0 and time.monotonic()-start>MAX_SECONDS:fail("Aperçu interrompu : durée de traitement maximale dépassée.")
            try:line=raw.decode("utf-8").strip()
            except UnicodeDecodeError:fail("G-code texte non UTF-8.")
            data,sep,comment=line.partition(";")
            if data.strip():motion.command(data.strip())
            if sep:motion.comment(comment.strip())
        end=os.fstat(stream.fileno())
        if consumed!=info.st_size or end.st_size!=info.st_size or end.st_mtime_ns!=info.st_mtime_ns:
            fail("Le G-code a changé pendant la lecture. Réessayez.")
        return viewer.response()
    finally:LOCK.release()
