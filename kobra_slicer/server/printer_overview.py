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


def build_snapshot(devices, entities, states):
    if not all(isinstance(v, list) for v in (devices, entities, states)):
        raise OverviewError("Réponse Home Assistant non reconnue.")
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
        if not isinstance(dev_id, str) or not re.fullmatch(r"[a-fA-F0-9]{32}", dev_id) or dev_id in seen:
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
