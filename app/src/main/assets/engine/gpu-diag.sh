#!/bin/sh
# GPU 路径诊断：尝试打开设备节点、读取 ICD 与环境变量，结果写入 engine 日志。
# 所有失败都不影响引擎启动。
{
  echo "[gpu-diag] start"
  echo "[gpu-diag] uid=$(id -u) gid=$(id -g)"
  echo "[gpu-diag] env: NR_SIGSYS=${NR_SIGSYS:-} GLIBC_TUNABLES=${GLIBC_TUNABLES:-}"
  echo "[gpu-diag] gpu-env:"
  cat /etc/husk/gpu-env 2>/dev/null || echo "  (missing)"
  echo "[gpu-diag] wayland-client symbol check:"
  /usr/bin/python3 - <<'PY' 2>&1
import ctypes, os
lib = '/usr/lib/aarch64-linux-gnu/libwayland-client.so.0'
try:
    c = ctypes.CDLL(lib)
    print('  libwayland-client.so.0: LOADED, wl_fixes_interface:', hasattr(c, 'wl_fixes_interface'))
except Exception as e:
    print('  libwayland-client.so.0: ERR', repr(e))
icd = '/usr/lib/aarch64-linux-gnu/libvulkan_panfrost_newgen.so'
try:
    c = ctypes.CDLL(icd)
    print('  libvulkan_panfrost_newgen.so: LOADED')
except Exception as e:
    print('  libvulkan_panfrost_newgen.so: ERR', repr(e))
PY
  echo "[gpu-diag] vulkan icd files:"
  ls -la /usr/share/vulkan/icd.d/ 2>/dev/null || echo "  (missing)"
  echo "[gpu-diag] device nodes:"
  ls -la /dev/mali0 /dev/kgsl-3d0 /dev/dri /dev/dri/card0 /dev/dri/renderD128 2>&1
  echo "[gpu-diag] kbase version check on /dev/mali0:"
  /usr/bin/python3 - <<'PY' 2>&1
import ctypes, os, struct
libc = ctypes.CDLL("libc.so.6", use_errno=True)
libc.ioctl.argtypes = [ctypes.c_int, ctypes.c_ulong, ctypes.c_void_p]
libc.ioctl.restype = ctypes.c_int
try:
    fd = os.open("/dev/mali0", os.O_RDWR)
    print("  open /dev/mali0 OK fd=", fd)
    # KBASE_IOCTL_VERSION_CHECK_JM  = _IOWR(0x80, 0, 4)  = 0xc0048000
    # KBASE_IOCTL_VERSION_CHECK_CSF = _IOWR(0x80, 52, 4) = 0xc0048034
    for name, req in [("JM", 0xc0048000), ("CSF", 0xc0048034)]:
        ver = ctypes.create_string_buffer(b"\x00\x00\x00\x00")
        rc = libc.ioctl(fd, req, ver)
        print(f"  VERSION_CHECK_{name} rc={rc} errno={ctypes.get_errno()} ver={ver.raw.hex()}")
    flags = ctypes.create_string_buffer(b"\x00\x00\x00\x00")
    rc = libc.ioctl(fd, 0x40048001, flags)  # _IOW(0x80, 1, 4)
    print(f"  SET_FLAGS rc={rc} errno={ctypes.get_errno()}")
    os.close(fd)
except Exception as e:
    print("  kbase probe ERR", repr(e))
PY
  echo "[gpu-diag] open tests:"
  /usr/bin/python3 - <<'PY' 2>&1
import os
for p in ["/dev/mali0", "/dev/kgsl-3d0", "/dev/dri/card0", "/dev/dri/renderD128"]:
    try:
        fd = os.open(p, os.O_RDWR)
        print(f"  {p}: OK fd={fd}")
        os.close(fd)
    except Exception as e:
        print(f"  {p}: ERR {e}")
try:
    import ctypes
    lib = ctypes.CDLL("libvulkan.so.1")
    print("  libvulkan.so.1: LOADED")
    vk = lib.vkCreateInstance
    vk.restype = ctypes.c_int
    vk.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_void_p]
    inst = ctypes.c_void_p()
    info = ctypes.create_string_buffer(b"VK1\x00" + b"\x00" * 100)
    rc = vk(ctypes.byref(info), None, ctypes.byref(inst))
    print(f"  vkCreateInstance: {rc}")
    en = lib.vkEnumeratePhysicalDevices
    en.restype = ctypes.c_int
    en.argtypes = [ctypes.c_void_p, ctypes.POINTER(ctypes.c_uint32), ctypes.c_void_p]
    count = ctypes.c_uint32(0)
    rc = en(inst, ctypes.byref(count), None)
    print(f"  vkEnumeratePhysicalDevices: {rc} count={count.value}")
except Exception as e:
    print("  vulkan probe ERR:", repr(e))
PY
  echo "[gpu-diag] end"
} 2>&1
