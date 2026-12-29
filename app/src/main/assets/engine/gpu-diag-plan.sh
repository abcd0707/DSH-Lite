#!/bin/sh
# 在 NR_DEBUG=1 下触发一次 /dev/dri/renderD128 打开，让 Husk 打印
# "nr-plan: drm node -> gpu=<family> reason=<...>"，且只捕获这一行。
# NR_DEBUG 仅作用于本脚本进程，不会污染主 DSH 引擎。
env NR_DEBUG=1 NR_DEBUG2=1 /usr/bin/python3 -c '
import os
try:
    fd = os.open("/dev/dri/renderD128", os.O_RDWR)
    print("[gpu-diag-plan] renderD128 OK fd=", fd)
    os.close(fd)
except Exception as e:
    print("[gpu-diag-plan] renderD128 ERR", e)
' 2>&1 | grep -E 'nr-plan|gpu-diag-plan|nrshim|drm' | head -30 || true
