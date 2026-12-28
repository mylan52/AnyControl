"""Inspect bounded Orca 3MF project metadata without modifying or extracting files."""
import json
import os
import re
import stat
import threading
import unicodedata
import zipfile
import xml.etree.ElementTree as ET
from pathlib import Path
from model_preview import check_zip_directory, safe_path, PreviewError

MAX_SLOTS = 19
MAX_METADATA = 2 * 1024**2
MAX_XML_SCAN = 256 * 1024**2
INSPECTION_LOCK = threading.BoundedSemaphore(2)
COLOR = re.compile(r"#[a-fA-F0-9]{6}(?:[a-fA-F0-9]{2})?\Z")


class ProjectError(ValueError):
    pass


def fail(message):
    raise ProjectError(message)


def metadata(z, info):
    if info.file_size > MAX_METADATA:
        fail("Métadonnées 3MF trop volumineuses.")
    with z.open(info) as file:
        data = file.read(MAX_METADATA + 1)
    if len(data) != info.file_size:
        fail("Métadonnées 3MF incomplètes.")
    return data


def safe_profile_name(value):
    # Display text only, not a local path, command, credential or control code.
    value=unicodedata.normalize("NFC", value).strip()
    if not value or len(value)>120 or any(unicodedata.category(c).startswith("C") or c in "/\\<>" for c in value):
        return None
    return value


def inspect(path):
    if path.suffix.lower() == ".stl": return {"count": 1, "colors": [], "source_profiles":[None],"source_colors":[None]}
    if not INSPECTION_LOCK.acquire(timeout=3):
        fail("Vérification des filaments occupée ; réessayez dans quelques secondes.")
    try:
        return _inspect(path)
    finally:
        INSPECTION_LOCK.release()


def _inspect(path):
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    try:
        with os.fdopen(fd, "rb") as file:
            fd = None
            if not stat.S_ISREG(os.fstat(file.fileno()).st_mode): fail("Modèle 3MF invalide.")
            check_zip_directory(file)
            with zipfile.ZipFile(file) as z:
                entries = {}
                for item in z.infolist():
                    name = safe_path(item.filename)
                    if name in entries or item.flag_bits & 1 or stat.S_ISLNK(item.external_attr >> 16):
                        fail("Archive 3MF ambiguë ou non prise en charge.")
                    entries[name] = item
                config = entries.get("Metadata/project_settings.config")
                slots, colors, profiles, source_colors = 1, [], [None], [None]
                if config:
                    raw = metadata(z, config)
                    def no_duplicate(pairs):
                        result = {}
                        for k, v in pairs:
                            if k in result: fail("Métadonnées 3MF ambiguës.")
                            result[k] = v
                        return result
                    settings = json.loads(raw.decode("utf-8-sig"), object_pairs_hook=no_duplicate)
                    if not isinstance(settings, dict): fail("Métadonnées 3MF invalides.")
                    post=settings.get("post_process")
                    if post is not None and not (
                            isinstance(post,str) and not post.strip() or isinstance(post,list) and all(isinstance(v,str) and not v.strip() for v in post)):
                        fail("Le projet contient un script de post-traitement. Retirez-le dans OrcaSlicer avant le tranchage.")
                    ids = settings.get("filament_settings_id")
                    if ids is not None:
                        if not isinstance(ids, list) or not 1 <= len(ids) <= MAX_SLOTS or any(not isinstance(x,str) or not x or len(x)>256 for x in ids):
                            fail("Nombre ou identité des emplacements 3MF non confirmés (maximum 19).")
                        slots = len(ids)
                        profiles = [safe_profile_name(x) for x in ids]
                        source_colors = [None]*slots
                    for key in ("filament_colour","filament_ids","filament_type"):
                        value = settings.get(key)
                        if value is not None and (not isinstance(value,list) or len(value)!=slots):
                            fail("Les métadonnées des emplacements filament 3MF ne concordent pas.")
                    declared_colors=settings.get("filament_colour")
                    if isinstance(declared_colors,list) and len(declared_colors)==slots:
                        source_colors=[c.upper() if isinstance(c,str) and COLOR.fullmatch(c) else None for c in declared_colors]
                    if slots > 1:
                        colors = settings.get("filament_colour")
                        if not isinstance(colors,list) or len(colors)!=slots or any(not isinstance(c,str) or not COLOR.fullmatch(c) for c in colors):
                            fail("Couleurs de chaque emplacement 3MF non confirmées.")
                        colors = [c.upper() for c in colors]
                models = entries.get("Metadata/model_settings.config")
                if models:
                    raw = metadata(z, models).decode("utf-8-sig")
                    if re.search(r"<!\s*(DOCTYPE|ENTITY)", raw, re.I) or "\x00" in raw:
                        fail("Déclaration XML interdite.")
                    root = ET.fromstring(raw)
                    for item in root.iter("metadata"):
                        if item.get("key") == "extruder":
                            value = int(item.get("value", ""))
                            if not 0 <= value <= slots: fail("Indice filament 3MF hors des emplacements déclarés.")
                # Without a multi-slot declaration, painted color geometry may be
                # silently remapped by Orca. Scan only bounded .model entries,
                # never extract data or parse arbitrary embedded resources.
                if slots == 1:
                    geometries = [i for n,i in entries.items() if n.lower().endswith(".model")]
                    if sum(i.file_size for i in geometries) > MAX_XML_SCAN:
                        fail("Géométrie trop volumineuse pour confirmer les emplacements filament.")
                    detected_colors=set()
                    for item in geometries:
                        with z.open(item) as source:
                            tail=b""
                            while chunk:=source.read(64*1024):
                                data=tail+chunk
                                if b"\x00" in data:
                                    fail("XML 3MF non UTF-8 : emplacements non confirmés.")
                                if re.search(rb"\bpaint_color\s*=\s*[\"'][^\"']+",data):
                                    fail("Peinture multicolore sans emplacements filament 3MF confirmés.")
                                # Standard material/texture colours without confirmed
                                # Orca slot metadata must not be silently flattened.
                                for color in re.findall(rb"\b(?:displaycolor|color)\s*=\s*[\"'](#[0-9A-Fa-f]{6}(?:[0-9A-Fa-f]{2})?)[\"']",data,re.I):
                                    detected_colors.add(color.upper())
                                if len(detected_colors)>1 or re.search(rb"<(?:[A-Za-z_][\w.-]*:)?(?:texture2dgroup|texture2d|compositematerials|multiproperties)\b",data,re.I):
                                    fail("Couleurs ou textures 3MF sans emplacements filament confirmés. Ouvrez le projet dans OrcaSlicer pour définir les emplacements ou exporter un modèle monocouleur.")
                                tail=data[-96:]
                return {"count":slots,"colors":colors,"source_profiles":profiles,"source_colors":source_colors}
    except ProjectError:
        raise
    except (PreviewError, ValueError, UnicodeError, ET.ParseError, OSError, zipfile.BadZipFile, RuntimeError, NotImplementedError, RecursionError):
        fail("Métadonnées filament 3MF invalides ou illisibles.")
    finally:
        if fd is not None: os.close(fd)
