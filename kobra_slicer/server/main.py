import base64
from contextlib import contextmanager
import json
import os
import hmac
import math
import re
import shutil
import socket
import signal
import ssl
import stat
import subprocess
import tempfile
import threading
import time
import uuid
import urllib.error
import urllib.request
from urllib.parse import urlsplit, urlunsplit
from pathlib import Path
from typing import Optional

from fastapi import FastAPI, UploadFile, File, Header, HTTPException, Request
from fastapi.responses import FileResponse
from starlette.concurrency import run_in_threadpool
from printer_lan import PrinterLanError, monitor
import slicer_profiles
import project_filaments
import project_sequence
import project_color
import gcode_archive
import plate_metrics

ROOT = Path(os.environ.get("KOBRA_DATA_DIR", "/share/kobra_slicer"))
JOBS = ROOT / "jobs"
CONFIG = ROOT / "config"
ORCA = Path(os.environ.get("ORCA_BIN", "/usr/local/bin/orca-slicer"))
PROFILE_ROOT = Path(os.environ.get("ORCA_PROFILES", "/opt/orca-profiles/Anycubic"))
MACHINE_DIR = PROFILE_ROOT / "machine"
PROCESS_DIR = PROFILE_ROOT / "process"
FILAMENT_DIR = PROFILE_ROOT / "filament"
HA_API_URL = os.environ.get("KOBRA_HA_API_URL", "http://homeassistant:8123/api/").strip()
PRINTER_HOST = os.environ.get("KOBRA_PRINTER_HOST", "").strip()
def configured_upload_limit():
    """Accept only a sane upload limit; a bad add-on option must not crash the API."""
    try:
        value = int(os.environ.get("MAX_UPLOAD_MB", "200"))
    except (TypeError, ValueError, OverflowError):
        value = 200
    return min(max(value, 1), 2000)


MAX_UPLOAD_MB = configured_upload_limit()
ADDON_VERSION = os.environ.get("KOBRA_ADDON_VERSION", "unknown").strip() or "unknown"
MAX_CERT_REQUEST_BYTES = 1024 * 1024
SLICE_LOCK = threading.Lock()
ACTIVE_JOBS_LOCK = threading.Lock()
ACTIVE_JOBS = set()
MAX_ACTIVE_SLICE_JOBS = 8
CANCEL_EVENTS = {}
JOB_RETENTION_SECONDS = 14 * 24 * 60 * 60

MACHINE = slicer_profiles.LEGACY_MACHINE
PROCESS_PRESETS = {
    "0.08mm Standard": "0.08mm Standard @Anycubic Kobra X 0.4 nozzle.json",
    "0.12mm High Quality": "0.12mm High Quality @Anycubic Kobra X 0.4 nozzle.json",
    "0.12mm Standard": "0.12mm Standard @Anycubic Kobra X 0.4 nozzle.json",
    "0.16mm High Quality": "0.16mm High Quality @Anycubic Kobra X 0.4 nozzle.json",
    "0.16mm Standard": "0.16mm Standard @Anycubic Kobra X 0.4 nozzle.json",
    "0.20mm High Quality": "0.20mm High Quality @Anycubic Kobra X 0.4 nozzle.json",
    "0.20mm Standard": "0.20mm Standard @Anycubic Kobra X 0.4 nozzle.json",
    "0.24mm Standard": "0.24mm Standard @Anycubic Kobra X 0.4 nozzle.json",
    "0.28mm Standard": "0.28mm Standard @Anycubic Kobra X 0.4 nozzle.json",
}
FILAMENT_PRESETS = {
    "Anycubic PLA": "Anycubic PLA @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic PLA+": "Anycubic PLA+ @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic PLA Matte": "Anycubic PLA Matte @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic PLA Silk": "Anycubic PLA Silk @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic PLA High Speed": "Anycubic PLA High Speed @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic PLA Glow": "Anycubic PLA Glow @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic PETG": "Anycubic PETG @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic PVA": "Anycubic PVA @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic TPU 95A": "Anycubic TPU 95A @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic TPU for ACE": "Anycubic TPU for ACE @Anycubic Kobra X 0.4 nozzle.json",
    "Generic PETG": "Generic PETG @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic ABS": "Anycubic ABS @Anycubic Kobra X 0.4 nozzle.json",
    "Anycubic ASA": "Anycubic ASA @Anycubic Kobra X 0.4 nozzle.json",
}

for directory in (JOBS, CONFIG):
    directory.mkdir(parents=True, exist_ok=True)

app = FastAPI(title="Kobra X Slicer API", version="0.2.0")


class NoRedirect(urllib.request.HTTPRedirectHandler):
    """Never forward authenticated requests to a redirected destination."""
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        return None


HA_HTTP = urllib.request.build_opener(NoRedirect())


def normalized_ha_url(value: str) -> str:
    """Accept an explicit trusted HA base URL or its API root, without credentials."""
    if not isinstance(value, str) or not value.strip() or any(
        not 33 <= ord(ch) <= 126 for ch in value.strip()
    ):
        raise ValueError("invalid_configured_url")
    try:
        parts = urlsplit(value.strip())
        port = parts.port
    except ValueError:
        raise ValueError("invalid_configured_url") from None
    if (parts.scheme not in ("http", "https") or not parts.hostname
            or parts.username is not None or parts.password is not None
            or parts.query or parts.fragment or "?" in value or "#" in value
            or "\\" in value
            or port == 0 or parts.netloc.endswith(":")
            or parts.path not in ("", "/", "/api", "/api/")
            or (":" not in parts.hostname and not re.fullmatch(r"[A-Za-z0-9._-]+", parts.hostname))):
        raise ValueError("invalid_configured_url")
    return urlunsplit((parts.scheme, parts.netloc, "/api/", "", ""))


def authorize(value: Optional[str]):
    """Validate the user's Home Assistant bearer token against the HA Core API.
    The token is never persisted or logged by the slicer.
    """
    if not isinstance(value, str) or not value.startswith("Bearer "):
        raise HTTPException(401, "Authentification Home Assistant requise.")
    ha_token = value[7:].strip()
    if len(ha_token) < 32 or len(ha_token) > 4096 or any(not 33 <= ord(ch) <= 126 for ch in ha_token):
        raise HTTPException(401, "Jeton Home Assistant invalide.")
    try:
        endpoint = normalized_ha_url(HA_API_URL)
    except ValueError:
        raise HTTPException(503, "Adresse Home Assistant invalide dans la configuration du slicer.")
    request = urllib.request.Request(
        endpoint,
        headers={"Authorization": "Bearer " + ha_token, "Accept": "application/json"},
        method="GET",
    )
    try:
        with HA_HTTP.open(request, timeout=4) as response:
            if response.status != 200:
                raise HTTPException(401, "Jeton Home Assistant refusé.")
    except urllib.error.HTTPError as exc:
        if exc.code in (401, 403):
            raise HTTPException(401, "Jeton Home Assistant refusé.")
        raise HTTPException(503, "Vérification Home Assistant temporairement indisponible.")
    except (urllib.error.URLError, TimeoutError, OSError):
        raise HTTPException(503, "Impossible de joindre Home Assistant pour vérifier la connexion.")


def job_folder(job_id: str) -> Path:
    if not re.fullmatch(r"[a-f0-9]{16}", job_id):
        raise HTTPException(400, "Identifiant de tâche invalide.")
    path = JOBS / job_id
    if not path.is_dir() or path.is_symlink():
        raise HTTPException(404, "Tâche introuvable.")
    # Keep recently viewed, sliced or downloaded jobs inside the retention window.
    try:
        os.utime(path, None)
    except OSError:
        pass
    return path


def release_slice_job(job_id: str):
    with ACTIVE_JOBS_LOCK:
        ACTIVE_JOBS.discard(job_id)
        CANCEL_EVENTS.pop(job_id, None)


class SliceCancelled(Exception):
    pass


def cancellation_checkpoint(event):
    if event.is_set():
        raise SliceCancelled()


@contextmanager
def cancellable_engine_lock(event):
    while not SLICE_LOCK.acquire(timeout=0.1):
        cancellation_checkpoint(event)
    try:
        cancellation_checkpoint(event)
        yield
    finally:
        SLICE_LOCK.release()


def run_slice_process(command, event, timeout=1800):
    """Own only this invocation's new session; never signal a persisted PID."""
    cancellation_checkpoint(event)
    process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                               text=True, start_new_session=True)
    deadline=time.monotonic()+timeout
    try:
        while True:
            cancellation_checkpoint(event)
            remaining=deadline-time.monotonic()
            if remaining<=0:
                raise subprocess.TimeoutExpired(command, timeout)
            try:
                stdout,stderr=process.communicate(timeout=min(remaining,0.2))
                return subprocess.CompletedProcess(command,process.returncode,stdout,stderr)
            except subprocess.TimeoutExpired:
                continue
    except BaseException:
        # The child has not been reaped while communicate was timed out. Its
        # process-group identity belongs to this invocation (including Xvfb).
        try:
            if process.returncode is None:
                os.killpg(process.pid, signal.SIGKILL)
        except ProcessLookupError:
            pass
        process.communicate()
        raise


def cancelled_metadata(meta, job_id, status):
    # No stale download or archive references. Permanent older archives stand.
    return {k:v for k,v in meta.items() if k not in (
        "gcode","gcodes","size","plate_count","statistics","archive","print_sequence_confirmed",
        "monochrome_confirmed","error","error_detail","filename")} | {
        "id":job_id,"status":status,"model_filename":meta.get("model_filename") or meta.get("filename")}


@contextmanager
def slice_guard(job_id: str):
    """Reserve this job through output/metadata finalization."""
    with ACTIVE_JOBS_LOCK:
        if job_id in ACTIVE_JOBS:
            raise HTTPException(409, "Cette tâche est déjà en cours de tranchage.")
        if len(ACTIVE_JOBS)>=MAX_ACTIVE_SLICE_JOBS:
            raise HTTPException(429,"File de tranchage pleine (8 tâches). Réessayez après une fin ou une annulation.")
        event=threading.Event()
        ACTIVE_JOBS.add(job_id)
        CANCEL_EVENTS[job_id]=event
    try:
        yield event
    finally:
        with ACTIVE_JOBS_LOCK:
            try:
                if event.is_set():
                    folder=job_folder(job_id)
                    meta=read_job_metadata(folder)
                    # Hide partial files even when filesystem cleanup fails;
                    # downloads are independently gated by the metadata status.
                    output=folder/"output"
                    if output.is_dir() and not output.is_symlink():
                        shutil.rmtree(output,ignore_errors=True)
                    write_job_metadata(folder,cancelled_metadata(meta,job_id,"cancelled"))
                    raise HTTPException(409,"Tranchage annulé.")
            finally:
                ACTIVE_JOBS.discard(job_id)
                CANCEL_EVENTS.pop(job_id,None)


def cancel_data(job_id):
    folder=job_folder(job_id)
    with ACTIVE_JOBS_LOCK:
        meta=read_job_metadata(folder)
        event=CANCEL_EVENTS.get(job_id)
        if event is not None and meta.get("status") in ("slicing","cancel_requested"):
            if not event.is_set():
                write_job_metadata(folder,cancelled_metadata(meta,job_id,"cancel_requested"))
                event.set()
            return {"id":job_id,"status":"cancel_requested"}
        if meta.get("status")=="cancelled":
            return {"id":job_id,"status":"cancelled"}
        if event is None and meta.get("status")=="cancel_requested":
            write_job_metadata(folder,cancelled_metadata(meta,job_id,"cancelled"))
            return {"id":job_id,"status":"cancelled"}
        raise HTTPException(409,"Cette tâche n’est pas en cours de tranchage.")


@app.post("/api/jobs/{job_id}/cancel")
def cancel_job(job_id:str, authorization:Optional[str]=Header(None)):
    authorize(authorization)
    return cancel_data(job_id)


def write_job_metadata(folder: Path, metadata: dict):
    """Readers see either the old or the complete new JSON, never a partial file."""
    destination = folder / "job.json"
    previous_mode = None
    try:
        previous_stat = destination.lstat()
        if stat.S_ISREG(previous_stat.st_mode):
            previous_mode = stat.S_IMODE(previous_stat.st_mode)
    except FileNotFoundError:
        pass
    temporary = folder / (".job-" + uuid.uuid4().hex + ".tmp")
    # Match the historical write_text permissions for new metadata (subject to umask).
    # If metadata already exists, preserve its mode rather than unexpectedly widening it.
    fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_EXCL,
                 previous_mode if previous_mode is not None else 0o666)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as output:
            if previous_mode is not None:
                os.fchmod(output.fileno(), previous_mode)
            json.dump(metadata, output)
        os.replace(temporary, destination)
    finally:
        temporary.unlink(missing_ok=True)


def prepare_slice_output(folder: Path) -> Path:
    """Remove prior output before a retry so an old G-code can never masquerade as a new slice."""
    output_dir = folder / "output"
    if output_dir.is_symlink() or output_dir.is_file():
        output_dir.unlink()
    elif output_dir.exists():
        shutil.rmtree(output_dir)
    output_dir.mkdir()
    return output_dir


def machine_presets(machine=MACHINE):
    return slicer_profiles.resolve(machine, MACHINE_DIR, PROCESS_DIR, FILAMENT_DIR)


def profile_status():
    presets = machine_presets()
    return {
        "machine": presets is not None,
        "process_count": len(presets.processes) if presets else 0,
        "filament_count": len(presets.filaments) if presets else 0,
        "engine": ORCA.is_file(),
    }


def prune_old_jobs():
    """Bound persistent job storage without blocking the async upload endpoint."""
    # Slicing holds this lock for up to 30 minutes. Never block FastAPI's event
    # loop while waiting for it: skip this cleanup pass and retry on next upload.
    if not SLICE_LOCK.acquire(blocking=False):
        return
    try:
        now = time.time()
        folders = []
        for folder in JOBS.iterdir():
            if folder.is_symlink() or not folder.is_dir():
                continue
            try:
                folders.append((folder.stat().st_mtime, folder))
            except OSError:
                continue
        folders.sort(key=lambda item: item[0], reverse=True)
        for modified, folder in folders:
            if now - modified > JOB_RETENTION_SECONDS:
                with ACTIVE_JOBS_LOCK:
                    if folder.name not in ACTIVE_JOBS:
                        shutil.rmtree(folder, ignore_errors=True)
    finally:
        SLICE_LOCK.release()


@app.get("/health")
def health():
    status = profile_status()
    return {
        "ok": status["engine"] and status["machine"] and status["process_count"] > 0 and status["filament_count"] > 0,
        "engine": "OrcaSlicer",
        "addon_version": ADDON_VERSION,
        "update_status": "supervisor_managed",
        "updated_at": None,
        "machine_profile": MACHINE,
        "profile_status": status,
        "capabilities": {"arrangement_option": True, "selective_plate": True, "machine_selection": True, "nozzle_selection": True, "gcode_archive": True, "confirm_same_filament_all_slots": True, "print_sequence_override": True, "color_mode": True, "slice_cancellation": True, "source_filament_profiles": True, "plate_metrics": True, "filament_preheat_profiles": True},
    }


@app.get("/debug/ha-connectivity")
def ha_connectivity():
    """Non-secret network diagnostic; never sends or returns an HA bearer token."""
    try:
        endpoint = normalized_ha_url(HA_API_URL)
        parsed = urlsplit(endpoint)
        hostname = parsed.hostname
        port = parsed.port or (443 if parsed.scheme == "https" else 80)
    except ValueError:
        return {"error": "invalid_configured_url", "api_reachable": False}
    result = {
        "target_host": hostname,
        "target_port": port,
        "dns_ok": False,
        "resolved_addresses": [],
        "tcp_ok": False,
        "api_http_status": None,
        "api_reachable": False,
        "haos_port_80_tcp_ok": False,
        "haos_port_80_http_status": None,
        "haos_port_80_api_reachable": False,
    }
    # Test the official Supervisor proxy separately. This privileged internal
    # credential is diagnostic only and is never used to authorize user tokens.
    supervisor_token = os.environ.get("SUPERVISOR_TOKEN", "").strip()
    result["supervisor_token_available"] = bool(supervisor_token)
    result["supervisor_core_api_http_status"] = None
    result["supervisor_core_api_reachable"] = False
    if supervisor_token:
        supervisor_request = urllib.request.Request(
            "http://supervisor/core/api/",
            headers={
                "Authorization": "Bearer " + supervisor_token,
                "Accept": "application/json",
            },
            method="GET",
        )
        try:
            with HA_HTTP.open(supervisor_request, timeout=4) as response:
                supervisor_status = response.status
        except urllib.error.HTTPError as exc:
            supervisor_status = exc.code
        except (urllib.error.URLError, TimeoutError, OSError):
            supervisor_status = None
        result["supervisor_core_api_http_status"] = supervisor_status
        result["supervisor_core_api_reachable"] = supervisor_status == 200

    if not hostname or parsed.scheme not in ("http", "https"):
        result["error"] = "invalid_configured_url"
        return result

    try:
        addresses = sorted({
            item[4][0] for item in socket.getaddrinfo(
                hostname, port, type=socket.SOCK_STREAM
            )
        })
        result["dns_ok"] = bool(addresses)
        result["resolved_addresses"] = addresses[:8]
    except (OSError, socket.gaierror):
        result["error"] = "dns_resolution_failed"
        return result

    try:
        with socket.create_connection((hostname, port), timeout=3):
            result["tcp_ok"] = True
    except OSError:
        result["error"] = "tcp_connection_failed"
        return result

    try:
        request = urllib.request.Request(endpoint, headers={"Accept": "application/json"}, method="GET")
        with HA_HTTP.open(request, timeout=4) as response:
            status = response.status
    except urllib.error.HTTPError as exc:
        status = exc.code
    except (urllib.error.URLError, TimeoutError, OSError):
        result["error"] = "api_request_failed"
        return result

    result["api_http_status"] = status
    # Home Assistant OS may expose Core's HTTP API on port 80.
    try:
        with socket.create_connection((hostname, 80), timeout=3):
            result["haos_port_80_tcp_ok"] = True
        port_80_host = f"[{hostname}]" if ":" in hostname else hostname
        port_80_url = f"{parsed.scheme}://{port_80_host}:80/api/"
        request_80 = urllib.request.Request(port_80_url, headers={"Accept": "application/json"}, method="GET")
        try:
            with HA_HTTP.open(request_80, timeout=4) as response:
                status_80 = response.status
        except urllib.error.HTTPError as exc:
            status_80 = exc.code
        result["haos_port_80_http_status"] = status_80
        result["haos_port_80_api_reachable"] = status_80 in (200, 401, 403)
    except (urllib.error.URLError, TimeoutError, OSError):
        pass
    # Home Assistant normally answers 401 to an unauthenticated /api/ request.
    result["api_reachable"] = status in (200, 401, 403)
    return result



def identify_printer():
    """Fail closed: the printer's HTTP /info endpoint discloses a rotating LAN token."""
    raise HTTPException(
        503,
        "Identification LAN désactivée : /info transmet un jeton LAN tournant en HTTP non chiffré. "
        "Aucune requête n'a été envoyée à l'imprimante.",
    )


@app.get("/api/printer/status")
def printer_status(authorization: Optional[str] = Header(None)):
    authorize(authorization)
    # Fail closed at the HTTP boundary. The Anycubic credential bootstrap
    # currently uses plaintext HTTP (/info -> /ctrl); MQTT TLS pinning does
    # not protect that initial exchange. Never contact the printer here.
    raise HTTPException(
        503,
        "Statut LAN désactivé : le bootstrap des identifiants Anycubic utilise HTTP non chiffré. "
        "Aucune requête n'a été envoyée à l'imprimante.",
    )


@app.get("/api/printer/identify")
def printer_identify(authorization: Optional[str] = Header(None)):
    authorize(authorization)
    return identify_printer()



@app.post("/api/printer/certificate")
async def install_printer_certificate(request: Request, authorization: Optional[str] = Header(None)):
    """Install the locally extracted Anycubic client identity after validating its certificate/key pair."""
    await run_in_threadpool(authorize, authorization)
    content_length = request.headers.get("content-length")
    if content_length:
        try:
            if int(content_length) > MAX_CERT_REQUEST_BYTES:
                raise HTTPException(413, "Requête de certificats trop volumineuse.")
        except ValueError:
            raise HTTPException(400, "En-tête Content-Length invalide.")
    body = bytearray()
    async for chunk in request.stream():
        if len(body) + len(chunk) > MAX_CERT_REQUEST_BYTES:
            raise HTTPException(413, "Requête de certificats trop volumineuse.")
        body.extend(chunk)
    try:
        payload = json.loads(body)
    except (UnicodeDecodeError, ValueError):
        raise HTTPException(400, "Corps JSON invalide.")
    if not isinstance(payload, dict):
        raise HTTPException(400, "Corps JSON invalide.")
    cert_values, key_values = payload.get("certificates"), payload.get("keys")
    if not isinstance(cert_values, list) or not isinstance(key_values, list):
        raise HTTPException(400, "Certificats et clés manquants.")
    if not 1 <= len(cert_values) <= 8 or not 1 <= len(key_values) <= 4:
        raise HTTPException(400, "Nombre de certificats ou de clés invalide.")

    def decode_blocks(values, pattern, label):
        blocks = []
        for value in values:
            if not isinstance(value, str) or len(value) > 65536:
                raise HTTPException(400, f"Bloc {label} invalide ou trop volumineux.")
            try:
                raw = base64.b64decode(value, validate=True)
                text = raw.decode("ascii").strip()
            except Exception:
                raise HTTPException(400, f"Encodage {label} invalide.")
            if not re.fullmatch(pattern, text, re.DOTALL):
                raise HTTPException(400, f"Format PEM {label} invalide.")
            blocks.append(text.strip() + "\n")
        return list(dict.fromkeys(blocks))

    certs = decode_blocks(cert_values, r"-----BEGIN CERTIFICATE-----\s*[A-Za-z0-9+/=\r\n]+?\s*-----END CERTIFICATE-----", "certificat")
    keys = decode_blocks(key_values, r"-----BEGIN (?:RSA |EC )?PRIVATE KEY-----\s*[A-Za-z0-9+/=\r\n]+?\s*-----END (?:RSA |EC )?PRIVATE KEY-----", "clé privée")
    CONFIG.mkdir(parents=True, exist_ok=True)
    temp_dir = Path(tempfile.mkdtemp(prefix="identity-", dir=str(CONFIG)))
    os.chmod(temp_dir, 0o700)
    selected = None
    try:
        cert_paths, key_paths = [], []
        for index, value in enumerate(certs):
            path = temp_dir / f"cert-{index}.pem"
            path.write_text(value, encoding="ascii")
            cert_paths.append(path)
        for index, value in enumerate(keys):
            path = temp_dir / f"key-{index}.pem"
            path.write_text(value, encoding="ascii")
            key_paths.append(path)

        for cert_path in cert_paths:
            try:
                decoded = ssl._ssl._test_decode_cert(str(cert_path))
                common_names = [
                    item[1] for group in decoded.get("subject", [])
                    for item in group if item[0] == "commonName"
                ]
            except Exception:
                continue
            if "AnycubicSlicer" not in common_names:
                continue
            for key_path in key_paths:
                context = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
                context.check_hostname = False
                context.verify_mode = ssl.CERT_NONE
                context.set_ciphers("DEFAULT:@SECLEVEL=0")
                try:
                    context.load_cert_chain(str(cert_path), str(key_path))
                    selected = (cert_path, key_path)
                    break
                except (OSError, ssl.SSLError):
                    continue
            if selected:
                break

        if not selected:
            raise HTTPException(422, "Aucune paire valide correspondant au certificat AnycubicSlicer n'a été trouvée.")

        staged = []
        for source, destination in (
            (selected[0], CONFIG / "anycubic_slicer.pem"),
            (selected[1], CONFIG / "anycubic_slicer_key.pem"),
        ):
            stage = CONFIG / (destination.name + ".new-" + uuid.uuid4().hex)
            stage.write_bytes(source.read_bytes())
            os.chmod(stage, 0o600)
            staged.append((stage, destination))
        for stage, destination in staged:
            os.replace(stage, destination)
        return {
            "ok": True,
            "certificate": "AnycubicSlicer reconnu",
            "private_key": "paire vérifiée et installée",
            "message": "Identité TLS installée localement. Aucune commande n'a été envoyée à l'imprimante."
        }
    finally:
        shutil.rmtree(temp_dir, ignore_errors=True)


@app.get("/api/profiles")
def profiles(machine: str = MACHINE, authorization: Optional[str] = Header(None)):
    authorize(authorization)
    return profiles_data(machine)


def profiles_data(machine):
    if machine not in slicer_profiles.MACHINES:
        raise HTTPException(400, "Modèle ou buse non pris en charge par le slicer FDM.")
    presets = machine_presets(machine)
    if not presets or not presets.ready or not ORCA.is_file():
        raise HTTPException(503, f"Profils de tranchage exacts indisponibles pour {machine}.")
    return {
        "machine": presets.machine,
        "machine_model": presets.model,
        "nozzle": presets.nozzle,
        "layer_height_min": presets.layer_height_min,
        "layer_height_max": presets.layer_height_max,
        "bed_temperature_max": slicer_profiles.bed_temperature_max(presets.model),
        "machine_selection": True,
        "gcode_archive": True,
        "confirm_same_filament_all_slots": True,
        "print_sequence_override": True,
        "color_mode": True, "slice_cancellation": True, "source_filament_profiles": True, "plate_metrics": True,
        "filament_preheat_profiles": slicer_profiles.filament_preheat_profiles(presets),
        "processes": list(presets.processes),
        "filaments": list(presets.filaments),
        "default_process": presets.default_process,
        "default_filament": presets.default_filament,
        "status": {"machine": True, "engine": True, "process_count": len(presets.processes),
                   "filament_count": len(presets.filaments)},
    }


@app.get("/api/machines")
def machines(authorization: Optional[str] = Header(None)):
    authorize(authorization)
    return machines_data()


def machines_data():
    available = []
    if ORCA.is_file():
        process_index = slicer_profiles.preset_index(PROCESS_DIR, "process")
        filament_index = slicer_profiles.preset_index(FILAMENT_DIR, "filament")
        for machine, model in slicer_profiles.MACHINES.items():
            presets = slicer_profiles.resolve(machine, MACHINE_DIR, PROCESS_DIR, FILAMENT_DIR, process_index, filament_index)
            if presets and presets.ready:
                available.append({"machine": machine, "model": model, "nozzle": presets.nozzle,
                                  "layer_height_min": presets.layer_height_min, "layer_height_max": presets.layer_height_max,
                                  "bed_temperature_max": slicer_profiles.bed_temperature_max(presets.model),
                                  "process_count": len(presets.processes), "filament_count": len(presets.filaments)})
    return {"machine_selection": True, "machines": available}


@app.post("/api/models")
async def upload_model(file: UploadFile = File(...), authorization: Optional[str] = Header(None)):
    await run_in_threadpool(authorize, authorization)
    return await upload_data(file)


async def upload_data(file):
    filename = Path(file.filename or "model.stl").name
    suffix = Path(filename).suffix.lower()
    if suffix not in (".stl", ".3mf"):
        raise HTTPException(415, "Formats acceptés : STL et 3MF.")
    await run_in_threadpool(prune_old_jobs)
    job_id = uuid.uuid4().hex[:16]
    folder = JOBS / job_id
    folder.mkdir(parents=True, exist_ok=False)
    target = folder / ("model" + suffix)
    size = 0
    try:
        with target.open("wb") as output:
            while chunk := await file.read(1024 * 1024):
                size += len(chunk)
                if size > MAX_UPLOAD_MB * 1024 * 1024:
                    raise HTTPException(413, f"Fichier supérieur à {MAX_UPLOAD_MB} Mo.")
                output.write(chunk)
        if size == 0:
            raise HTTPException(422, "Le fichier STL ou 3MF est vide.")
        write_job_metadata(folder, {
            "id": job_id, "filename": filename, "size": size, "status": "uploaded"
        })
    except BaseException:
        shutil.rmtree(folder, ignore_errors=True)
        raise
    return {"job_id": job_id, "filename": filename, "size": size, "status": "uploaded"}


@app.post("/api/jobs/{job_id}/slice")
def slice_model(job_id: str, options: dict, authorization: Optional[str] = Header(None)):
    authorize(authorization)
    return slice_data(job_id, options)


def filament_slots_data(job_id):
    folder = job_folder(job_id)
    candidates = [p for p in folder.iterdir() if p.suffix.lower() in (".stl", ".3mf")]
    if len(candidates) != 1 or candidates[0].is_symlink() or not candidates[0].is_file():
        raise HTTPException(400, "Modèle absent ou ambigu.")
    try:
        return project_filaments.inspect(candidates[0])
    except project_filaments.ProjectError as exc:
        raise HTTPException(422, str(exc)) from None
    except OSError:
        raise HTTPException(422, "Impossible de lire les emplacements filament.") from None


@app.get("/api/jobs/{job_id}/filament-slots")
def filament_slots(job_id: str, authorization: Optional[str] = Header(None)):
    authorize(authorization)
    return filament_slots_data(job_id)


def sequence_data(job_id):
    folder=job_folder(job_id)
    candidates=[p for p in folder.iterdir() if p.suffix.lower() in (".stl",".3mf")]
    if len(candidates)!=1 or candidates[0].is_symlink() or not candidates[0].is_file():
        raise HTTPException(400,"Modèle absent ou ambigu.")
    try:
        return project_sequence.inspect(candidates[0]).info()
    except project_sequence.SequenceError as exc:
        raise HTTPException(422,str(exc)) from None


@app.get("/api/jobs/{job_id}/print-sequence")
def get_print_sequence(job_id: str, authorization: Optional[str] = Header(None)):
    authorize(authorization)
    return sequence_data(job_id)


def slice_data(job_id, options):
    folder = job_folder(job_id)
    machine = options.get("machine", MACHINE)
    if not isinstance(machine, str) or machine not in slicer_profiles.MACHINES:
        raise HTTPException(400, "Modèle ou buse non pris en charge par le slicer FDM.")
    if "nozzle" in options and options["nozzle"] != slicer_profiles.MACHINE_NOZZLES[machine]:
        raise HTTPException(400, "La buse demandée ne correspond pas au profil machine exact.")
    for key in ("process", "filament", "infill_pattern", "support_type", "support_style"):
        if key in options and not isinstance(options[key], str):
            raise HTTPException(400, f"Le paramètre « {key} » doit être une chaîne de caractères.")
    layer_height = options.get("layer_height")
    infill_pattern = options.get("infill_pattern", "gyroid")
    speed_percent = options.get("speed_percent", 100)
    nozzle_temperature = options.get("nozzle_temperature")
    bed_temperature = options.get("bed_temperature")
    supports = options.get("supports", False)
    arrange = options.get("arrange", True)
    archive_gcode = options.get("archive_gcode", False)
    if not isinstance(archive_gcode, bool):
        raise HTTPException(400, "L’option d’archivage doit être booléenne.")
    if not isinstance(arrange, bool):
        raise HTTPException(400, "L’option de disposition doit être booléenne.")
    support_type = options.get("support_type", "normal(auto)")
    support_style = options.get("support_style", "default")
    support_on_bed = options.get("support_on_build_plate_only", False)
    try:
        integer_options = ("infill", "plate", "wall_loops", "top_shell_layers",
                           "bottom_shell_layers", "support_threshold_angle")
        if any(key in options and (isinstance(options[key], bool) or not isinstance(options[key], int))
               for key in integer_options):
            raise ValueError("integer option has an invalid type")
        spacing_value = options.get("support_base_pattern_spacing", 2.5)
        if isinstance(spacing_value, bool):
            raise ValueError("boolean support spacing is invalid")
        infill = int(options.get("infill", 15))
        plate = int(options.get("plate", 0))
        wall_loops = int(options.get("wall_loops", 2))
        top_layers = int(options.get("top_shell_layers", 5))
        bottom_layers = int(options.get("bottom_shell_layers", 4))
        support_angle = int(options.get("support_threshold_angle", 30))
        support_spacing = float(spacing_value)
    except (TypeError, ValueError, OverflowError):
        raise HTTPException(400, "Un ou plusieurs paramètres numériques sont invalides.")
    if not isinstance(supports, bool) or not isinstance(support_on_bed, bool):
        raise HTTPException(400, "Les options de supports doivent être booléennes.")
    if support_type not in {"normal(auto)", "tree(auto)"}:
        raise HTTPException(400, "Type de support invalide.")
    if support_style not in {"default", "grid", "snug", "organic", "tree_slim", "tree_strong", "tree_hybrid"}:
        raise HTTPException(400, "Style de support invalide.")
    if not 0 <= support_angle <= 90 or not math.isfinite(support_spacing) or not 0.5 <= support_spacing <= 10:
        raise HTTPException(400, "Angle ou espacement des supports invalide.")
    if not 0 <= infill <= 100 or not 0 <= plate <= 99:
        raise HTTPException(400, "Paramètres de tranchage invalides.")
    if layer_height is not None:
        try:
            if isinstance(layer_height, bool) or not isinstance(layer_height, (int, float)) or not math.isfinite(float(layer_height)):
                raise ValueError()
        except (ValueError, OverflowError):
            raise HTTPException(400, "Hauteur de couche invalide.") from None
    if infill_pattern not in {"rectilinear", "grid", "triangles", "stars", "cubic", "gyroid", "honeycomb", "3dhoneycomb", "adaptivecubic", "lightning"}:
        raise HTTPException(400, "Motif de remplissage invalide.")
    if not 1 <= wall_loops <= 10 or not 0 <= top_layers <= 20 or not 0 <= bottom_layers <= 20:
        raise HTTPException(400, "Nombre de parois ou de couches supérieur/inférieur invalide.")
    if isinstance(speed_percent, bool) or not isinstance(speed_percent, int) or not 50 <= speed_percent <= 200:
        raise HTTPException(400, "Facteur de vitesse invalide (50 à 200 %).")
    if nozzle_temperature is not None and (isinstance(nozzle_temperature, bool) or not isinstance(nozzle_temperature, int) or not 180 <= nozzle_temperature <= 280):
        raise HTTPException(400, "Température de buse invalide (180 à 280 °C).")
    # Manufacturer specifies a 100 °C maximum hotbed for Kobra X and Kobra 4.
    bed_limit = slicer_profiles.bed_temperature_max(slicer_profiles.MACHINES[machine])
    if bed_temperature is not None and (isinstance(bed_temperature, bool) or not isinstance(bed_temperature, int) or not 0 <= bed_temperature <= bed_limit):
        raise HTTPException(400, f"Température de plateau invalide (0 à {bed_limit} °C).")

    presets = machine_presets(machine)
    if not presets or not presets.ready or not ORCA.is_file():
        raise HTTPException(503, f"Profils de qualité, filament ou moteur indisponibles pour {machine}.")
    if layer_height is not None and not presets.layer_height_min <= float(layer_height) <= presets.layer_height_max:
        raise HTTPException(400, f"Hauteur de couche manuelle pour cette buse : {presets.layer_height_min:g} à {presets.layer_height_max:g} mm.")
    process_name = options.get("process", presets.default_process)
    filament_name = options.get("filament", presets.default_filament)
    if process_name not in presets.processes:
        raise HTTPException(400, f"Profil de qualité indisponible pour {machine}.")
    if filament_name not in presets.filaments:
        raise HTTPException(400, f"Profil filament indisponible pour {machine}.")

    models = [p for p in folder.iterdir() if p.suffix.lower() in (".stl", ".3mf")]
    if len(models) != 1 or models[0].is_symlink() or not models[0].is_file():
        raise HTTPException(400, "Le fichier modèle est absent ou ambigu.")
    if models[0].stat().st_size == 0:
        raise HTTPException(422, "Le fichier modèle est vide.")

    print_sequence = options.get("print_sequence", project_sequence.MODE_PROJECT)
    if not isinstance(print_sequence,str) or print_sequence not in (project_sequence.MODE_PROJECT,project_sequence.MODE_LAYER):
        raise HTTPException(400,"Ordre d’impression invalide. Choisissez le projet ou le mode par couche.")
    try:
        sequence_plan=project_sequence.inspect(models[0])
        if print_sequence==project_sequence.MODE_LAYER:
            sequence_plan.targets(plate)
    except project_sequence.SequenceError as exc:
        raise HTTPException(422,str(exc)) from None

    color_mode=options.get("color_mode",project_color.KEEP)
    if not isinstance(color_mode,str) or color_mode not in (project_color.KEEP,project_color.MONO):
        raise HTTPException(400,"Mode de couleurs invalide. Conservez les couleurs ou choisissez monocouleur.")
    confirmation = options.get("confirm_same_filament_all_slots", False)
    if not isinstance(confirmation, bool):
        raise HTTPException(400, "La confirmation des emplacements filament doit être booléenne.")
    try:
        project = project_filaments.inspect(models[0])
    except (OSError, project_filaments.ProjectError) as exc:
        message = str(exc) if isinstance(exc, project_filaments.ProjectError) else "Impossible de lire les emplacements filament."
        raise HTTPException(422, message) from None
    source_slot_count,source_colors=project["count"],project["colors"]
    slot_count,colors=(1,[]) if color_mode==project_color.MONO else (source_slot_count,source_colors)
    if slot_count > 1:
        if not confirmation:
            raise HTTPException(400, f"Ce projet 3MF contient {slot_count} emplacements filament. Confirmez dans le module web l’application du profil choisi à tous les emplacements, couleurs conservées.")
        # Multi-slot output is presently validated for Kobra X only; no inferred
        # physical capacity or printer compatibility for other models.
        if machine != slicer_profiles.LEGACY_MACHINE:
            raise HTTPException(400, "Le tranchage multi-emplacements est actuellement validé uniquement pour Kobra X avec buse 0,4 mm. Aucun G-code approximatif n’est généré.")

    with slice_guard(job_id) as cancel_event:
        # Preserve the original upload name across retries for readable archive names.
        try:
            previous = read_job_metadata(folder)
            model_name = previous.get("model_filename") or (
                previous.get("filename") if previous.get("status") == "uploaded" else None
            )
            if not isinstance(model_name, str):
                model_name = models[0].name
        except HTTPException:
            model_name = models[0].name
        output_dir = folder / "output"
        identity_metadata = {
            "id": job_id, "model_filename": model_name, "machine": machine, "machine_model": presets.model, "nozzle": presets.nozzle,
            "process": process_name, "filament": filament_name,
            "filament_slot_count": slot_count, "filament_colors": colors,
            "print_sequence_requested": print_sequence, "project_print_sequence": sequence_plan.info(),
            "color_mode":color_mode,"source_filament_slot_count":source_slot_count,"source_filament_colors":source_colors,
        }
        def record_error(code, explanation):
            with ACTIVE_JOBS_LOCK:
                if not cancel_event.is_set():
                    write_job_metadata(folder, {**identity_metadata, "status":"error", "error":code, "error_detail":explanation})
        with ACTIVE_JOBS_LOCK:
            write_job_metadata(folder, {**identity_metadata, "status":"slicing"})
        # Freeze the official settings, resolving inherited defaults locally.
        # Extra per-job overrides never mutate the shared profile bundle.
        machine_file = folder / "slice-machine.json"
        process_file = folder / "slice-process.json"
        # Every slot explicitly receives the exact preset; a repeated filename
        # is deliberately listed once per slot, never empty/default or Generic PLA.
        filament_file = folder / "slice-filament.json"
        data_dir = CONFIG / "orca-user"
        process_settings = {}
        filament_settings = {}
        rewritten_plates=[]

        command = [
            "xvfb-run", "-a", str(ORCA), str(models[0]),
            "--slice", str(plate),
            "--outputdir", str(output_dir),
            "--datadir", str(data_dir),
            "--load-settings", ";".join((str(process_file), str(machine_file))),
            "--load-filaments", ";".join([str(filament_file)] * slot_count),
            *([f"--filament-colour={';'.join(colors)}"] if slot_count > 1 else []),
            *(["--print-sequence=by layer"] if print_sequence==project_sequence.MODE_LAYER else []),
            "--load-defaultfila",
            "--allow-newer-file",
            "--arrange", "1" if arrange else "0",
            *(["--ensure-on-bed"] if arrange else []),
            f"--sparse-infill-density={infill}%",
            f"--enable-support={1 if supports else 0}",
            f"--support-type={support_type}",
            f"--support-style={support_style}",
            f"--support-threshold-angle={support_angle}",
            f"--support-on-build-plate-only={1 if support_on_bed else 0}",
            f"--support-base-pattern-spacing={support_spacing:g}",
            "--export-statistics",
        ]
        try:
            with cancellable_engine_lock(cancel_event):
                try:
                    output_dir = prepare_slice_output(folder)
                    machine_settings = slicer_profiles.prepared_machine(presets.machine_file)
                    process_settings = slicer_profiles.flatten_preset(presets.processes[process_name])
                    # The explicit layer mode overrides global process settings.
                    # Otherwise preserve a valid user-authored project order.
                    if print_sequence==project_sequence.MODE_LAYER:
                        process_settings["print_sequence"]=project_sequence.MODE_LAYER
                    elif sequence_plan.global_sequence is not None:
                        process_settings["print_sequence"]=sequence_plan.global_sequence
                    if color_mode==project_color.MONO and source_slot_count>1:
                        for key in project_color.INDEX_KEYS & process_settings.keys():
                            process_settings[key]=project_color.remap_index(process_settings[key],source_slot_count)
                    filament_settings = slicer_profiles.prepared_filament(presets.filaments[filament_name])
                    if presets.model in ("Anycubic Kobra X", "Anycubic Kobra 4"):
                        # Both target machines ship with textured PEI. Preserve any
                        # user's explicit bed temperature override below.
                        process_settings["curr_bed_type"] = "Textured PEI Plate"
                    process_settings.update({
                        "sparse_infill_pattern": infill_pattern,
                        "wall_loops": str(wall_loops),
                        "top_shell_layers": str(top_layers),
                        "bottom_shell_layers": str(bottom_layers),
                    })
                    if layer_height is not None:
                        process_settings["layer_height"] = str(float(layer_height))
                    speed_keys = (
                        "outer_wall_speed", "inner_wall_speed", "sparse_infill_speed",
                        "internal_solid_infill_speed", "top_surface_speed", "travel_speed",
                        "initial_layer_speed", "bridge_speed", "overhang_speed",
                    )
                    for key in speed_keys:
                        if key not in process_settings:
                            continue
                        try:
                            original_speed = float(process_settings[key])
                        except (TypeError, ValueError):
                            continue
                        scaled_speed = round(original_speed * speed_percent / 100.0, 2)
                        process_settings[key] = str(scaled_speed) if isinstance(process_settings[key], str) else scaled_speed
                    if nozzle_temperature is not None:
                        for key in ("nozzle_temperature", "nozzle_temperature_initial_layer"):
                            if key in filament_settings:
                                filament_settings[key] = [str(nozzle_temperature)]
                    if bed_temperature is not None:
                        bed_keys = (
                            "hot_plate_temp", "hot_plate_temp_initial_layer",
                            "textured_plate_temp", "textured_plate_temp_initial_layer",
                            "cool_plate_temp", "cool_plate_temp_initial_layer",
                            "eng_plate_temp", "eng_plate_temp_initial_layer",
                            "supertack_plate_temp", "supertack_plate_temp_initial_layer",
                        )
                        for key in bed_keys:
                            if key in filament_settings:
                                filament_settings[key] = [str(bed_temperature)]
                    machine_file.write_text(json.dumps(machine_settings))
                    process_file.write_text(json.dumps(process_settings))
                    filament_file.write_text(json.dumps(filament_settings))
                    with project_sequence.prepare(models[0],sequence_plan,plate,print_sequence,folder) as (sequence_input,rewritten_plates):
                        with project_color.prepare(sequence_input,source_slot_count,color_mode,filament_settings,folder,machine_settings,process_settings,checkpoint=lambda:cancellation_checkpoint(cancel_event)) as slice_input:
                            command[3]=str(slice_input)
                            result = run_slice_process(command,event=cancel_event)
                finally:
                    for temporary in (machine_file, process_file, filament_file):
                        temporary.unlink(missing_ok=True)
        except SliceCancelled:
            raise HTTPException(409,"Tranchage annulé.") from None
        except subprocess.TimeoutExpired:
            record_error("timeout", "Tranchage interrompu après 30 minutes.")
            raise HTTPException(504, "Tranchage interrompu après 30 minutes.")
        except project_color.ColorError as exc:
            record_error("color_preparation",str(exc))
            raise HTTPException(422,str(exc)) from None
        except project_sequence.SequenceError as exc:
            record_error("sequence_preparation",str(exc))
            raise HTTPException(422,str(exc)) from None
        except (OSError, ValueError) as exc:
            record_error("engine_preparation", "Impossible de préparer ou démarrer OrcaSlicer.")
            raise HTTPException(503, "Impossible de préparer ou démarrer OrcaSlicer.") from None
        cancellation_checkpoint(cancel_event)
        log = (result.stdout + "\n" + result.stderr)[-16000:]
        (folder / "slice.log").write_text(log)

        if result.returncode != 0:
            collision=project_sequence.collision_error(output_dir,log,result.returncode)
            if collision:
                code,message=collision
                if code=="sequential_collision" and print_sequence==project_sequence.MODE_LAYER:
                    message="OrcaSlicer signale encore une collision malgré le mode par couche demandé. Vérifiez ou espacez les pièces dans OrcaSlicer. Aucun contrôle de collision n’est désactivé."
                record_error(code,message)
                raise HTTPException(422,message)
            record_error("engine_failed", "OrcaSlicer a échoué. Consultez le journal local du module.")
            raise HTTPException(500, "OrcaSlicer a échoué. Consultez le journal local du module.")

        gcode_files = sorted(
            output_dir.glob("*.gcode"),
            key=lambda path: (
                int(re.search(r"plate[_-]?(\d+)", path.stem, re.IGNORECASE).group(1))
                if re.search(r"plate[_-]?(\d+)", path.stem, re.IGNORECASE) else 0,
                path.name.lower(),
            ),
        )
        if not gcode_files:
            record_error("no_gcode", "OrcaSlicer n’a généré aucun G-code.")
            raise HTTPException(500, "OrcaSlicer n'a généré aucun G-code. Consultez le journal.")
        gcodes = []
        seen_plates = set()
        for index, gcode_file in enumerate(gcode_files, start=1):
            match = re.search(r"plate[_-]?(\d+)", gcode_file.stem, re.IGNORECASE)
            plate_number = int(match.group(1)) if match else (plate if plate and len(gcode_files) == 1 else index)
            if (gcode_file.is_symlink() or not gcode_file.is_file()
                    or gcode_file.stat().st_size == 0 or not 1 <= plate_number <= 99
                    or plate_number in seen_plates):
                record_error("invalid_gcode", "G-code vide, invalide ou numéro de plateau ambigu.")
                raise HTTPException(500, "G-code vide, invalide ou numéro de plateau ambigu.")
            seen_plates.add(plate_number)
            gcodes.append({
                "plate": plate_number,
                "filename": gcode_file.name,
                "size": gcode_file.stat().st_size,
                **plate_metrics.read_metrics(gcode_file),
            })
        if plate and seen_plates != {plate}:
            record_error("unexpected_plate", "OrcaSlicer n’a pas produit exclusivement le plateau demandé.")
            raise HTTPException(500, "OrcaSlicer n’a pas produit exclusivement le plateau demandé.")
        if print_sequence==project_sequence.MODE_LAYER:
            targets=sequence_plan.targets(plate)
            known={p.number for p in targets}
            expected={p.number for p in targets if p.instances}
            if (known and not seen_plates<=known) or not expected<=seen_plates:
                message="Le G-code ne confirme pas tous les plateaux ciblés."
                record_error("unexpected_plate",message)
                raise HTTPException(500,message)
            if any(not project_sequence.gcode_confirms_layer(path) for path in gcode_files):
                message="OrcaSlicer n’a pas confirmé le tranchage par couche. Aucun G-code n’est disponible."
                record_error("sequence_mismatch",message)
                raise HTTPException(500,message)
        if any(not slicer_profiles.gcode_matches_selection(
                path, machine, presets.model, process_settings["name"], [filament_settings["name"]] * slot_count, colors if slot_count > 1 else None)
                for path in gcode_files):
            record_error("profile_mismatch", "Le G-code ne confirme pas exactement la machine, la buse, la qualité, chaque filament ou ses couleurs.")
            raise HTTPException(500, "Le G-code ne confirme pas exactement la machine, la buse, la qualité, chaque filament ou ses couleurs.")
        if color_mode==project_color.MONO and source_slot_count>1 and any(not project_color.gcode_confirms_mono(path) for path in gcode_files):
            message="Le G-code ne confirme pas une impression monocouleur avec un seul profil et un seul outil. Aucun G-code n’est disponible."
            record_error("color_mismatch",message)
            raise HTTPException(500,message)
        gcode = gcode_files[0]
        stats = {}
        stats_file = next(iter(output_dir.glob("*statistics*.json")), None)
        if stats_file:
            try:
                stats = json.loads(stats_file.read_text())
            except (ValueError, OSError):
                pass
        meta = {
            "id": job_id, "status": "sliced", "filename": gcode.name, "model_filename": model_name,
            "gcode": gcode.name, "size": gcode.stat().st_size,
            "gcodes": gcodes, "plate_count": len(gcodes),
            "requested_plate": plate, "arrange": arrange,
            "print_sequence_requested": print_sequence,
            "project_print_sequence": sequence_plan.info(),
            "print_sequence_confirmed": project_sequence.MODE_LAYER if print_sequence==project_sequence.MODE_LAYER else None,
            "print_sequence_rewritten_plates": rewritten_plates,
            "machine": machine, "machine_model": presets.model, "nozzle": presets.nozzle,
            "process": process_name, "filament": filament_name,
            "process_preset": process_settings["name"], "filament_preset": filament_settings["name"],
            "filament_slot_count": slot_count, "filament_presets": [filament_settings["name"]] * slot_count,
            "filament_colors": colors,
            "color_mode":color_mode,"source_filament_slot_count":source_slot_count,"source_filament_colors":source_colors,
            "monochrome_confirmed":color_mode==project_color.MONO and source_slot_count>1,
            "infill": infill, "layer_height": layer_height, "infill_pattern": infill_pattern,
            "wall_loops": wall_loops, "top_shell_layers": top_layers, "bottom_shell_layers": bottom_layers,
            "speed_percent": speed_percent,
            "nozzle_temperature": nozzle_temperature,
            "bed_temperature": bed_temperature,
            "applied_filament_settings": {
                key: filament_settings.get(key) for key in (
                    "nozzle_temperature", "nozzle_temperature_initial_layer",
                    "hot_plate_temp", "textured_plate_temp", "cool_plate_temp",
                ) if key in filament_settings
            },
            "applied_process_settings": {
                key: process_settings.get(key) for key in (
                    "sparse_infill_pattern", "outer_wall_speed", "inner_wall_speed",
                    "sparse_infill_speed", "internal_solid_infill_speed",
                    "top_surface_speed", "travel_speed", "initial_layer_speed", "bridge_speed",
                ) if key in process_settings
            },
            "supports": supports, "support_type": support_type,
            "support_style": support_style, "support_threshold_angle": support_angle,
            "support_on_build_plate_only": support_on_bed,
            "support_base_pattern_spacing": support_spacing, "statistics": stats,
        }
        # Final publication and the archive transaction are linearized with
        # cancellation: after successful commit, cancel returns terminal conflict.
        with ACTIVE_JOBS_LOCK:
            cancellation_checkpoint(cancel_event)
            if archive_gcode:
                with gcode_archive.archive(ROOT, output_dir, job_id, Path(model_name).stem, gcodes) as archive_result:
                    meta["archive"] = archive_result
                    write_job_metadata(folder, meta)
            else:
                meta["archive"] = gcode_archive.result("disabled")
                write_job_metadata(folder, meta)
        return meta



def read_job_metadata(folder: Path):
    metadata_file = folder / "job.json"
    if metadata_file.is_symlink() or not metadata_file.is_file():
        raise HTTPException(409, "Les métadonnées de cette tâche sont absentes ou invalides.")
    try:
        meta = json.loads(metadata_file.read_text(encoding="utf-8"))
    except (OSError, UnicodeDecodeError, ValueError):
        raise HTTPException(409, "Les métadonnées de cette tâche sont absentes ou illisibles.")
    if not isinstance(meta, dict):
        raise HTTPException(409, "Les métadonnées de cette tâche sont invalides.")
    return meta


@app.get("/api/jobs/{job_id}")
def get_job(job_id: str, authorization: Optional[str] = Header(None)):
    authorize(authorization)
    return job_data(job_id)


def job_data(job_id):
    folder=job_folder(job_id)
    with ACTIVE_JOBS_LOCK:
        meta=read_job_metadata(folder)
        if job_id not in ACTIVE_JOBS:
            if meta.get("status")=="cancel_requested":
                meta=cancelled_metadata(meta,job_id,"cancelled")
                write_job_metadata(folder,meta)
            elif meta.get("status")=="slicing":
                return {**meta,"status":"interrupted"}
        return meta


@app.get("/api/jobs/{job_id}/gcode")
def download_gcode(job_id: str, authorization: Optional[str] = Header(None), plate: Optional[int] = None):
    authorize(authorization)
    return gcode_data(job_id, plate)


def gcode_data(job_id, plate=None):
    folder = job_folder(job_id)
    meta = read_job_metadata(folder)
    if meta.get("status") != "sliced":
        raise HTTPException(409, "Cette tâche n'est pas tranchée.")
    filename = meta.get("gcode")
    if plate is not None:
        if plate < 1 or plate > 99:
            raise HTTPException(400, "Numéro de plateau invalide.")
        entries = meta.get("gcodes", [])
        if not isinstance(entries, list):
            raise HTTPException(409, "Les métadonnées des plateaux sont invalides.")
        selected = next((entry for entry in entries if isinstance(entry, dict) and entry.get("plate") == plate), None)
        if selected is None:
            raise HTTPException(404, "Aucun G-code n'est disponible pour ce plateau.")
        filename = selected.get("filename")
    if not isinstance(filename, str) or Path(filename).name != filename or not filename.lower().endswith(".gcode"):
        raise HTTPException(409, "Le nom du G-code enregistré est invalide.")
    output_dir = folder / "output"
    path = output_dir / filename
    try:
        if output_dir.is_symlink() or not output_dir.is_dir() or path.is_symlink() or not path.is_file() or path.resolve().parent != output_dir.resolve():
            raise HTTPException(404, "G-code introuvable.")
    except OSError:
        raise HTTPException(404, "G-code introuvable.")
    if path.stat().st_size == 0:
        raise HTTPException(409, "Le G-code enregistré est vide.")
    return FileResponse(path, filename=filename, media_type="application/octet-stream")


# Only this allowlisted router exposes the web workspace; the Android API keeps its bearer checks.
import web_ui
web_ui.register(app, __import__(__name__))
