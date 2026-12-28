"""Inspect/preserve Orca 3MF print order; explicitly rewrite only targeted plate overrides."""
from contextlib import contextmanager
from dataclasses import dataclass
import copy
import json
import os
import re
import shutil
import stat
import tempfile
import zipfile
import xml.parsers.expat as expat

from model_preview import check_zip_directory, safe_path, PreviewError
from project_filaments import metadata, ProjectError

MODE_PROJECT="project"
MODE_LAYER="by layer"
MODE_OBJECT="by object"
DEFAULT_VALUES={"by default","default",""}
MODEL_CONFIG="Metadata/model_settings.config"
PROJECT_CONFIG="Metadata/project_settings.config"
MAX_EXPANDED=512*1024**2
MAX_SOURCE=512*1024**2
MIN_FREE=64*1024**2


class SequenceError(ValueError):
    pass


def fail(message):
    raise SequenceError(message)


@dataclass
class Plate:
    number:int
    sequence:str|None
    span:tuple[int,int]|None
    instances:int


@dataclass
class SequencePlan:
    global_sequence:str|None
    plates:list[Plate]
    model_config:bytes|None

    def info(self):
        return {"global":self.global_sequence,"plates":[{"plate":p.number,"sequence":p.sequence or self.global_sequence} for p in self.plates]}

    def targets(self,plate):
        selected=[p for p in self.plates if not plate or p.number==plate]
        if plate and self.plates and not selected:
            fail("Le plateau demandé n’est pas identifié dans les métadonnées 3MF.")
        return selected


def order(value,global_value=False):
    if value in (MODE_LAYER,MODE_OBJECT):return value
    if isinstance(value,str) and value in DEFAULT_VALUES:return None
    if value is None:return None
    fail("Ordre d’impression 3MF inconnu : impossible de le confirmer.")


def attribute_span(raw,offset,name):
    """Return the exact quoted attribute payload byte range in an XML start tag."""
    # Expat confirms syntax and decoded attribute values; this scanner only
    # obtains the byte span, never changes whitespace, quotes or another attribute.
    m=re.compile(rb"<[^\s/>]+").match(raw,offset)
    if not m:fail("Métadonnée 3MF non modifiable sans ambiguïté.")
    i=m.end()
    attr=re.compile(rb"\s+([^\s=/>]+)\s*=\s*([\"'])")
    while i<len(raw):
        token=attr.match(raw,i)
        if not token:break
        match_end=token.end()
        end=raw.find(token.group(2),match_end)
        if end<0:fail("Attribut XML 3MF incomplet.")
        if token.group(1)==name:return match_end,end
        i=end+1
    fail("Valeur d’ordre d’impression 3MF introuvable.")


def parse_plates(raw):
    try:raw.decode("utf-8-sig")
    except UnicodeError:fail("Métadonnées 3MF non UTF-8.")
    if b"\x00" in raw or re.search(rb"<!\s*(DOCTYPE|ENTITY)",raw,re.I):
        fail("Déclaration XML interdite dans les métadonnées 3MF.")
    parser=expat.ParserCreate("UTF-8")
    stack=[];plates=[];current=None;nodes=0
    def begin(tag,attrs):
        nonlocal current,nodes
        nodes+=1
        if nodes>100000 or len(stack)>=64:fail("Métadonnées 3MF trop complexes.")
        stack.append(tag)
        if len(stack)==1 and tag!="config":fail("Métadonnées 3MF non reconnues.")
        if stack==["config","plate"]:
            current={"number":None,"sequence":None,"span":None,"instances":0,"seen":set()}
        elif stack==["config","plate","model_instance"]:
            current["instances"]+=1
        elif stack==["config","plate","metadata"]:
            key=attrs.get("key")
            if key not in ("plater_id","print_sequence"):return
            if key in current["seen"]:fail("Identifiant ou ordre de plateau 3MF dupliqué.")
            current["seen"].add(key)
            value=attrs.get("value")
            if key=="plater_id":
                if not isinstance(value,str) or not re.fullmatch(r"[1-9][0-9]?",value):fail("Identifiant de plateau 3MF invalide.")
                current["number"]=int(value)
            else:
                current["sequence"]=order(value)
                if current["sequence"]==MODE_OBJECT:
                    current["span"]=attribute_span(raw,parser.CurrentByteIndex,b"value")
    def end(tag):
        nonlocal current
        if stack==["config","plate"]:
            if current["number"] is None:fail("Identifiant de plateau 3MF manquant.")
            if any(p.number==current["number"] for p in plates):fail("Identifiant de plateau 3MF dupliqué.")
            plates.append(Plate(current["number"],current["sequence"],current["span"],current["instances"]))
            current=None
        stack.pop()
    parser.StartElementHandler=begin;parser.EndElementHandler=end
    parser.StartDoctypeDeclHandler=lambda *_:fail("DOCTYPE interdit.")
    parser.ExternalEntityRefHandler=lambda *_:0
    try:parser.Parse(raw,True)
    except expat.ExpatError:fail("Métadonnées XML 3MF invalides.")
    return plates


def entries(archive):
    result={}
    for info in archive.infolist():
        name=safe_path(info.filename)
        if name in result or info.flag_bits&1 or stat.S_ISLNK(info.external_attr>>16):
            fail("Archive 3MF ambiguë ou non prise en charge.")
        result[name]=info
    return result


@contextmanager
def open_package(path):
    fd=None;file=None;archive=None
    try:
        try:
            fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK|os.O_CLOEXEC)
            file=os.fdopen(fd,"rb");fd=None
            info=os.fstat(file.fileno())
            if not stat.S_ISREG(info.st_mode) or info.st_size<=0:fail("Modèle 3MF invalide.")
            check_zip_directory(file)
            archive=zipfile.ZipFile(file)
            listing=entries(archive)
        except SequenceError:raise
        except (OSError,ValueError,UnicodeError,PreviewError,ProjectError,zipfile.BadZipFile,RuntimeError,NotImplementedError,RecursionError):
            fail("Impossible de confirmer ou préparer l’ordre d’impression 3MF.")
        # Do not wrap exceptions raised by the caller inside the context.
        yield archive,listing,info
    finally:
        if archive is not None:archive.close()
        if file is not None:file.close()
        if fd is not None:os.close(fd)


def inspect(path):
    if path.suffix.lower()==".stl":return SequencePlan(None,[],None)
    try:
        with open_package(path) as (z,files,_):
            global_sequence=None
            if PROJECT_CONFIG in files:
                settings=json.loads(metadata(z,files[PROJECT_CONFIG]).decode("utf-8-sig"))
                if not isinstance(settings,dict):fail("Métadonnées de projet 3MF invalides.")
                global_sequence=order(settings.get("print_sequence"),True)
            raw=metadata(z,files[MODEL_CONFIG]) if MODEL_CONFIG in files else None
            return SequencePlan(global_sequence,parse_plates(raw) if raw is not None else [],raw)
    except SequenceError:raise
    except (OSError,ValueError,UnicodeError,ProjectError,zipfile.BadZipFile,RuntimeError,NotImplementedError,RecursionError):
        fail("Métadonnées d’ordre d’impression 3MF invalides ou illisibles.")


@contextmanager
def prepare(source,plan,plate,mode,folder):
    """For an explicit layer override, modify only by-object values on targeted plates.

    Every other zip member's uncompressed bytes are streamed unchanged. The
    original is never rewritten. No extraction to arbitrary filesystem paths.
    """
    if mode!=MODE_LAYER or source.suffix.lower()!=".3mf":
        yield source,[]
        return
    targets=plan.targets(plate)
    changes=[p for p in targets if p.sequence==MODE_OBJECT]
    if not changes:
        yield source,[]
        return
    raw=plan.model_config
    if raw is None:fail("Métadonnées de plateau manquantes.")
    # Replace byte spans in descending order so that no subsequent offset moves.
    rewritten=raw
    for p in sorted(changes,key=lambda p:p.span[0] if p.span else -1,reverse=True):
        if p.span is None:fail("Ordre de plateau non modifiable.")
        a,b=p.span;rewritten=rewritten[:a]+b"by layer"+rewritten[b:]
    actual=parse_plates(rewritten)
    expected={p.number:(MODE_LAYER if p in changes else p.sequence,p.instances) for p in plan.plates}
    if {p.number:(p.sequence,p.instances) for p in actual}!=expected:
        fail("La modification de l’ordre des plateaux n’a pas pu être confirmée.")
    with tempfile.TemporaryDirectory(prefix=".slice-sequence-",dir=folder) as temp:
        from pathlib import Path
        target=Path(temp)/"model.3mf"
        try:
            with open_package(source) as (archive,files,info):
                if MODEL_CONFIG not in files or metadata(archive,files[MODEL_CONFIG])!=raw:
                    fail("Les métadonnées originales ont changé depuis leur vérification.")
                expanded=sum(item.file_size for item in files.values())
                if expanded>MAX_EXPANDED or info.st_size>MAX_SOURCE:
                    fail("Projet trop volumineux pour modifier temporairement l’ordre des plateaux.")
                if shutil.disk_usage(folder).free<info.st_size+MIN_FREE:
                    fail("Espace disque insuffisant pour préparer une copie temporaire du projet.")
                with zipfile.ZipFile(target,"w",allowZip64=False) as out:
                    out.comment=archive.comment
                    for item in archive.infolist():
                        new_info=copy.copy(item)
                        if item.filename==MODEL_CONFIG:
                            out.writestr(new_info,rewritten)
                        elif item.is_dir():
                            out.writestr(new_info,b"")
                        else:
                            with archive.open(item) as src,out.open(new_info,"w") as dst:
                                remaining=item.file_size
                                while remaining:
                                    chunk=src.read(min(1024*1024,remaining))
                                    if not chunk:fail("Membre 3MF tronqué.")
                                    dst.write(chunk);remaining-=len(chunk)
                                if src.read(1):fail("Membre 3MF hors taille déclarée.")
                if target.stat().st_size>MAX_SOURCE:fail("Copie temporaire 3MF hors limites.")
        except SequenceError:raise
        except (OSError,ValueError,ProjectError,zipfile.BadZipFile,RuntimeError,NotImplementedError):
            fail("Impossible de préparer la copie temporaire de l’ordre d’impression.")
        yield target,sorted(p.number for p in changes)


def gcode_confirms_layer(path):
    """Require one unambiguous exact Orca print_sequence comment."""
    try:
        with path.open("rb") as stream:
            head=stream.read(1024*1024)
            stream.seek(0,2);stream.seek(max(0,stream.tell()-2*1024*1024))
            tail=stream.read(2*1024*1024)
        values={m.group(1).strip() for m in re.finditer(rb"^; print_sequence = ([^\r\n]+)\r?$",head+b"\n"+tail,re.M)}
        return bool(values) and values<={b"by layer",b'"by layer"'}
    except OSError:return False


def collision_error(output_dir,log,returncode=None):
    """Classify confirmed Orca failures without reflecting filenames or log text."""
    result=output_dir/"result.json"
    code=None;reason=None;plate=None
    try:
        if not result.is_symlink() and result.is_file() and result.stat().st_size<=1024*1024:
            data=json.loads(result.read_text())
            if isinstance(data,dict):
                code=data.get("return_code");reason=data.get("error_string");plate=data.get("plate_index")
    except (OSError,ValueError):pass
    if type(plate) is not int or not 1<=plate<=99:plate=None
    if code==-63 or (code is None and returncode in (-63,193) and re.search(r"^run found error, return -63, exit\.\.\.$",log,re.M)):
        where=f" sur le plateau {plate}" if plate else ""
        return "sequential_collision",f"OrcaSlicer a bloqué une collision en impression par objet{where}. Choisissez l’ordre « Par couche » puis relancez le tranchage, ou espacez les pièces dans le projet. Les contrôles de collision restent actifs."
    if reason=="Object conflicts were detected. Please verify the slicing of all plates in Orca Slicer before uploading.":
        where=f" sur le plateau {plate}" if plate else ""
        return "layer_collision",f"OrcaSlicer a détecté un conflit entre les pièces{where}. Espacez ou repositionnez les pièces et relancez. Les contrôles de collision restent actifs."
    return None
