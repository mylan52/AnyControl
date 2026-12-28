"""Explicit, conservative Orca 3MF monochrome conversion on a temporary copy."""
from contextlib import contextmanager
import copy
import json
import re
import shutil
import stat
import tempfile
import zipfile
import xml.parsers.expat as expat
from pathlib import Path

import project_filaments
from project_sequence import (open_package, attribute_span, MODEL_CONFIG, PROJECT_CONFIG,
                              MAX_EXPANDED, MAX_SOURCE, MIN_FREE, SequenceError)

KEEP="keep"
MONO="monochrome"
MAX_MODEL_XML=32*1024**2
MAX_XML_TOTAL=96*1024**2
INDEX_KEYS={
    "extruder","wall_filament","wall_filament_id","outer_wall_filament_id","inner_wall_filament_id",
    "sparse_infill_filament_id","internal_solid_filament_id","top_surface_filament_id","bottom_surface_filament_id",
    "support_filament","support_interface_filament","support_material_extruder","support_material_interface_extruder",
    "perimeter_extruder","infill_extruder","solid_infill_extruder","wipe_tower_filament","master_extruder_id",
    "sparse_infill_filament","internal_solid_filament","top_surface_filament","bottom_surface_filament",
}
ORDER_KEYS={"first_layer_print_sequence","other_layers_print_sequence","other_layers_print_sequence_nums"}
MAP_KEYS={"filament_maps","limit_filament_maps","imex_head_filament_map"}
SLOT_EXTRA={
    "compatible_process_expression_group","filament_extruder_variant","filament_ids","filament_colour",
    "filament_is_mixed","filament_mixed_components","filament_mixed_gradient","filament_mixed_gradient_curve",
    "filament_mixed_gradient_per_part","filament_mixed_gradient_range","filament_mixed_sublayer_ratios",
    "filament_self_index",
}
GROUP_KEYS={"compatible_machine_expression_group","different_settings_to_system","inherits_group"}
VECTOR_MAPS={"filament_map":["1"],"filament_map_2":["1"],"filament_nozzle_map":["1"],"filament_volume_map":["0"],
             "flush_volumes_matrix":["0"],"flush_volumes_vector":["0","0"]}
# These are ordinary printer/process fields whose arrays may coincidentally have
# the same length as the slot count. Never reduce these by an assumed length.
NOT_SLOT_KEYS={"compatible_printers","compatible_prints","default_filament_profile","printable_area",
               "bed_exclude_area","extruder_offset","nozzle_diameter","machine_max_speed_x","machine_max_speed_y",
               "machine_max_speed_z","machine_max_speed_e","machine_max_acceleration_x","machine_max_acceleration_y",
               "machine_max_acceleration_z","machine_max_acceleration_e","machine_max_jerk_x","machine_max_jerk_y",
               "machine_max_jerk_z","machine_max_jerk_e","first_layer_print_sequence","other_layers_print_sequence",
               "other_layers_print_sequence_nums","nozzle_type","nozzle_volume_type","extruder_type",
               "machine_max_acceleration_extruding","machine_max_acceleration_retracting","machine_max_acceleration_travel",
               "start_end_points","small_area_infill_flow_compensation_model","wiping_volumes_extruders"}


class ColorError(ValueError):
    pass


def fail(message):
    raise ColorError(message)


def remap_index(value,slots):
    if not isinstance(value,(int,str)) or isinstance(value,bool) or not re.fullmatch(r"[0-9]+",str(value)):
        fail("Indice de filament non reconnu dans le projet.")
    n=int(value)
    if n>slots:fail("Indice de filament hors des emplacements déclarés.")
    return type(value)(1 if n else 0)


def custom_tool_gcode(value):
    """Only detect executable tool/pause/color commands, never comments."""
    texts=value if isinstance(value,list) else [value]
    for script in texts:
        if not isinstance(script,str):continue
        for line in script.splitlines():
            text=line.split(";",1)[0].strip()
            if re.search(r"(?i)(?:^|\})\s*(?:T\s*[-+]?\d+|M600\b|M620\b|M621\b|ACTIVATE_EXTRUDER\b|SET_FILAMENT_SENSOR\b)",text):
                return True
    return False


def settings_mono(raw,slots,filament):
    settings=json.loads(raw.decode("utf-8-sig"))
    if not isinstance(settings,dict):fail("Métadonnées de couleurs 3MF invalides.")
    ids=settings.get("filament_settings_id");colors=settings.get("filament_colour")
    if not isinstance(ids,list) or len(ids)!=slots or not isinstance(colors,list) or len(colors)!=slots:
        fail("Emplacements de couleurs non confirmés.")
    if any(str(v) not in ("0","","false","False") for key in ("filament_is_mixed","filament_mixed_gradient","filament_mixed_gradient_per_part")
           for v in (settings.get(key) if isinstance(settings.get(key),list) else [settings.get(key,"0")])):
        fail("Projet avec mélange ou dégradé de filaments : conversion monochrome non prise en charge.")
    for key in ("before_layer_change_gcode","layer_change_gcode","printing_by_object_gcode","template_custom_gcode","file_start_gcode",
                "process_change_extrusion_role_gcode","change_extrusion_role_gcode","filament_change_extrusion_role_gcode"):
        if custom_tool_gcode(settings.get(key)):
            fail("Le projet contient un changement de filament personnalisé. Retirez-le dans OrcaSlicer avant la conversion monochrome.")
    for key in ORDER_KEYS:
        value=settings.get(key)
        if value not in (None,"",[],0,"0",["0"]):
            fail("Le projet contient un ordre de couleurs personnalisé. Retirez-le avant la conversion monochrome.")
    for key,value in list(settings.items()):
        if key in INDEX_KEYS:settings[key]=remap_index(value,slots);continue
        if key in GROUP_KEYS:
            if value in ("",[]):continue
            if not isinstance(value,list) or len(value)!=slots+2:fail("Groupe de profils filament 3MF incohérent.")
            settings[key]=[value[0],"",value[-1]]
            continue
        if key in VECTOR_MAPS:
            settings[key]=VECTOR_MAPS[key];continue
        if key in NOT_SLOT_KEYS:continue
        if key=="filament_settings_id":
            settings[key]=[filament["name"]];continue
        if key=="filament_colour":
            # The physical spool determines the real color; retain first source
            # color only as a visual convention.
            settings[key]=[colors[0]];continue
        if key=="filament_self_index":
            settings[key]=["1"];continue
        if key=="filament_ids":
            settings[key]=[str(filament.get("filament_id") or value[0])];continue
        if key in SLOT_EXTRA:
            if not isinstance(value,list) or len(value) not in (1,slots):fail("Vecteur couleur 3MF incohérent.")
            settings[key]=[value[0]];continue
        exact=filament.get(key)
        # Exact filament settings known by the selected Orca preset are single
        # slot vectors. Replace them, rather than inheriting another slot's
        # temperature, retraction, etc.; preserve unrelated project settings.
        if isinstance(value,list) and isinstance(exact,list) and len(exact)==1 and len(value) in (1,slots):
            settings[key]=copy.deepcopy(exact)
        elif isinstance(value,list) and len(value)==slots:
            fail("Le projet contient un vecteur de filament non reconnu. Ouvrez-le dans OrcaSlicer pour convertir les couleurs.")
    return json.dumps(settings,ensure_ascii=False,separators=(",",":")).encode()


def full_attr_span(raw,offset,name):
    token=re.compile(rb"<[^\s/>]+").match(raw,offset)
    if not token:fail("Attribut couleur 3MF ambigu.")
    i=token.end()
    attr=re.compile(rb"\s+([^\s=/>]+)\s*=\s*([\"'])")
    while i<len(raw):
        m=attr.match(raw,i)
        if not m:break
        end=raw.find(m.group(2),m.end())
        if end<0:fail("Attribut couleur 3MF incomplet.")
        if m.group(1)==name:return m.start(),end+1
        i=end+1
    fail("Attribut couleur 3MF introuvable.")


def transform_xml(raw,slots,kind):
    """Remove only MMU triangle paint or change explicitly known filament indices."""
    try:raw.decode("utf-8-sig")
    except UnicodeError:fail("Document couleur 3MF non UTF-8.")
    if b"\x00" in raw or re.search(rb"<!\s*(DOCTYPE|ENTITY)",raw,re.I):fail("Déclaration XML interdite.")
    parser=expat.ParserCreate("UTF-8")
    patches=[];stack=[];nodes=0
    def begin(tag,attrs):
        nonlocal nodes
        nodes+=1
        if nodes>1_000_000 or len(stack)>=64:fail("Géométrie couleur 3MF trop complexe.")
        local=tag.rsplit(":",1)[-1];stack.append(local)
        if kind=="geometry":
            # Standard 3MF material/texture property groups are not the Orca
            # MMU paint representation; do not strip them by guesswork.
            if local in ("basematerials","colorgroup","texture2dgroup","texture2d","compositematerials","multiproperties"):
                fail("Matériaux ou textures 3MF non pris en charge en conversion monochrome.")
            if local in ("triangle","object") and any(k in attrs for k in ("pid","p1","p2","p3","pindex")):
                fail("Attribution de matériaux 3MF non reconnue en conversion monochrome.")
            if "paint_color" in attrs:
                if local!="triangle":fail("Peinture couleur 3MF non reconnue.")
                a,b=full_attr_span(raw,parser.CurrentByteIndex,b"paint_color")
                patches.append((a,b,b""))
        elif kind=="metadata" and local=="metadata":
            key=attrs.get("key");value=attrs.get("value")
            if key in INDEX_KEYS:
                updated=str(remap_index(value,slots))
                if updated!=value:
                    a,b=attribute_span(raw,parser.CurrentByteIndex,b"value");patches.append((a,b,updated.encode()))
            elif key in ORDER_KEYS and value not in (None,"","0"):
                fail("Le projet contient un ordre de couleurs personnalisé. Retirez-le avant la conversion monochrome.")
            elif key in MAP_KEYS and value not in (None,"","0","1"):
                # Per-plate computed mappings are not needed in a one-slot
                # print, but manual mapping can imply a physical destination.
                fail("Le projet contient une affectation filament personnalisée non prise en charge.")
        elif kind=="custom":
            if local=="layer" or local not in ("custom_gcodes_per_layer","plate","plate_info","mode"):
                fail("Le projet contient des changements ou pauses personnalisés par couche ; retirez-les avant la conversion monochrome.")
    parser.StartElementHandler=begin
    parser.EndElementHandler=lambda tag:stack.pop()
    parser.StartDoctypeDeclHandler=lambda *_:fail("DOCTYPE interdit.")
    parser.ExternalEntityRefHandler=lambda *_:0
    try:parser.Parse(raw,True)
    except expat.ExpatError:fail("Document XML couleur 3MF invalide.")
    # Assemble once: a large painted mesh may contain hundreds of thousands
    # of paint attributes; repeated byte slicing would be quadratic.
    if not patches:return raw
    result=bytearray();last=0
    for a,b,replacement in patches:
        if a<last:fail("Attributions couleur 3MF ambiguës.")
        result.extend(raw[last:a]);result.extend(replacement);last=b
    result.extend(raw[last:]);return bytes(result)


def sequence_cache(raw):
    data=json.loads(raw.decode("utf-8-sig"))
    if not isinstance(data,dict):fail("Cache de filaments 3MF invalide.")
    for key,entry in data.items():
        if not re.fullmatch(r"plate_[1-9][0-9]?",key) or not isinstance(entry,dict):fail("Cache de filaments 3MF non reconnu.")
        for field in ("sequence","filament_sequence","nozzle_sequence","optimal_assignment"):
            if field in entry:
                if not isinstance(entry[field],list):fail("Cache couleur 3MF non reconnu.")
                entry[field]=[]
    return json.dumps(data,separators=(",",":")).encode()


@contextmanager
def prepare(source,slots,mode,filament,folder):
    if mode!=MONO or slots<=1:
        yield source
        return
    if source.suffix.lower()!=".3mf":fail("Conversion monochrome réservée aux projets 3MF reconnus.")
    with tempfile.TemporaryDirectory(prefix=".slice-color-",dir=folder) as temp:
        target=Path(temp)/"model.3mf"
        try:
            with open_package(source) as (archive,files,info):
                if PROJECT_CONFIG not in files:fail("Métadonnées filament 3MF absentes.")
                if sum(i.file_size for i in files.values())>MAX_EXPANDED or info.st_size>MAX_SOURCE:
                    fail("Projet trop volumineux pour la conversion monochrome.")
                if shutil.disk_usage(folder).free<info.st_size+MIN_FREE:
                    fail("Espace disque insuffisant pour préparer la copie monochrome.")
                models=[i for name,i in files.items() if name.lower().endswith(".model")]
                if sum(i.file_size for i in models)>MAX_XML_TOTAL or any(i.file_size>MAX_MODEL_XML for i in models):
                    fail("Géométrie couleur trop volumineuse pour la conversion monochrome.")
                if any(name.lower().endswith((".gcode",".gco",".g",".bgcode")) for name in files):
                    fail("Projet 3MF pré-tranché : exportez le projet original non tranché avant la conversion monochrome.")
                with zipfile.ZipFile(target,"w",allowZip64=False) as out:
                    out.comment=archive.comment
                    for member in archive.infolist():
                        name=member.filename;entry=copy.copy(member)
                        if name==PROJECT_CONFIG:
                            out.writestr(entry,settings_mono(project_filaments.metadata(archive,member),slots,filament))
                        elif name==MODEL_CONFIG:
                            out.writestr(entry,transform_xml(project_filaments.metadata(archive,member),slots,"metadata"))
                        elif name.lower()=="metadata/custom_gcode_per_layer.xml":
                            body=project_filaments.metadata(archive,member);transform_xml(body,slots,"custom");out.writestr(entry,body)
                        elif name.lower()=="metadata/filament_sequence.json":
                            out.writestr(entry,sequence_cache(project_filaments.metadata(archive,member)))
                        elif name.lower().endswith(".model"):
                            with archive.open(member) as src:
                                raw=src.read(member.file_size+1)
                            if len(raw)!=member.file_size:fail("Géométrie 3MF incomplète.")
                            out.writestr(entry,transform_xml(raw,slots,"geometry"))
                        elif member.is_dir():out.writestr(entry,b"")
                        else:
                            with archive.open(member) as src,out.open(entry,"w") as dst:
                                remaining=member.file_size
                                while remaining:
                                    chunk=src.read(min(1024*1024,remaining))
                                    if not chunk:fail("Membre 3MF tronqué.")
                                    dst.write(chunk);remaining-=len(chunk)
                                if src.read(1):fail("Membre 3MF hors taille déclarée.")
                if target.stat().st_size>MAX_SOURCE:fail("Copie monochrome 3MF hors limites.")
            if project_filaments.inspect(target)["count"]!=1:fail("La copie monochrome ne confirme pas un emplacement unique.")
        except ColorError:raise
        except (SequenceError,project_filaments.ProjectError,OSError,ValueError,TypeError,KeyError,UnicodeError,zipfile.BadZipFile,RuntimeError,NotImplementedError):
            fail("Impossible de préparer une copie monochrome fiable de ce projet.")
        yield target


def gcode_confirms_mono(path):
    """Require one preset via the existing verifier plus no executable secondary tool/color change."""
    try:
        # Count actual executable commands only, including compact G-code lines.
        if path.stat().st_size>MAX_SOURCE:return False
        count=0
        with path.open("rb") as f:
            while raw:=f.readline(1024*1024+1):
                count+=1
                if count>5_000_000:return False
                if len(raw)>1024*1024:return False
                active=raw.split(b";",1)[0].strip()
                if re.match(rb"^(?:N\d+\s+)?T\s*[-+]?\d+",active,re.I):
                    m=re.match(rb"^(?:N\d+\s+)?T\s*([-+]?\d+)(?:\s|$|\*)",active,re.I)
                    if not m or int(m.group(1)) not in (0,-1):return False
                if re.match(rb"^(?:N\d+\s+)?M600(?:\s|[A-Z]|$|\*)",active,re.I):return False
                switch=re.match(rb"^(?:N\d+\s+)?M62[01]\s*S\s*(\d+)",active,re.I)
                if switch and int(switch.group(1)) not in (0,255):return False
                if re.match(rb"^ACTIVATE_EXTRUDER\s",active,re.I) and not re.fullmatch(rb"ACTIVATE_EXTRUDER\s+EXTRUDER\s*=\s*extruder(?:0)?",active,re.I):
                    return False
        # No stale multi-slot temperature/type vectors should survive.
        with path.open("rb") as f:
            head=f.read(1024*1024);f.seek(0,2);f.seek(max(0,f.tell()-2*1024*1024));tail=f.read(2*1024*1024)
        values={}
        for match in re.finditer(rb"^; (filament_colour|filament_type|nozzle_temperature) = ([^\r\n]+)\r?$",head+b"\n"+tail,re.M):
            key,value=match.groups();value=value.strip().strip(b'"')
            if not value or b";" in value or b"," in value:return False
            values.setdefault(key,set()).add(value)
        return all(len(values.get(key,set()))==1 for key in (b"filament_colour",b"filament_type",b"nozzle_temperature"))
    except OSError:return False
