"""Private Home Assistant Ingress workspace; no access via the direct LAN API."""
import os
import re
import stat
import socket
import ipaddress
import shutil
import model_preview
import gcode_preview
import printer_overview
from pathlib import Path
from fastapi import APIRouter, Depends, File, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, StreamingResponse
from urllib.parse import quote

WEB = Path(__file__).with_name("web")
def resolve_supervisor_peer():
    """Supervisor installs the internal supervisor hostname, including host-network apps.
    Pin the single private IPv4 address at process start; never trust request headers or
    caller-provided DNS names. If lookup is ambiguous/unavailable, deny Ingress access.
    https://contributors.home-assistant.io/apps/guides/communication/
    """
    try:
        hosts = {entry[4][0] for entry in socket.getaddrinfo("supervisor", 80, socket.AF_INET, socket.SOCK_STREAM)}
        if len(hosts) != 1:
            return None
        address = ipaddress.IPv4Address(next(iter(hosts)))
        # Require a normal private unicast address. Never accept loopback from a local caller.
        if (not address.is_private or address.is_loopback or address.is_unspecified
                or address.is_link_local or address.is_reserved or address.is_multicast):
            return None
        return str(address)
    except (OSError, ValueError):
        return None


SUPERVISOR_IP = resolve_supervisor_peer()
INGRESS = re.compile(r"/api/hassio_ingress/[A-Za-z0-9_-]{16,256}/?")
ARCHIVE_DIR = re.compile(r"[0-9]{8}-[0-9]{6}Z-[A-Za-z0-9_-]+-[a-f0-9]{16}-[a-f0-9]{32}")
ARCHIVE_FILE = re.compile(r"[A-Za-z0-9_-]+-plateau-[0-9]{2}\.gcode")
FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC
HEADERS = {
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "Referrer-Policy": "no-referrer",
    "Content-Security-Policy": "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; img-src 'self' data:; base-uri 'self'; form-action 'self'; frame-ancestors 'self'",
}
PAGE_SIZE = 50


def ingress_access(request: Request):
    # Uvicorn explicitly disables proxy-header rewriting. Forwarded IPs are untrusted.
    if SUPERVISOR_IP is None or not request.client or request.client.host != SUPERVISOR_IP:
        raise HTTPException(403, "Interface disponible uniquement via Home Assistant.")
    user = request.headers.get("x-remote-user-id", "")
    groups = request.headers.get("x-remote-user-groups", "").split(",")
    path = request.headers.get("x-ingress-path", "")
    if not re.fullmatch(r"[a-fA-F0-9]{32}", user) or "system-admin" not in groups or not INGRESS.fullmatch(path):
        raise HTTPException(403, "Session administrateur Home Assistant requise.")
    if request.method not in ("GET", "HEAD") and request.headers.get("x-any-control") != "1":
        raise HTTPException(403, "Requête web non autorisée.")
    return path.rstrip("/") + "/"


def asset(name):
    media = {"style.css": "text/css", "app.js": "text/javascript", "transfer.js": "text/javascript", "model-preview.js": "text/javascript", "gcode-preview.js": "text/javascript"}.get(name)
    if name in printer_overview.IMAGES.values():
        media = "image/webp"
    if not media:
        raise HTTPException(404)
    return FileResponse(WEB / name, media_type=media, headers=HEADERS)


def archive_entries(root, offset):
    """Only enumerate committed, regular archive files; never follow links."""
    rows = []
    afd = None
    try:
        rfd = os.open(root, FLAGS)
        try:
            afd = os.open("archives", FLAGS, dir_fd=rfd)
        finally:
            os.close(rfd)
        with os.scandir(afd) as entries:
            directories = sorted((e.name for e in entries if ARCHIVE_DIR.fullmatch(e.name) and e.is_dir(follow_symlinks=False)), reverse=True)
        for directory in directories[offset:offset + PAGE_SIZE]:
            fd = None
            try:
                fd = os.open(directory, FLAGS, dir_fd=afd)
                with os.scandir(fd) as entries:
                    files = [{"filename": e.name, "size": e.stat(follow_symlinks=False).st_size}
                             for e in entries if ARCHIVE_FILE.fullmatch(e.name) and e.is_file(follow_symlinks=False)]
                rows.append({"name": directory, "files": sorted(files, key=lambda x: x["filename"])})
            except OSError:
                continue
            finally:
                if fd is not None:
                    os.close(fd)
        return {"items": rows, "total": len(directories)}
    except FileNotFoundError:
        return {"items": [], "total": 0}
    except OSError:
        raise HTTPException(503, "Dossier d’archives inaccessible ou non valide.") from None
    finally:
        if afd is not None:
            os.close(afd)


def open_archive_file(root, directory, filename):
    if not ARCHIVE_DIR.fullmatch(directory) or not ARCHIVE_FILE.fullmatch(filename):
        raise HTTPException(404, "Archive introuvable.")
    fds = []
    handle = None
    try:
        fds.append(os.open(root, FLAGS))
        fds.append(os.open("archives", FLAGS, dir_fd=fds[-1]))
        fds.append(os.open(directory, FLAGS, dir_fd=fds[-1]))
        handle = os.open(filename, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC, dir_fd=fds[-1])
        info = os.fstat(handle)
        if not stat.S_ISREG(info.st_mode) or info.st_size <= 0:
            raise OSError("not a nonempty regular file")
        file = os.fdopen(handle, "rb")
        handle = None
    except OSError:
        raise HTTPException(404, "Archive introuvable.") from None
    finally:
        if handle is not None:
            os.close(handle)
        for fd in reversed(fds):
            os.close(fd)

    return file, info


def archive_download(root, directory, filename):
    file, info = open_archive_file(root, directory, filename)

    def chunks():
        with file:
            while data := file.read(1024 * 1024):
                yield data
    return StreamingResponse(chunks(), media_type="application/octet-stream", headers={
        **HEADERS, "Content-Length": str(info.st_size),
        "Content-Disposition": "attachment; filename*=UTF-8''" + quote(filename, safe=""),
    })


def job_preview(backend, job_id, plate):
    # Reuse the current metadata's exact plate resolution, then open a regular
    # file with directory descriptors. Never read arbitrary user paths.
    fds=[]
    handle=None
    try:
        with backend.ACTIVE_JOBS_LOCK:
            if job_id in backend.ACTIVE_JOBS:
                raise HTTPException(409, "Cette tâche est en cours de tranchage.")
            response=backend.gcode_data(job_id, plate)
            path=Path(response.path)
            fds.append(os.open(backend.JOBS, FLAGS))
            fds.append(os.open(job_id, FLAGS, dir_fd=fds[-1]))
            meta_before=os.stat("job.json",dir_fd=fds[-1],follow_symlinks=False)
            fds.append(os.open("output", FLAGS, dir_fd=fds[-1]))
            handle=os.open(path.name,os.O_RDONLY|os.O_NOFOLLOW|os.O_NONBLOCK|os.O_CLOEXEC,dir_fd=fds[-1])
        with os.fdopen(handle,"rb") as file:
            handle=None
            result=gcode_preview.parse(file)
        with backend.ACTIVE_JOBS_LOCK:
            meta_after=os.stat("job.json",dir_fd=fds[-2],follow_symlinks=False)
            if job_id in backend.ACTIVE_JOBS or (meta_before.st_ino,meta_before.st_mtime_ns)!=(meta_after.st_ino,meta_after.st_mtime_ns):
                raise HTTPException(409, "Le tranchage a changé pendant l’aperçu. Réessayez.")
        return result
    except gcode_preview.PreviewError as exc:
        raise HTTPException(422,str(exc)) from None
    except OSError:
        raise HTTPException(404,"G-code introuvable ou non valide.") from None
    finally:
        if handle is not None:os.close(handle)
        for fd in reversed(fds):os.close(fd)


def archive_preview(root,directory,filename):
    file,_=open_archive_file(root,directory,filename)
    try:
        with file:return gcode_preview.parse(file)
    except gcode_preview.PreviewError as exc:
        raise HTTPException(422,str(exc)) from None
    except OSError:
        raise HTTPException(503,"Lecture du G-code archivé impossible.") from None


def register(app, backend):
    @app.middleware("http")
    async def guard_web(request, call_next):
        path = request.scope.get("path", "")
        if path == "/" or path == "/web" or path == "/web-api" or path.startswith(("/web/", "/web-api/")):
            # Reject unauthorized uploads before the multipart parser consumes their bodies.
            try:
                ingress_access(request)
            except HTTPException as error:
                return JSONResponse({"detail": error.detail}, status_code=error.status_code, headers=HEADERS)
            response = await call_next(request)
            response.headers.update(HEADERS)
            return response
        return await call_next(request)

    router = APIRouter(dependencies=[Depends(ingress_access)], include_in_schema=False)

    @router.get("/")
    def index(request: Request):
        path = ingress_access(request)
        page = (WEB / "index.html").read_text(encoding="utf-8").replace("__INGRESS_BASE__", path)
        return HTMLResponse(page, headers=HEADERS)

    @router.get("/web/{name}")
    def static(name: str):
        return asset(name)

    @router.get("/web-api/overview")
    def overview():
        data = backend.health()
        disk = shutil.disk_usage(backend.ROOT)
        with backend.ACTIVE_JOBS_LOCK:
            active = len(backend.ACTIVE_JOBS)
        return {**data, "storage": {"total": disk.total, "free": disk.free}, "active": active,
                "max_upload_mb": backend.MAX_UPLOAD_MB, "retention_days": backend.JOB_RETENTION_SECONDS // 86400}

    @router.get("/web-api/printers")
    def printers():
        try:
            return printer_overview.snapshot()
        except printer_overview.OverviewError as e:
            raise HTTPException(503, str(e)) from None

    @router.get("/web-api/machines")
    def machines():
        return backend.machines_data()

    @router.get("/web-api/profiles")
    def profiles(machine: str):
        return backend.profiles_data(machine)

    @router.post("/web-api/models")
    async def upload(file: UploadFile = File(...)):
        return await backend.upload_data(file)

    @router.post("/web-api/jobs/{job_id}/slice")
    def slice_job(job_id: str, options: dict):
        if not isinstance(options.get("machine"), str) or "nozzle" not in options:
            raise HTTPException(400, "Choisissez une machine et une buse exactes.")
        # Same validation, lock, profiles and archive transaction as the Android API.
        return backend.slice_data(job_id, options)

    @router.post("/web-api/jobs/{job_id}/cancel")
    def cancel_job(job_id: str):
        return backend.cancel_data(job_id)

    @router.get("/web-api/jobs")
    def jobs(offset: int = 0):
        if not 0 <= offset <= 100000:
            raise HTTPException(400, "Page invalide.")
        found = []
        for folder in backend.JOBS.iterdir():
            try:
                if not re.fullmatch(r"[a-f0-9]{16}", folder.name) or folder.is_symlink() or not folder.is_dir():
                    continue
                found.append((folder.stat().st_mtime, folder))
            except OSError:
                continue
        found.sort(key=lambda x: x[0], reverse=True)
        with backend.ACTIVE_JOBS_LOCK:
            active = set(backend.ACTIVE_JOBS)
        items = []
        for modified, folder in found[offset:offset + PAGE_SIZE]:
            try:
                meta = backend.read_job_metadata(folder)
            except HTTPException:
                continue
            status = meta.get("status")
            if folder.name not in active and status in ("slicing","cancel_requested"):
                status = "interrupted" if status=="slicing" else "cancelled"
            items.append({"id": folder.name, "modified": int(modified), "status": status, 
                          "filename": meta.get("model_filename") or meta.get("filename") or folder.name,
                          "machine": meta.get("machine"), "gcodes": meta.get("gcodes", []), "archive": meta.get("archive"),
                          "plate_count": meta.get("plate_count", 0), "size": meta.get("size", 0),
                          "filament_slot_count": meta.get("filament_slot_count", 1),
                          "error": meta.get("error"), "error_detail": meta.get("error_detail")})
        return {"items": items, "total": len(found)}

    @router.get("/web-api/jobs/{job_id}")
    def job(job_id: str):
        data = backend.job_data(job_id)
        with backend.ACTIVE_JOBS_LOCK:
            if data.get("status") == "slicing" and job_id not in backend.ACTIVE_JOBS:
                data = {**data, "status": "interrupted"}
        return data

    @router.get("/web-api/jobs/{job_id}/print-sequence")
    def print_sequence(job_id: str):
        return backend.sequence_data(job_id)

    @router.get("/web-api/jobs/{job_id}/filament-slots")
    def filament_slots(job_id: str):
        return backend.filament_slots_data(job_id)

    @router.get("/web-api/jobs/{job_id}/preview")
    def preview(job_id: str):
        folder = backend.job_folder(job_id)
        try:
            return model_preview.preview(folder)
        except model_preview.PreviewError as exc:
            raise HTTPException(422, str(exc)) from None

    @router.get("/web-api/jobs/{job_id}/model")
    def original_model(job_id: str):
        folder = backend.job_folder(job_id)
        metadata = backend.read_job_metadata(folder)
        candidates = [p for p in folder.iterdir() if p.name in ("model.stl", "model.3mf")]
        if len(candidates) != 1 or candidates[0].is_symlink() or not candidates[0].is_file():
            raise HTTPException(404, "Modèle original indisponible.")
        model = candidates[0]
        folder_fd = file_fd = None
        try:
            folder_fd = os.open(folder, FLAGS)
            file_fd = os.open(model.name, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC, dir_fd=folder_fd)
            info = os.fstat(file_fd)
            if not stat.S_ISREG(info.st_mode) or info.st_size <= 0:
                raise OSError("not a nonempty regular file")
            file = os.fdopen(file_fd, "rb")
            file_fd = None
        except OSError:
            raise HTTPException(404, "Modèle original invalide.") from None
        finally:
            if file_fd is not None:
                os.close(file_fd)
            if folder_fd is not None:
                os.close(folder_fd)
        original = metadata.get("model_filename") or metadata.get("filename") or "modele"
        name = backend.gcode_archive.slug(Path(str(original)).stem) + model.suffix
        def chunks():
            with file:
                while data := file.read(1024 * 1024):
                    yield data
        return StreamingResponse(chunks(), media_type="application/octet-stream", headers={
            **HEADERS, "Content-Length": str(info.st_size),
            "Content-Disposition": "attachment; filename*=UTF-8''" + quote(name, safe=""),
        })

    @router.get("/web-api/jobs/{job_id}/gcode-preview")
    def preview_gcode(job_id: str, plate: int):
        return job_preview(backend, job_id, plate)

    @router.get("/web-api/jobs/{job_id}/gcode")
    def gcode(job_id: str, plate: int, export: bool = False):
        response = backend.gcode_data(job_id, plate)
        response.headers.update(HEADERS)
        if export:
            meta = backend.job_data(job_id)
            original = meta.get("model_filename") or "modele"
            stem = backend.gcode_archive.slug(Path(str(original)).stem)
            name = f"{stem}-plateau-{plate:02d}.gcode"
            response.headers["Content-Disposition"] = "attachment; filename*=UTF-8''" + quote(name, safe="")
        return response

    @router.get("/web-api/archives")
    def archives(offset: int = 0):
        if not 0 <= offset <= 100000:
            raise HTTPException(400, "Page invalide.")
        return archive_entries(backend.ROOT, offset)

    @router.get("/web-api/archives/{directory}/{filename}/preview")
    def preview_archive(directory: str, filename: str):
        return archive_preview(backend.ROOT,directory,filename)

    @router.get("/web-api/archives/{directory}/{filename}")
    def archived_file(directory: str, filename: str):
        return archive_download(backend.ROOT, directory, filename)

    # All endpoints share the real-peer, admin-session and CSRF access controls.
    app.include_router(router)
