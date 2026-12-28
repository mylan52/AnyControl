"""Opt-in local G-code archival, isolated from the temporary jobs directory."""
import ctypes
import errno
import fcntl
import os
import re
import shutil
import stat
import time
import unicodedata
import uuid
from contextlib import contextmanager

QUOTA_BYTES = 5 * 1024**3
MIN_FREE_BYTES = 128 * 1024**2
DIR_FLAGS = os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW | os.O_CLOEXEC


class ArchiveError(Exception):
    pass


def result(status, path=None, plates=None, error=None):
    return {"status": status, "path": path, "plates": plates or [], "error": error}


def slug(value):
    ascii_value = unicodedata.normalize("NFKD", str(value)).encode("ascii", "ignore").decode()
    return re.sub(r"[^a-zA-Z0-9_-]+", "-", ascii_value).strip("-_")[:64] or "modele"


def size_of_tree(fd):
    """Count all occupied regular-file bytes; reject unexpected links and special files."""
    total = 0
    with os.scandir(fd) as entries:
        for entry in entries:
            st = entry.stat(follow_symlinks=False)
            if stat.S_ISDIR(st.st_mode):
                child_fd = os.open(entry.name, DIR_FLAGS, dir_fd=fd)
                try:
                    total += size_of_tree(child_fd)
                finally:
                    os.close(child_fd)
            elif stat.S_ISREG(st.st_mode):
                total += st.st_size
            else:
                raise ArchiveError("Le dossier d’archives contient un lien ou fichier non autorisé.")
    return total


def publish_noreplace(fd, temporary, name):
    """Linux atomic publish; even an existing empty directory cannot be overwritten."""
    libc = ctypes.CDLL(None, use_errno=True)
    rename = getattr(libc, "renameat2", None)
    if rename is None:
        raise ArchiveError("Publication atomique des archives indisponible sur ce serveur.")
    rename.argtypes = [ctypes.c_int, ctypes.c_char_p, ctypes.c_int, ctypes.c_char_p, ctypes.c_uint]
    rename.restype = ctypes.c_int
    if rename(fd, os.fsencode(temporary), fd, os.fsencode(name), 1) != 0:
        code = ctypes.get_errno()
        raise OSError(code, os.strerror(code))


def copy_plate(source_fd, destination_fd, source, name, size):
    if not isinstance(source, str) or not re.fullmatch(r"[^/\\\x00]+\.gcode", source, re.I):
        raise ArchiveError("Nom du G-code invalide.")
    sfd = os.open(source, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK | os.O_CLOEXEC, dir_fd=source_fd)
    with os.fdopen(sfd, "rb") as src:
        info = os.fstat(src.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_size != size or size <= 0:
            raise ArchiveError("Le fichier G-code a changé depuis sa validation.")
        dfd = os.open(name, os.O_WRONLY | os.O_CREAT | os.O_EXCL | os.O_NOFOLLOW | os.O_CLOEXEC,
                      0o644, dir_fd=destination_fd)
        with os.fdopen(dfd, "wb") as target:
            # Bound copies even if another local process changes a validated file.
            remaining = size
            while remaining:
                chunk = src.read(min(remaining, 1024 * 1024))
                if not chunk:
                    raise ArchiveError("Le fichier G-code est devenu incomplet.")
                target.write(chunk)
                remaining -= len(chunk)
            if src.read(1):
                raise ArchiveError("Le fichier G-code a changé depuis sa validation.")
            target.flush()
            os.fsync(target.fileno())


@contextmanager
def archive(root, output_dir, job_id, model_stem, gcodes):
    """Commit a directory of plates, then roll back if the caller cannot persist job metadata."""
    root_fd = archive_fd = source_fd = staging_fd = None
    staging = published = None
    try:
        try:
            root_fd = os.open(root, DIR_FLAGS)
            try:
                os.mkdir("archives", mode=0o755, dir_fd=root_fd)
            except FileExistsError:
                pass
            archive_fd = os.open("archives", DIR_FLAGS, dir_fd=root_fd)
            fcntl.flock(archive_fd, fcntl.LOCK_EX)
            total = sum(entry["size"] for entry in gcodes)
            if not gcodes or total <= 0:
                raise ArchiveError("Aucun G-code validé à archiver.")
            if size_of_tree(archive_fd) + total > QUOTA_BYTES:
                raise ArchiveError("Quota de 5 Gio atteint : libérez de la place dans le dossier archives.")
            disk = os.fstatvfs(archive_fd)
            if disk.f_bavail * disk.f_frsize < total + MIN_FREE_BYTES:
                raise ArchiveError("Espace disque insuffisant : 128 Mio libres doivent rester après l’archivage.")
            source_fd = os.open(output_dir, DIR_FLAGS)
            unique = uuid.uuid4().hex
            stem = slug(model_stem)
            name = f"{time.strftime('%Y%m%d-%H%M%SZ', time.gmtime())}-{stem}-{slug(job_id)}-{unique}"
            temporary = ".staging-" + unique
            os.mkdir(temporary, mode=0o755, dir_fd=archive_fd)
            staging = temporary
            staging_fd = os.open(staging, DIR_FLAGS, dir_fd=archive_fd)
            plates = []
            seen = set()
            for item in gcodes:
                plate, size = item["plate"], item["size"]
                if not isinstance(plate, int) or not 1 <= plate <= 99 or plate in seen:
                    raise ArchiveError("Numéro de plateau invalide ou dupliqué.")
                seen.add(plate)
                filename = f"{stem}-plateau-{plate:02d}.gcode"
                copy_plate(source_fd, staging_fd, item["filename"], filename, size)
                plates.append({"plate": plate, "filename": filename, "size": size})
            os.fsync(staging_fd)
            publish_noreplace(archive_fd, staging, name)
            staging = None
            published = name
            os.fsync(archive_fd)
            state = result("saved", "archives/" + name, plates)
        except (OSError, ArchiveError) as exc:
            if published:
                shutil.rmtree(published, dir_fd=archive_fd)
                published = None
            if isinstance(exc, ArchiveError):
                message = str(exc)
            elif exc.errno in (errno.ENOSPC, errno.EDQUOT):
                message = "Espace ou quota disque insuffisant pour enregistrer le G-code."
            else:
                message = "Impossible d’enregistrer le G-code dans le répertoire d’archives (accès ou stockage)."
            state = result("error", error=message)
        yield state
    except BaseException:
        if published:
            shutil.rmtree(published, dir_fd=archive_fd)
        raise
    finally:
        if staging_fd is not None:
            os.close(staging_fd)
        if staging is not None and archive_fd is not None:
            shutil.rmtree(staging, dir_fd=archive_fd)
        for fd in (source_fd, archive_fd, root_fd):
            if fd is not None:
                os.close(fd)
