"""Read-only printer snapshots from the authenticated internal HA Core proxy.

Only three hardcoded registry/state operations are allowed. The Supervisor token,
serials and unrelated Home Assistant records are never returned or persisted.
"""
import json
import math
import os
import re
import threading
import time
from collections import Counter
from datetime import datetime, timezone

from websockets.sync.client import connect

ENDPOINT = "ws://supervisor/core/websocket"
COMMANDS = ("config/device_registry/list", "config/entity_registry/list", "get_states")
FIELDS = {
    "status": "sensor", "printing": "binary_sensor", "paused": "binary_sensor",
    "nozzle_temperature": "sensor", "bed_temperature": "sensor",
    "progress": "sensor", "time_remaining": "sensor", "filename": "sensor",
}
IMAGES = {
    "Anycubic Kobra " + suffix: "printer_kobra_" + name + ".webp"
    for suffix, name in (
        ("X", "x"), ("4", "4"), ("S1", "s1"), ("S1 Max", "s1_max"),
        ("3", "3"), ("3 Max", "3_max_bare"), ("3 V2", "3_v2_bare"),
        ("3 Max V2", "3_max_v2"), ("2 Pro", "2_pro"),
        ("2 Plus", "2_plus"), ("2 Max", "2_max"),
    )
}
IMAGES["Anycubic Kobra"] = "printer_kobra_original.webp"
LOCK = threading.Lock()
_snapshot = None
_snapshot_time = 0.0


class OverviewError(Exception):
    pass


def _text(x, max_length=160):
    return x.strip()[:max_length] if isinstance(x, str) else ""


def _number(value, minimum, maximum):
    try:
        n = float(value)
        return round(n, 1) if math.isfinite(n) and minimum <= n <= maximum else None
    except (TypeError, ValueError):
        return None


def _valid_state(row):
    if not isinstance(row, dict) or not isinstance(row.get("state"), str):
        return None
    attributes = row.get("attributes") or {}
    if not isinstance(attributes, dict) or attributes.get("restored") is True:
        return None
    return {**row, "attributes": attributes}


# Anycubic Local Control uses <printer serial>_ace<box index> for accessories;
# negative indices are integrated feeders (not external ACE 2 Pro devices).
ACE_ID = re.compile(r"(.+)_ace(-?[0-9]{1,6})")
ACE_SPECS = {
    "box_temperature": ("sensor", "ace_box_temperature"),
    "humidity": ("sensor", "ace_humidity"),
    "drying_remaining": ("sensor", "ace_drying_remaining"),
    "loaded_slot": ("sensor", "ace_loaded_slot"),
    "drying": ("switch", "ace_drying"),
    "auto_feed": ("switch", "ace_auto_feed"),
}
for _slot in range(1, 5):
    ACE_SPECS[f"slot_{_slot}"] = ("sensor", "ace_slot")
    ACE_SPECS[f"slot_{_slot}_remaining"] = ("sensor", "ace_slot_remaining")
INVALID = {"", "unknown", "unavailable", "null", "offline", "disconnected", "—"}
EMPTY = {"empty", "none", "not loaded", "no filament"}


def _identity(device):
    identifiers = device.get("identifiers")
    if not isinstance(identifiers, list):
        return None
    ids = [pair[1] for pair in identifiers if isinstance(pair, list) and len(pair) == 2
           and pair[0] == "anycubic" and isinstance(pair[1], str)]
    return ids[0] if len(ids) == 1 else None


def _accessory_kind(model, index):
    name = re.sub(r"[^a-z0-9]+", " ", model.lower()).strip().removeprefix("anycubic ").strip()
    if index < 0:
        return "integrated"
    if name in {"ace pro", "ace 1", "ace 1 pro", "ace1 pro", "40001"}:
        return "ace_pro"
    if name in {"ace 2", "ace 2 pro", "ace2", "ace2 pro", "40002"}:
        return "ace_2_pro"
    return "unknown"


def _accessories(parent_id, serial, parent_offline, devices, by_device, by_state,
                 device_counts, identity_counts, entity_counts, state_counts):
    """Match only enabled registry-owned devices and exact integration role IDs.
    Registry-only placeholders remain explicitly unconfirmed, with no telemetry."""
    result = []
    uncertain = 0
    candidates = []
    for child in devices:
        if not isinstance(child, dict) or child.get("via_device_id") != parent_id:
            continue
        if _text(child.get("manufacturer")).lower() != "anycubic" or child.get("disabled_by"):
            continue
        identity = _identity(child)
        match = ACE_ID.fullmatch(identity or "")
        if not match:
            continue
        cid = child.get("id")
        if (match[1] != serial or not isinstance(cid, str) or
                not re.fullmatch(r"[a-fA-F0-9]{32}", cid) or cid == parent_id or
                device_counts[cid] != 1 or identity_counts[identity] != 1):
            uncertain += 1
            continue
        candidates.append((int(match[2]), cid, identity, child))
    box_counts = Counter(c[0] for c in candidates)
    for index, cid, identity, child in sorted(candidates, key=lambda c: (c[0], c[1])):
        if box_counts[index] != 1:
            uncertain += 1
            continue
        kind = _accessory_kind(_text(child.get("model")), index)
        wanted = {identity + "_" + key: key for key in ACE_SPECS}
        matches = {}
        for e in by_device.get(cid, []):
            key = wanted.get(e.get("unique_id")) if isinstance(e.get("unique_id"), str) else None
            if key is None:
                continue
            domain, translation = ACE_SPECS[key]
            eid = e.get("entity_id")
            if (isinstance(eid, str) and re.fullmatch(domain + r"\.[a-z0-9_]+", eid)
                    and e.get("translation_key") in (None, "", translation)
                    and entity_counts[eid] == 1 and state_counts[eid] == 1):
                matches.setdefault(key, []).append(eid)

        def row(key):
            ids = matches.get(key, [])
            r = _valid_state(by_state.get(ids[0])) if len(ids) == 1 else None
            if r is None or r["state"].strip().lower() in INVALID:
                return None
            return r

        def value(key):
            r = row(key)
            return r["state"].strip() if r is not None else None

        def metric(key, unit, low, high):
            r = row(key)
            if r is None or r["attributes"].get("unit_of_measurement") != unit:
                return None
            return _number(r["state"], low, high)

        # Switch state alone (e.g. default off) does not prove presence.
        # Empty slots and no active slot are genuine sensor reports.
        present = not parent_offline and any(row(k) is not None for k, spec in ACE_SPECS.items()
                                             if spec[0] == "sensor")
        unit = {"kind": kind, "index": index, "availability": "reported" if present else "unconfirmed",
                "temperature": None, "humidity": None, "drying": None, "drying_remaining": None,
                "auto_feed": None, "loaded_slot": None, "slots": []}
        if present:
            unit["loaded_slot"] = _text(value("loaded_slot"), 24) or None
            feed = value("auto_feed")
            unit["auto_feed"] = {"on": True, "off": False}.get(feed)
            if kind != "integrated":
                unit["temperature"] = metric("box_temperature", "°C", -30, 100)
                unit["humidity"] = metric("humidity", "%", 0, 100)
                unit["drying"] = {"on": True, "off": False}.get(value("drying"))
                r = row("drying_remaining")
                if r:
                    factor = {"min": 1, "h": 60, "s": 1/60}.get(r["attributes"].get("unit_of_measurement"))
                    n = _number(r["state"], 0, 100000)
                    if n is not None and factor is not None:
                        unit["drying_remaining"] = round(n * factor)
            for slot in range(1, 5):
                r = row(f"slot_{slot}")
                status = "unknown" if r is None else ("empty" if r["state"].strip().lower() in EMPTY else "loaded")
                spool = {"slot": slot, "status": status, "material": None, "color": None, "remaining": None}
                if status == "loaded":
                    attrs = r["attributes"]
                    material = _text(attrs.get("material"), 64)
                    if material.lower() not in INVALID | EMPTY:
                        spool["material"] = material
                    color = attrs.get("color")
                    if isinstance(color, str) and re.fullmatch(r"#[a-fA-F0-9]{6}", color):
                        spool["color"] = color
                    remaining = metric(f"slot_{slot}_remaining", "%", 0, 100)
                    spool["remaining"] = remaining if remaining is not None else _number(attrs.get("remaining"), 0, 100)
                unit["slots"].append(spool)
        result.append(unit)
    return result, uncertain

def build_snapshot(devices, entities, states):
    if not all(isinstance(v, list) for v in (devices, entities, states)):
        raise OverviewError("Réponse Home Assistant non reconnue.")
    device_counts = Counter(d["id"] for d in devices if isinstance(d, dict) and isinstance(d.get("id"), str))
    identity_counts = Counter(_identity(d) for d in devices if isinstance(d, dict))
    entity_counts = Counter(e["entity_id"] for e in entities if isinstance(e, dict) and isinstance(e.get("entity_id"), str))
    state_counts = Counter(r["entity_id"] for r in states if isinstance(r, dict) and isinstance(r.get("entity_id"), str))
    by_device = {}
    for entry in entities:
        if isinstance(entry, dict) and entry.get("platform") == "anycubic" and not entry.get("disabled_by"):
            if isinstance(entry.get("device_id"), str):
                by_device.setdefault(entry["device_id"], []).append(entry)
    by_state = {s["entity_id"]: s for s in states if isinstance(s, dict) and isinstance(s.get("entity_id"), str)}
    result = []
    seen = set()
    for dev in devices:
        if not isinstance(dev, dict) or _text(dev.get("manufacturer")).lower() != "anycubic":
            continue
        if dev.get("via_device_id") or dev.get("disabled_by"):
            continue
        dev_id = dev.get("id")
        if not isinstance(dev_id, str) or not re.fullmatch(r"[a-fA-F0-9]{32}", dev_id) or dev_id in seen or device_counts[dev_id] != 1:
            continue
        identifiers = dev.get("identifiers")
        if not isinstance(identifiers, list):
            continue
        serials = [pair[1] for pair in identifiers if isinstance(pair, list) and len(pair) == 2
                   and pair[0] == "anycubic" and isinstance(pair[1], str)
                   and re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{5,63}", pair[1])]
        if len(serials) != 1:
            continue
        serial = serials[0]
        if identity_counts[serial] != 1 or ACE_ID.fullmatch(serial):
            continue
        model = _text(dev.get("model")) or "Anycubic (modèle inconnu)"
        # Exact registry ownership and integration unique IDs; never guess by friendly name.
        wanted = {serial + "_" + key: key for key in FIELDS}
        matches = {}
        for e in by_device.get(dev_id, []):
            key = wanted.get(e.get("unique_id")) if isinstance(e.get("unique_id"), str) else None
            eid = e.get("entity_id")
            if key and isinstance(eid, str) and eid.startswith(FIELDS[key] + "."):
                matches.setdefault(key, []).append(eid)
        # Exclude ACE boxes/accessories and unrelated Anycubic devices, even if name resembles a printer.
        if model not in IMAGES and "status" not in matches:
            continue
        seen.add(dev_id)
        def row(key):
            ids = matches.get(key, [])
            return _valid_state(by_state.get(ids[0])) if len(ids) == 1 else None
        def value(key):
            r = row(key)
            return r["state"] if r else None
        raw = value("status")
        status = raw.strip().lower() if raw else "unknown"
        if status in ("unavailable", "offline"):
            availability, status = "offline", "unavailable"
        elif status in ("unknown", "", "none"):
            availability, status = "unknown", "unknown"
        else:
            availability = "reported"
        item = {"id": dev_id, "name": _text(dev.get("name_by_user")) or _text(dev.get("name")) or model,
                "model": model, "image": IMAGES.get(model), "availability": availability,
                "status": status[:64], "nozzle": None, "bed": None, "progress": None,
                "remaining": None, "filename": None}
        if availability == "reported":
            for key, out in (("nozzle_temperature", "nozzle"), ("bed_temperature", "bed")):
                r = row(key)
                if r:
                    unit = r["attributes"].get("unit_of_measurement")
                    n = _number(r["state"], -100, 1000)
                    if n is not None and unit in ("°C", "°F"):
                        item[out] = n if unit == "°C" else round((n - 32) * 5 / 9, 1)
            active = status in {"preheating", "auto_leveling", "vibrating", "flow_calibrating", "printing", "pausing",
                                "paused", "resuming", "resumed"} or value("printing") == "on" or value("paused") == "on"
            if active:
                p = row("progress")
                if p and p["attributes"].get("unit_of_measurement") == "%":
                    item["progress"] = _number(p["state"], 0, 100)
                r = row("time_remaining")
                if r:
                    factor = {"min": 1, "h": 60, "s": 1/60}.get(r["attributes"].get("unit_of_measurement"))
                    n = _number(r["state"], 0, 1000000)
                    if n is not None and factor is not None:
                        item["remaining"] = round(n * factor)
                f = value("filename")
                if f not in (None, "unknown", "unavailable"):
                    item["filename"] = _text(f, 200) or None
        item["accessories"], item["accessories_uncertain"] = _accessories(
            dev_id, serial, availability == "offline", devices, by_device, by_state,
            device_counts, identity_counts, entity_counts, state_counts)
        result.append(item)
    return {"items": sorted(result, key=lambda x: (x["name"].casefold(), x["id"])),
            "checked_at": datetime.now(timezone.utc).isoformat()}


def _query():
    token = os.environ.get("SUPERVISOR_TOKEN", "").strip()
    if not token:
        raise OverviewError("Le module n’a pas accès au proxy Home Assistant.")
    try:
        with connect(ENDPOINT, proxy=None, open_timeout=4, close_timeout=1, max_size=32*1024*1024) as ws:
            deadline = time.monotonic() + 10
            def receive():
                msg = json.loads(ws.recv(timeout=max(0.01, deadline - time.monotonic())))
                if not isinstance(msg, dict):
                    raise OverviewError("Réponse Home Assistant non reconnue.")
                return msg
            if receive().get("type") != "auth_required":
                raise OverviewError("Authentification Home Assistant non confirmée.")
            ws.send(json.dumps({"type": "auth", "access_token": token}))
            if receive().get("type") != "auth_ok":
                raise OverviewError("Le proxy Home Assistant refuse la connexion.")
            data = []
            for i, command in enumerate(COMMANDS, 1):
                ws.send(json.dumps({"type": command, "id": i}))
                msg = receive()
                if msg.get("id") != i or msg.get("type") != "result" or msg.get("success") is not True:
                    raise OverviewError("Lecture des imprimantes refusée par Home Assistant.")
                data.append(msg.get("result"))
            return build_snapshot(*data)
    except OverviewError:
        raise
    except Exception:
        # Never relay underlying exceptions: they may contain connection details or auth data.
        raise OverviewError("Impossible d’actualiser les imprimantes depuis Home Assistant.") from None


def snapshot():
    global _snapshot, _snapshot_time
    if not LOCK.acquire(timeout=15):
        raise OverviewError("Actualisation déjà en cours. Réessayez dans quelques secondes.")
    try:
        if _snapshot is not None and time.monotonic() - _snapshot_time < 3:
            return _snapshot
        _snapshot = None  # do not present old values as live on network failure
        _snapshot = _query()
        _snapshot_time = time.monotonic()
        return _snapshot
    finally:
        LOCK.release()
