"""Read verified per-file Orca footer estimates, never invent a plate total."""
import math
import os
import re
import stat

MAX_FOOTER=1024*1024
DURATION=re.compile(r"(?:(\d+)d\s*)?(?:(\d+)h\s*)?(?:(\d+)m\s*)?(?:(\d+)s\s*)?")

def read_metrics(path):
    unknown={"print_time_seconds":None,"filament_used_grams":None}
    try:
        fd=os.open(path,os.O_RDONLY|os.O_NOFOLLOW)
        with os.fdopen(fd,"rb") as stream:
            info=os.fstat(stream.fileno())
            if not stat.S_ISREG(info.st_mode):
                return unknown
            stream.seek(max(0,info.st_size-MAX_FOOTER))
            raw=stream.read(MAX_FOOTER).decode("utf-8",errors="replace")
        times=re.findall(r"^; estimated printing time \(normal mode\) = ([^\r\n]+)",raw,re.M)
        weights=re.findall(r"^; total filament used \[g\] = ([^\r\n]+)",raw,re.M)
        if len(times)==1:
            match=DURATION.fullmatch(times[0].strip())
            if match and any(match.groups()):
                seconds=sum(int(x or 0)*scale for x,scale in zip(match.groups(),(86400,3600,60,1)))
                if 0<seconds<365*86400:unknown["print_time_seconds"]=seconds
        if len(weights)==1 and re.fullmatch(r"[0-9]+(?:\.[0-9]+)?",weights[0].strip()):
            grams=float(weights[0])
            if math.isfinite(grams) and 0<=grams<=100000:unknown["filament_used_grams"]=grams
        return unknown
    except (OSError,ValueError,OverflowError):
        return unknown
