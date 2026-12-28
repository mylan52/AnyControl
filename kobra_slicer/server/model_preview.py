"""Bounded read-only STL/3MF geometry preview. Never modifies the uploaded model."""
import base64
import collections
import math
import os
import re
import stat
import struct
import threading
import zipfile
import xml.etree.ElementTree as ET
from array import array
from pathlib import PurePosixPath
from urllib.parse import unquote
import sys

MAX_FILE = 48 * 1024**2
MAX_XML = 24 * 1024**2
MAX_ENTRIES = 2048
MAX_TRIANGLES = 150_000
MAX_VERTICES = 450_000
MAX_INSTANCES = 2000
MAX_DEPTH = 32
MAX_COORD = 1_000_000
LOCK = threading.BoundedSemaphore(1)
CORE = "{http://schemas.microsoft.com/3dmanufacturing/core/2015/02}"
PROD = "{http://schemas.microsoft.com/3dmanufacturing/production/2015/06}"
IDENTITY = (1,0,0,0,1,0,0,0,1,0,0,0)
UNITS = {"micron":.001, "millimeter":1, "centimeter":10, "inch":25.4, "foot":304.8,"meter":1000}


class PreviewError(ValueError):
    pass


def fail(message):
    raise PreviewError(message)


def numbers(value, count):
    try:
        values = tuple(map(float, value.split()))
    except (ValueError, AttributeError, OverflowError):
        fail("Coordonnées ou transformation invalides.")
    if len(values) != count or any(not math.isfinite(x) or abs(x) > MAX_COORD for x in values):
        fail("Coordonnées ou transformation hors limites.")
    return values


def apply(point, m):
    x,y,z = point
    out = (x*m[0]+y*m[3]+z*m[6]+m[9],x*m[1]+y*m[4]+z*m[7]+m[10],x*m[2]+y*m[5]+z*m[8]+m[11])
    if any(not math.isfinite(v) or abs(v) > MAX_COORD for v in out):
        fail("Géométrie transformée hors limites.")
    return out


def compose(child, parent):
    # 3MF uses row vectors: point * child * parent.
    linear = tuple(sum(child[row*3+k]*parent[k*3+col] for k in range(3)) for row in range(3) for col in range(3))
    return linear + apply(child[9:12], parent)


class Geometry:
    def __init__(self):
        self.data = array("f")
        self.pieces = []
        self.count = 0

    def add(self, triangles, plate, scale=1, transform=IDENTITY):
        if len(self.pieces) >= MAX_INSTANCES:
            fail("Trop de pièces pour l’aperçu.")
        start = self.count
        lo, hi = [math.inf]*3, [-math.inf]*3
        for triangle in triangles:
            self.count += 1
            if self.count > MAX_TRIANGLES:
                fail("Aperçu limité à 150 000 triangles ; le modèle original reste disponible au tranchage.")
            for point in triangle:
                out = tuple(v*scale for v in apply(point, transform))
                if any(not math.isfinite(v) or abs(v)>MAX_COORD for v in out):
                    fail("Coordonnée hors limites.")
                self.data.extend(out)
                for k,v in enumerate(out):
                    lo[k] = min(lo[k],v)
                    hi[k] = max(hi[k],v)
        if self.count == start:
            fail("Pièce sans triangles.")
        self.pieces.append({"start":start,"count":self.count-start,"plate":plate,"bounds":[lo,hi]})

    def response(self, plates, notes):
        if not self.pieces:
            fail("Aucune géométrie à afficher.")
        if sys.byteorder != "little":
            self.data.byteswap()
        return {"encoding":"float32-le-base64","triangles":self.count,"pieces":self.pieces,
                "plates":plates,"notes":notes,"positions":base64.b64encode(self.data.tobytes()).decode("ascii")}


def stl(file, size):
    geometry = Geometry()
    head = file.read(84)
    file.seek(0)
    count = struct.unpack_from("<I",head,80)[0] if len(head)==84 else -1
    if count >= 0 and size == 84 + 50*count:
        if not 0 < count <= MAX_TRIANGLES:
            fail("Nombre de triangles STL hors limites.")
        file.seek(84)
        def triangles():
            for _ in range(count):
                data = file.read(50)
                if len(data)!=50: fail("STL binaire incomplet.")
                values = struct.unpack("<12fH",data)[3:12]
                yield (values[:3],values[3:6],values[6:9])
        geometry.add(triangles(),1)
    else:
        def triangles():
            # Parse complete facet syntax; don't silently accept partial/malformed ASCII.
            stage, vertices, solids, closed = "solid", [], 0, False
            while raw := file.readline(4097):
                if len(raw)>4096: fail("Ligne STL ASCII hors limites.")
                try: line=raw.decode("ascii").strip()
                except UnicodeDecodeError: fail("STL non reconnu ou binaire tronqué.")
                if not line: continue
                words=line.split()
                if stage=="solid" and words[0]=="solid":
                    stage="facet"; solids+=1; closed=False
                elif stage=="facet" and words[0]=="endsolid":
                    stage="solid"; closed=True
                elif stage=="facet" and words[:2]==["facet","normal"]:
                    numbers(" ".join(words[2:]),3); stage="loop"
                elif stage=="loop" and words==["outer","loop"]:
                    vertices=[]; stage="vertices"
                elif stage=="vertices" and words[0]=="vertex" and len(vertices)<3:
                    vertices.append(numbers(" ".join(words[1:]),3))
                elif stage=="vertices" and words==["endloop"] and len(vertices)==3:
                    stage="endfacet"
                elif stage=="endfacet" and words==["endfacet"]:
                    yield tuple(vertices); stage="facet"
                else: fail("Syntaxe STL ASCII invalide.")
            if not solids or stage!="solid" or not closed: fail("STL ASCII incomplet.")
        geometry.add(triangles(),1)
    return geometry.response([1],["STL : une géométrie (le nombre de coques indépendantes n’est pas calculé)."])


def safe_path(name):
    if (not name or len(name)>1024 or "\\" in name or "\x00" in name or name.startswith("/") or
            any(x in (".","..","") for x in name.rstrip("/").split("/"))):
        fail("Chemin interne 3MF invalide.")
    return name.rstrip("/")


class Package:
    def __init__(self,z):
        self.z=z; self.files={}; self.used=0
        if len(z.infolist())>MAX_ENTRIES: fail("Trop de fichiers internes 3MF.")
        for info in z.infolist():
            name=safe_path(info.filename)
            if name in self.files: fail("Fichier interne 3MF dupliqué.")
            if info.flag_bits & 1 or stat.S_ISLNK(info.external_attr>>16):
                fail("Fichier interne 3MF chiffré ou lien interdit.")
            self.files[name]=info
        # Reject zip bombs even if their payload is not rendered.
        if sum(x.file_size for x in self.files.values()) > 120*1024**2:
            fail("Archive 3MF décompressée trop volumineuse.")

    def xml(self,name):
        info=self.files.get(name)
        if not info or info.is_dir(): fail("Document XML interne 3MF manquant.")
        if info.file_size>MAX_XML or self.used+info.file_size>MAX_XML:
            fail("XML 3MF trop volumineux.")
        self.used+=info.file_size
        with self.z.open(info) as f:
            data=f.read(info.file_size+1)
        if len(data)!=info.file_size: fail("Document 3MF incomplet.")
        try: text=data.decode("utf-8-sig")
        except UnicodeDecodeError: fail("XML 3MF non UTF-8.")
        if re.search(r"<!\s*(DOCTYPE|ENTITY)",text,re.I) or "\x00" in text:
            fail("Déclaration XML interdite.")
        # Limit element count and nesting during parse, rather than only after allocation.
        try:
            parser=ET.XMLPullParser(events=("start","end"))
            root=None; depth=0; count=0
            for offset in range(0,len(text),32768):
                parser.feed(text[offset:offset+32768])
                for event,node in parser.read_events():
                    if event=="start":
                        if root is None: root=node
                        count+=1; depth+=1
                        if count>650000 or depth>64: fail("Structure XML 3MF trop complexe.")
                    else: depth-=1
            parser.close()
            if root is None: fail("XML 3MF vide.")
            return root
        except ET.ParseError: fail("XML 3MF invalide.")

    def target(self,path,current=None):
        path=unquote(path)
        # OPC production-extension targets may be absolute package paths.
        if ":" in path or "?" in path or "#" in path: fail("Référence 3MF externe interdite.")
        if path.startswith("/"): return safe_path(path[1:])
        if current:
            return safe_path(str(PurePosixPath(current).parent / path))
        return safe_path(path)


def plate_map(pkg, items):
    name="Metadata/model_settings.config"
    if name not in pkg.files:
        return None, []
    config=pkg.xml(name)
    notes=[]
    if any(p.get("subtype","normal_part")!="normal_part" for p in config.iter("part")):
        notes.append("Les volumes négatifs/modificateurs sont affichés comme géométrie brute ; le résultat imprimé peut différer.")
    plates=config.findall("plate")
    if not plates: return None,notes
    mapping={}
    try:
        # Metadata keys only identify build IDs in the principal document.
        if any(item.get(PROD+"path") for item in items): raise ValueError()
        seen_numbers=set()
        for plate in plates:
            metadata={m.get("key"):m.get("value") for m in plate.findall("metadata")}
            number=int(metadata["plater_id"])
            if not 1<=number<=99 or number in seen_numbers: raise ValueError()
            seen_numbers.add(number)
            for inst in plate.findall("model_instance"):
                fields={m.get("key"):m.get("value") for m in inst.findall("metadata")}
                key=(fields["object_id"],int(fields["instance_id"]))
                if key in mapping: raise ValueError()
                mapping[key]=number
        occurrences=collections.Counter(); assignments=[]
        for item in items:
            key=item.get("objectid"); index=occurrences[key]; occurrences[key]+=1
            assignments.append(mapping.pop((key,index)))
        if mapping: raise ValueError()
    except (KeyError,ValueError,TypeError):
        notes.append("Répartition des plateaux non confirmée ; l’ensemble du projet est affiché sans sélection.")
        return None,notes
    return assignments,notes


def check_zip_directory(file):
    # Bound central-directory allocation before ZipFile eagerly reads all entries.
    # Multi-disk and ZIP64 are unnecessary for the 48 Mio preview limit.
    file.seek(0,os.SEEK_END)
    size=file.tell()
    file.seek(max(0,size-65557))
    tail=file.read(65557)
    marker=tail.rfind(b"PK\x05\x06")
    if marker<0 or len(tail)-marker<22: fail("Archive 3MF sans répertoire ZIP valide.")
    _,disk,cd_disk,on_disk,count,cd_size,offset,comment=struct.unpack_from("<4s4H2IH",tail,marker)
    if (disk or cd_disk or on_disk!=count or count>MAX_ENTRIES or count==65535 or
            cd_size>2*1024**2 or offset+cd_size>size or marker+22+comment!=len(tail)):
        fail("Répertoire ZIP 3MF hors limites.")
    file.seek(0)


def three_mf(file):
    geometry=Geometry()
    check_zip_directory(file)
    try:
        with zipfile.ZipFile(file) as z:
            pkg=Package(z)
            root_name="3D/3dmodel.model"
            if "_rels/.rels" in pkg.files:
                rel=pkg.xml("_rels/.rels")
                matches=[x for x in rel if x.get("Type","").endswith("/3dmodel")]
                if len(matches)!=1 or matches[0].get("TargetMode","Internal")!="Internal":
                    fail("Relation principale 3MF absente ou externe.")
                root_name=pkg.target(matches[0].get("Target",""))
            cache={}; meshes={}; vertex_total=0; face_total=0
            def load(name):
                if name in cache: return cache[name]
                model=pkg.xml(name)
                if model.tag!=CORE+"model": fail("Format XML 3MF non pris en charge.")
                unit=UNITS.get(model.get("unit","millimeter"))
                if not unit: fail("Unité 3MF inconnue.")
                objects={}
                resources=model.find(CORE+"resources")
                if resources is None: fail("Ressources 3MF manquantes.")
                for obj in resources.findall(CORE+"object"):
                    id=obj.get("id","")
                    if not re.fullmatch(r"[1-9][0-9]{0,15}",id) or id in objects:
                        fail("Identifiant objet 3MF invalide ou dupliqué.")
                    objects[id]=obj
                    if len(objects)>MAX_INSTANCES: fail("Trop de ressources 3MF.")
                cache[name]=(model,unit,objects)
                return cache[name]
            root,scale,_=load(root_name)
            build=root.find(CORE+"build")
            if build is None: fail("Assemblage 3MF manquant.")
            items=build.findall(CORE+"item")
            if not items or len(items)>MAX_INSTANCES: fail("Assemblage 3MF absent ou trop complexe.")
            assignments,notes=plate_map(pkg,items)
            if assignments is None:
                if not any("plateaux" in note for note in notes):
                    notes.append("Le format ne confirme pas les plateaux ; géométrie complète affichée.")
            if any(item.get("printable")=="0" for item in items):
                notes.append("Le projet comprend des objets marqués non imprimables, également affichés.")
            notes.append("Aperçu de la géométrie originale, sans peinture, supports, booléens ni simulation du tranchage.")
            def walk(name,id,matrix,plate,stack):
                nonlocal vertex_total,face_total
                key=(name,id)
                if key in stack or len(stack)>=MAX_DEPTH: fail("Cycle ou profondeur excessive d’assemblage 3MF.")
                _,unit,objects=load(name)
                if unit!=scale: fail("Unités différentes entre documents 3MF.")
                obj=objects.get(id)
                if obj is None: fail("Référence objet 3MF manquante.")
                mesh=obj.find(CORE+"mesh"); comps=obj.find(CORE+"components")
                if (mesh is None)==(comps is None): fail("Objet 3MF ambigu ou non pris en charge.")
                if mesh is not None:
                    if key not in meshes:
                        verts=mesh.find(CORE+"vertices"); tris=mesh.find(CORE+"triangles")
                        if verts is None or tris is None: fail("Maillage 3MF incomplet.")
                        vertices=[]; faces=[]
                        for v in verts.findall(CORE+"vertex"):
                            vertex_total+=1
                            if vertex_total>MAX_VERTICES: fail("Trop de sommets 3MF.")
                            vertices.append(numbers(" ".join(v.get(a,"") for a in "xyz"),3))
                        for t in tris.findall(CORE+"triangle"):
                            face_total+=1
                            if face_total>MAX_TRIANGLES: fail("Trop de triangles 3MF.")
                            try: face=tuple(int(t.get(a,"")) for a in ("v1","v2","v3"))
                            except ValueError: fail("Indice de triangle 3MF invalide.")
                            if any(i<0 or i>=len(vertices) for i in face): fail("Indice de triangle 3MF hors limites.")
                            faces.append(face)
                        meshes[key]=(vertices,faces)
                    vertices,faces=meshes[key]
                    geometry.add((tuple(vertices[i] for i in face) for face in faces),plate,scale,matrix)
                else:
                    children=comps.findall(CORE+"component")
                    if not children: fail("Assemblage 3MF vide.")
                    for child in children:
                        target=pkg.target(child.get(PROD+"path"),name) if child.get(PROD+"path") else name
                        transform=numbers(child.get("transform"),12) if child.get("transform") is not None else IDENTITY
                        walk(target,child.get("objectid"),compose(transform,matrix),plate,stack+(key,))
            for index,item in enumerate(items):
                target=pkg.target(item.get(PROD+"path"),root_name) if item.get(PROD+"path") else root_name
                transform=numbers(item.get("transform"),12) if item.get("transform") is not None else IDENTITY
                walk(target,item.get("objectid"),transform,assignments[index] if assignments is not None else None,())
            return geometry.response(sorted(set(assignments)) if assignments is not None else [],notes)
    except (zipfile.BadZipFile,RuntimeError,NotImplementedError,OverflowError, OSError):
        fail("Archive 3MF illisible ou non prise en charge.")


def preview(folder):
    if not LOCK.acquire(blocking=False):
        fail("Un autre aperçu est en cours ; réessayez dans quelques secondes.")
    fd=None
    try:
        fd=os.open(folder,os.O_RDONLY|os.O_DIRECTORY|os.O_NOFOLLOW)
        models=[n for n in os.listdir(fd) if n.lower().endswith((".stl",".3mf"))]
        if len(models)!=1: fail("Modèle absent ou ambigu.")
        sf=os.open(models[0],os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK,dir_fd=fd)
        with os.fdopen(sf,"rb") as file:
            st=os.fstat(file.fileno())
            if not stat.S_ISREG(st.st_mode) or not 0<st.st_size<=MAX_FILE:
                fail("Aperçu limité aux modèles de 48 Mio ou moins ; le tranchage reste disponible.")
            return stl(file,st.st_size) if models[0].lower().endswith(".stl") else three_mf(file)
    except OSError:
        fail("Impossible de lire le modèle original.")
    finally:
        if fd is not None: os.close(fd)
        LOCK.release()
