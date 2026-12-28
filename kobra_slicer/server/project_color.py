"""Explicit, conservative Orca 3MF monochrome conversion on a temporary copy."""
from contextlib import contextmanager
import codecs
import copy
import json
import re
import shutil
import stat
import tempfile
import time
import zipfile
import xml.parsers.expat as expat
from pathlib import Path

import project_filaments
from project_sequence import (open_package, attribute_span, MODEL_CONFIG, PROJECT_CONFIG,
                              MAX_EXPANDED, MAX_SOURCE, MIN_FREE, SequenceError)

KEEP="keep"
MONO="monochrome"
GEOMETRY_CHUNK=64*1024
MAX_PENDING_XML=1024**2
MAX_GEOMETRY_NODES=16_000_000
MAX_GEOMETRY_SECONDS=180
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
# Key ownership from pinned upstream Orca 2.5.4 Preset.cpp/PrintConfig.cpp.
# Known Bambu-only settings come from exact BambuStudio 02.09.01.70 source;
# they are discarded, not translated or executed, only for Bambu projects.
_SCHEMA=json.loads(Path(__file__).with_name("orca_schema_254.json").read_text(encoding="utf-8"))
OWNERS={name:frozenset(_SCHEMA[name]) for name in ("machine","process","filament")}
OFFICIAL_FOREIGN=frozenset(_SCHEMA["bambu_only"])
ORCA_PROJECT=frozenset(_SCHEMA["orca_project"])
# Project-only arrays with a defined role; never treat an unknown array as
# a slot vector just because its length happens to equal the number of slots.
PROJECT_ARRAYS={"flush_multiplier","flush_multiplier_fast","wipe_tower_x","wipe_tower_y",
                "start_end_points","nozzle_volume_type","extruder_ams_count","extruder_nozzle_count",
                "extruder_nozzle_stats","extruder_nozzle_volume_type","print_compatible_printers"}
PROJECT_HARDWARE={"extruder_ams_count","extruder_nozzle_count","extruder_nozzle_stats","extruder_nozzle_volume_type",
                  "nozzle_volume_type","start_end_points","print_compatible_printers","wipe_tower_x","wipe_tower_y",
                  "flush_multiplier","flush_multiplier_fast"}
PROFILE_META={"inherits","compatible_printers","compatible_printers_condition","compatible_prints",
              "compatible_prints_condition","print_compatible_printers"}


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


def settings_mono(raw,slots,filament,machine=None,process=None):
    settings=json.loads(raw.decode("utf-8-sig"))
    if not isinstance(settings,dict):fail("Métadonnées de couleurs 3MF invalides.")
    ids=settings.get("filament_settings_id");colors=settings.get("filament_colour")
    if not isinstance(ids,list) or len(ids)!=slots or not isinstance(colors,list) or len(colors)!=slots:
        fail("Emplacements de couleurs non confirmés.")
    machine=machine or {};process=process or {}
    selected={"machine":machine,"process":process,"filament":filament}
    # A specific manufacturer source is required before discarding settings
    # documented only in that manufacturer's open-source configuration schema.
    source_model=settings.get("printer_model","")
    source_id=settings.get("printer_settings_id","")
    foreign=(isinstance(source_model,str) and source_model.startswith("Bambu Lab ") and
             isinstance(source_id,str) and source_id.startswith("Bambu Lab "))
    post=settings.get("post_process")
    if post is not None and not (
            isinstance(post,str) and not post.strip() or isinstance(post,list) and all(isinstance(v,str) and not v.strip() for v in post)):
        fail("Le projet contient un script de post-traitement. Retirez-le dans OrcaSlicer avant le tranchage.")
    if any(str(v) not in ("0","","false","False") for key in ("filament_is_mixed","filament_mixed_gradient","filament_mixed_gradient_per_part")
           for v in (settings.get(key) if isinstance(settings.get(key),list) else [settings.get(key,"0")])):
        fail("Projet avec mélange ou dégradé de filaments : conversion monocouleur non prise en charge.")
    for key in ("before_layer_change_gcode","layer_change_gcode","printing_by_object_gcode","template_custom_gcode","file_start_gcode",
                "process_change_extrusion_role_gcode","change_extrusion_role_gcode","filament_change_extrusion_role_gcode"):
        if custom_tool_gcode(settings.get(key)):
            fail("Le projet contient un changement de filament personnalisé. Retirez-le dans OrcaSlicer avant la conversion monocouleur.")
    for key in ORDER_KEYS:
        value=settings.get(key)
        if value not in (None,"",[],0,"0",["0"]):
            fail("Le projet contient un ordre de couleurs personnalisé. Retirez-le avant la conversion monocouleur.")
    for key,value in list(settings.items()):
        if key=="post_process":
            settings[key]=[];continue
        if key in INDEX_KEYS:settings[key]=remap_index(value,slots);continue
        if key in GROUP_KEYS:
            if value in ("",[]):continue
            if not isinstance(value,list) or len(value)!=slots+2:fail("Groupe de profils filament 3MF incohérent.")
            # Do not keep Bambu preset inheritance/modified settings metadata.
            settings[key]=["","",""] if foreign else [value[0],"",value[-1]]
            continue
        if key in VECTOR_MAPS:
            settings[key]=VECTOR_MAPS[key];continue
        if key=="filament_settings_id":
            settings[key]=[filament["name"]];continue
        if key=="filament_colour":
            settings[key]=[colors[0]];continue
        if key=="filament_colour_type":
            settings[key]=["1"];continue
        if key=="filament_multi_colour":
            settings[key]=[""];continue
        if key=="filament_self_index":
            settings[key]=["1"];continue
        if key=="filament_ids":
            settings[key]=[str(filament.get("filament_id") or value[0])];continue
        if key in SLOT_EXTRA and key!="filament_extruder_variant":
            if not isinstance(value,list) or len(value) not in (1,slots):fail("Vecteur couleur 3MF incohérent.")
            settings[key]=[value[0]];continue
        if key in ORDER_KEYS:continue
        # The selected presets are authoritative, including intentionally
        # multi-entry machine normal/silent limits. Never truncate them.
        owners=[name for name,keys in OWNERS.items() if key in keys]
        if key in PROFILE_META:
            if foreign:settings.pop(key,None)
            continue
        if key in PROJECT_HARDWARE:
            if foreign:settings.pop(key,None)
            continue
        # Orca and vendor profile keys are identified by their schema/name,
        # not cardinality. Use the actual selected value, preserving its type
        # and shape, or let the pinned engine supply its documented default.
        if not owners:
            owners=[name for name,preset in selected.items() if key in preset]
        if owners:
            # For non-foreign native projects preserve unrelated scalar settings
            # as before; replace all recognised variant/filament arrays.
            if foreign or isinstance(value,list):
                applicable=[selected[name][key] for name in owners if key in selected[name]]
                if applicable:
                    settings[key]=copy.deepcopy(applicable[0])
                elif foreign or key in OWNERS["filament"] or (key in _SCHEMA.get("variants",[]) and any(selected[name] for name in owners)):
                    settings.pop(key,None)
                # A known native process/machine field absent in a selected
                # preset is left intact if it is not a variant-specific field.
            continue
        if foreign and key in OFFICIAL_FOREIGN:
            settings.pop(key,None);continue
        if key in PROJECT_ARRAYS:continue
        if isinstance(value,list) and value:
            # No inference from length and no untrusted names/log values.
            safe=key if isinstance(key,str) and re.fullmatch(r"[A-Za-z0-9_]{1,80}",key) else "clé non conforme"
            fail(f"Paramètre 3MF non reconnu pour la conversion monocouleur ({safe}). Ouvrez-le dans OrcaSlicer pour convertir les couleurs.")
    if foreign:
        # Bind the temporary project to the chosen Anycubic profile, avoiding
        # reuse of foreign machine identity, macros or multi-extruder settings.
        if machine.get("name"):settings["printer_settings_id"]=machine["name"]
        if machine.get("printer_model"):settings["printer_model"]=machine["printer_model"]
        if process.get("name"):settings["print_settings_id"]=process["name"]
        # The selected profiles are loaded separately by Orca; source project
        # custom G-code and printer connection settings must not be inherited.
        for key in ("print_host","printhost_apikey","printhost_password","printhost_user","printhost_cafile",
                    "printhost_port","printhost_authorization_type","printer_agent","host_type","print_host_webui",
                    "printer_plugin_config_overrides","filament_plugin_config_overrides","print_plugin_config_overrides"):
            settings.pop(key,None)
        for key in ("machine_start_gcode","machine_end_gcode","before_layer_change_gcode","layer_change_gcode",
                    "change_filament_gcode","change_extrusion_role_gcode","printing_by_object_gcode","file_start_gcode",
                    "machine_pause_gcode","time_lapse_gcode","wrapping_detection_gcode","template_custom_gcode"):
            if key in machine:settings[key]=copy.deepcopy(machine[key])
            else:settings.pop(key,None)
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
                fail("Matériaux ou textures 3MF non pris en charge en conversion monocouleur.")
            if local in ("triangle","object") and any(k in attrs for k in ("pid","p1","p2","p3","pindex")):
                fail("Attribution de matériaux 3MF non reconnue en conversion monocouleur.")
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
                fail("Le projet contient un ordre de couleurs personnalisé. Retirez-le avant la conversion monocouleur.")
            elif key in MAP_KEYS and value not in (None,"","0","1"):
                # Per-plate computed mappings are not needed in a one-slot
                # print, but manual mapping can imply a physical destination.
                fail("Le projet contient une affectation filament personnalisée non prise en charge.")
        elif kind=="custom":
            if local=="layer" or local not in ("custom_gcodes_per_layer","plate","plate_info","mode"):
                fail("Le projet contient des changements ou pauses personnalisés par couche ; retirez-les avant la conversion monocouleur.")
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


def stream_geometry(src,dst,size,*,deadline=None,checkpoint=None,chunk_size=GEOMETRY_CHUNK):
    """Validate original XML and copy it byte-for-byte, except MMU paint.

    Expat's absolute byte index keeps unfinished tokens across chunk boundaries.
    Keep only the pending token and one input chunk; never retain mesh geometry,
    a full decoded XML string or a patch list for the entire model.
    """
    if not 0<size<=MAX_EXPANDED or not 1<=chunk_size<=GEOMETRY_CHUNK:
        fail("Géométrie couleur 3MF hors limites.")
    deadline=deadline if deadline is not None else time.monotonic()+MAX_GEOMETRY_SECONDS
    parser=expat.ParserCreate("UTF-8")
    decoder=codecs.getincrementaldecoder("utf-8-sig")("strict")
    pending=b"";base=0;consumed=0;depth=0;nodes=0;patches=[]
    def check():
        if checkpoint is not None:checkpoint()
        if time.monotonic()>deadline:fail("Conversion monocouleur trop longue ; simplifiez le maillage.")
    def begin(tag,attrs):
        nonlocal depth,nodes
        nodes+=1
        if nodes>MAX_GEOMETRY_NODES or depth>=64:
            fail("Géométrie couleur 3MF trop complexe.")
        depth+=1
        local=tag.rsplit(":",1)[-1]
        if local in ("basematerials","colorgroup","texture2dgroup","texture2d","compositematerials","multiproperties"):
            fail("Matériaux ou textures 3MF non pris en charge en conversion monocouleur.")
        if local in ("triangle","object") and any(k in attrs for k in ("pid","p1","p2","p3","pindex")):
            fail("Attribution de matériaux 3MF non reconnue en conversion monocouleur.")
        if "paint_color" in attrs:
            if local!="triangle":fail("Peinture couleur 3MF non reconnue.")
            offset=parser.CurrentByteIndex-base
            if not 0<=offset<len(pending):fail("Attribution couleur 3MF ambiguë.")
            a,b=full_attr_span(pending,offset,b"paint_color")
            patches.append((a,b))
    def end(_):
        nonlocal depth
        depth-=1
    parser.StartElementHandler=begin
    parser.EndElementHandler=end
    parser.StartDoctypeDeclHandler=lambda *_:fail("DOCTYPE interdit.")
    parser.ExternalEntityRefHandler=lambda *_:0
    def flush(limit):
        nonlocal pending,base
        if not 0<=limit<=len(pending):fail("Position XML 3MF ambiguë.")
        if patches:
            output=bytearray();last=0
            for a,b in patches:
                if not last<=a<b<=limit:fail("Attributions couleur 3MF ambiguës.")
                output.extend(pending[last:a]);last=b
            output.extend(pending[last:limit]);dst.write(output)
            patches.clear()
        elif limit:dst.write(pending[:limit])
        pending=pending[limit:];base+=limit
        if len(pending)>MAX_PENDING_XML:
            fail("Un élément XML couleur 3MF dépasse la limite de sécurité.")
    try:
        while consumed<size:
            check()
            chunk=src.read(min(chunk_size,size-consumed))
            if not chunk:fail("Géométrie 3MF incomplète.")
            if b"\x00" in chunk:fail("Document couleur 3MF non UTF-8.")
            decoder.decode(chunk)
            consumed+=len(chunk)
            pending+=chunk
            parser.Parse(chunk,False)
            flush(parser.CurrentByteIndex-base)
        if src.read(1):fail("Géométrie 3MF hors taille déclarée.")
        decoder.decode(b"",final=True)
        parser.Parse(b"",True)
        flush(len(pending))
        check()
    except UnicodeError:fail("Document couleur 3MF non UTF-8.")
    except expat.ExpatError:fail("Document XML couleur 3MF invalide.")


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
def prepare(source,slots,mode,filament,folder,machine=None,process=None,*,checkpoint=None):
    if mode!=MONO or slots<=1:
        yield source
        return
    if source.suffix.lower()!=".3mf":fail("Conversion monocouleur réservée aux projets 3MF reconnus.")
    with tempfile.TemporaryDirectory(prefix=".slice-color-",dir=folder) as temp:
        target=Path(temp)/"model.3mf"
        try:
            with open_package(source) as (archive,files,info):
                if PROJECT_CONFIG not in files:fail("Métadonnées filament 3MF absentes.")
                if sum(i.file_size for i in files.values())>MAX_EXPANDED or info.st_size>MAX_SOURCE:
                    fail("Projet trop volumineux pour la conversion monocouleur.")
                if shutil.disk_usage(folder).free<sum(i.file_size for i in files.values())+MIN_FREE:
                    fail("Espace disque insuffisant pour préparer la copie monocouleur.")
                deadline=time.monotonic()+MAX_GEOMETRY_SECONDS
                if any(name.lower().endswith((".gcode",".gco",".g",".bgcode")) for name in files):
                    fail("Projet 3MF pré-tranché : exportez le projet original non tranché avant la conversion monocouleur.")
                with zipfile.ZipFile(target,"w",allowZip64=False) as out:
                    out.comment=archive.comment
                    for member in archive.infolist():
                        if checkpoint is not None:checkpoint()
                        name=member.filename;entry=copy.copy(member)
                        if name==PROJECT_CONFIG:
                            out.writestr(entry,settings_mono(project_filaments.metadata(archive,member),slots,filament,machine,process))
                        elif name==MODEL_CONFIG:
                            out.writestr(entry,transform_xml(project_filaments.metadata(archive,member),slots,"metadata"))
                        elif name.lower()=="metadata/custom_gcode_per_layer.xml":
                            body=project_filaments.metadata(archive,member);transform_xml(body,slots,"custom");out.writestr(entry,body)
                        elif name.lower()=="metadata/filament_sequence.json":
                            out.writestr(entry,sequence_cache(project_filaments.metadata(archive,member)))
                        elif name.lower().endswith(".model"):
                            with archive.open(member) as src,out.open(entry,"w") as dst:
                                stream_geometry(src,dst,member.file_size,deadline=deadline,checkpoint=checkpoint)
                        elif member.is_dir():out.writestr(entry,b"")
                        else:
                            with archive.open(member) as src,out.open(entry,"w") as dst:
                                remaining=member.file_size
                                while remaining:
                                    if checkpoint is not None:checkpoint()
                                    chunk=src.read(min(1024*1024,remaining))
                                    if not chunk:fail("Membre 3MF tronqué.")
                                    dst.write(chunk);remaining-=len(chunk)
                                if src.read(1):fail("Membre 3MF hors taille déclarée.")
                if target.stat().st_size>MAX_SOURCE:fail("Copie monocouleur 3MF hors limites.")
            if project_filaments.inspect(target)["count"]!=1:fail("La copie monocouleur ne confirme pas un emplacement unique.")
        except ColorError:raise
        except (SequenceError,project_filaments.ProjectError,OSError,ValueError,TypeError,KeyError,UnicodeError,zipfile.BadZipFile,RuntimeError,NotImplementedError):
            fail("Impossible de préparer une copie monocouleur fiable de ce projet.")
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
