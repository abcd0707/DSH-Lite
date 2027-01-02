#!/bin/sh
set -eu

# 服务环境里的 PATH 可能仍带着宿主路径（/system/bin 等）；显式换成 guest 路径。
PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
export PATH

/usr/bin/mkdir -p /run/app /root/work /root/.dsh
/usr/bin/rm -f /run/app/ready.json /run/app/heartbeat

export HOME=/root
export TMPDIR=/tmp
export DSH_HOME=/root/.dsh
export PATH="/usr/local/bin:/usr/bin:/bin:$PATH"

# 仅在诊断标记存在时输出 GPU 路径信息（用 /run/app/gpu-diag 触发，避免正常启动刷屏）。
# 注意：NR_DEBUG 只传给诊断脚本本身，绝不 export 给主引擎进程，
# 否则每次 open 都会打印 OPEN 行，把诊断结果挤出日志缓冲。
if [ -f /run/app/gpu-diag ]; then
  {
    /bin/sh /opt/app/gpu-diag.sh 2>&1 || true
    /bin/sh /opt/app/gpu-diag-plan.sh 2>&1 || true
  } > /run/app/gpu-diag.txt 2>&1
  echo "[gpu-diag] 结果已写入 /run/app/gpu-diag.txt"
  /usr/bin/head -n 40 /run/app/gpu-diag.txt 2>/dev/null || true
fi

# 引擎最大内存限制（MB），由 App 设置并在重启时写入；0 表示不限制。
# 用 RLIMIT_AS 约束 DSH 进程及其子进程的虚拟地址空间，超过上限时 Node 会分配失败，
# husk-init 会按 always 策略自动重启引擎。
ENGINE_MAX_MEMORY_MB=$(cat /root/.dsh/dsh-lite-max-memory-mb 2>/dev/null || echo 0)
case "$ENGINE_MAX_MEMORY_MB" in
  ''|*[!0-9]*) ENGINE_MAX_MEMORY_MB=0 ;;
esac
NODE_FLAGS=""
if [ "$ENGINE_MAX_MEMORY_MB" -gt 0 ] 2>/dev/null; then
  ENGINE_MAX_MEMORY_KB=$((ENGINE_MAX_MEMORY_MB * 1024))
  ulimit -v "$ENGINE_MAX_MEMORY_KB" 2>/dev/null || true
  # RLIMIT_AS 限制的是虚拟地址空间（包含 V8 保留地址、原生库与线程栈），
  # 给 V8 堆留一半以内，避免 Node 在还未触达上限时就分配失败。
  NODE_HEAP_MB=$((ENGINE_MAX_MEMORY_MB * 45 / 100))
  if [ "$NODE_HEAP_MB" -lt 512 ]; then NODE_HEAP_MB=512; fi
  NODE_FLAGS="--max-old-space-size=$NODE_HEAP_MB"
fi

# NR_LIBRARY_PATH 必须是绝对宿主路径。旧版本（v0.2.0/0.2.1）这里可能是相对路径，
# 一旦 cd /root/work，嵌套 exec 的 loader 就会去 /root/work/lib 下找 libdl.so.2。
# App 新版本已经传绝对路径；这里再兜底一次，兼容已经装好的旧 runtime。
case "${NR_LIBRARY_PATH:-}" in
  /*) ;;
  *)
    if [ -n "${NR_ROOTFS:-}" ]; then
      NR_LIBRARY_PATH="$NR_ROOTFS/lib/aarch64-linux-gnu:$NR_ROOTFS/usr/lib/aarch64-linux-gnu:$NR_ROOTFS/lib:$NR_ROOTFS/usr/lib"
      export NR_LIBRARY_PATH
    fi
    ;;
esac

# 让 DSH 的 Host 侧 fs 工具（write/edit/apply_patch）和 bash 子进程看到一致的
# /sdcard 属主映射；否则 bash 能写但 fs 工具会因 FUSE uid 不匹配而 permission denied。
# 仅当 Android 共享存储已挂载到 guest 且能读取属主时才调整。
if [ -d /sdcard/Download ]; then
  SDCARD_UID=$(/usr/bin/stat -c %u /sdcard/Download 2>/dev/null || true)
  SDCARD_GID=$(/usr/bin/stat -c %g /sdcard/Download 2>/dev/null || true)
  case "$SDCARD_UID:$SDCARD_GID" in
    [0-9]*:[0-9]*)
      if [ "$SDCARD_UID" != "0" ] || [ "$SDCARD_GID" != "0" ]; then
        # husk-usermgr 的 usermod -g 要求目标 GID 已存在；先按需建组，否则
        # 会报 "group '1023' does not exist" 而 root 仍留在 0:0，导致 DSH 的
        # write/edit 工具对 /sdcard/Download 报 permission denied。
        if ! /usr/bin/grep -q ":${SDCARD_GID}:" /etc/group 2>/dev/null; then
          # -o 允许复用 GID：部分 Android 内核/预装组在 group 表里不可见，
          # 普通 groupadd 会误报 "GID already exists" 而不建组。
          /usr/sbin/groupadd -o -g "$SDCARD_GID" dshlite_sdcard 2>/dev/null || true
        fi
        /usr/sbin/usermod -u "$SDCARD_UID" -g "$SDCARD_GID" root 2>/dev/null || true
      fi
      ;;
  esac
fi

# CSF 新代 Mali GPU（默认启用）：使用 Linuxhub 的 Mesa 26.3.1 universal PanVK，
# 直连 /dev/mali0 的 kbase CSF UAPI，绕开 Husk 0.0.55 只支持 JM 的 DRM shim。
# 真机已验证 Mali-G1-Ultra MC12 / Vulkan 1.4.363 / vkQueueSubmit 成功。
# 仅当用户手动改过 /etc/husk/gpu-env 并留下自定义标记时才保留其设置。
GPU_ENV=/etc/husk/gpu-env
if [ ! -f /root/.dsh/dsh-lite-gpu-env-custom ]; then
  if [ -f /usr/lib/aarch64-linux-gnu/libvulkan_panfrost_newgen.so ] && \
     [ -f /usr/share/vulkan/icd.d/husk_panvk_newgen.json ] && \
     [ ! -e /dev/kgsl-3d0 ]; then
    # 新代 Mali（CSF）：直连 /dev/mali0 的 kbase CSF UAPI，绕开 Husk 0.0.55 的 JM-only DRM shim。
    cat > "$GPU_ENV" <<'EOF'
@GPU_FAMILY=mali-kbase
VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/husk_panvk_newgen.json
VK_DRIVER_FILES=/usr/share/vulkan/icd.d/husk_panvk_newgen.json
PANVK_KBASE_DRI3=false
PAN_I_WANT_A_BROKEN_VULKAN_DRIVER=1
MESA_VK_IGNORE_CONFORMANCE_WARNING=1
MESA_GLES_VERSION_OVERRIDE=3.2
MESA_LOADER_DRIVER_OVERRIDE=zink
GALLIUM_DRIVER=zink
LIBGL_ALWAYS_SOFTWARE=0
__EGL_VENDOR_LIBRARY_DIRS=/usr/share/glvnd/egl_vendor.d
LIBGL_DRIVERS_PATH=/usr/lib/aarch64-linux-gnu/dri
LD_LIBRARY_PATH=/usr/lib/aarch64-linux-gnu:/usr/lib
GSK_RENDERER=cairo
EOF
  elif [ -e /dev/kgsl-3d0 ] && \
       [ -f /usr/lib/aarch64-linux-gnu/libvulkan_freedreno_husk.so ] && \
       [ -f /usr/share/vulkan/icd.d/husk_turnip_guest.json ]; then
    # 骁龙 Adreno（KGSL）：Husk 0.0.55 把 fake renderD128 映射到 /dev/kgsl-3d0，
    # Turnip 以 TURNIP_KMD=kgsl 走 KGSL，Zink 把 OpenGL 转译到 Turnip。
    cat > "$GPU_ENV" <<'EOF'
@GPU_FAMILY=adreno-kgsl
VK_ICD_FILENAMES=/usr/share/vulkan/icd.d/husk_turnip_guest.json
VK_DRIVER_FILES=/usr/share/vulkan/icd.d/husk_turnip_guest.json
TURNIP_KMD=kgsl
FD_FORCE_KGSL=1
MESA_VK_WSI_PRESENT_MODE=mailbox
vblank_mode=0
MESA_LOADER_DRIVER_OVERRIDE=zink
GALLIUM_DRIVER=zink
LIBGL_ALWAYS_SOFTWARE=0
__EGL_VENDOR_LIBRARY_DIRS=/usr/share/glvnd/egl_vendor.d
LIBGL_DRIVERS_PATH=/usr/lib/aarch64-linux-gnu/dri
LD_LIBRARY_PATH=/usr/lib/aarch64-linux-gnu:/usr/lib
GSK_RENDERER=cairo
COGL_DEBUG=disable-atlas
EOF
  fi
fi

# 将 DSH Go 随包自带的技能（由官方 MIT npm 包提供）安装到用户技能目录，
# 让 skill 服务按用户技能层发现，同时「设置 → 插件与技能」可见并可管理。
if [ -d /opt/dsh/node_modules/@deepseek-ai ]; then
  /usr/bin/mkdir -p /root/work/.dsh/skills
  for spec in \
    "dsh-agent-preset/skills/dsh-doc:dsh-doc" \
    "dsh-agent-preset/skills/dsh-upgrade-plugin:dsh-upgrade-plugin" \
    "dsh-skill-office/assets/office:office" \
    "dsh-experimental-inspector/skills/inspector-trace:inspector-trace" \
    "dsh-sandbox-windows-acl/assets/diagnose-windows-sandbox-acl:diagnose-windows-sandbox-acl"; do
    src="/opt/dsh/node_modules/@deepseek-ai/${spec%%:*}"
    dst="/root/work/.dsh/skills/${spec##*:}"
    if [ -f "$src/SKILL.md" ] && [ ! -f "$dst/SKILL.md" ]; then
      /usr/bin/mkdir -p "$dst"
      /bin/cp -a "$src/." "$dst/" 2>/dev/null || true
    fi
  done
fi

cd /root/work

# 和 DSH 同一个进程加载 preload.mjs（Node --import），由它提供 /v1 并拦截
# DSH 的带 token 启动 URL。Cordis 插件 dsh-lite-bridge 再把 sessionController、
# credentials、permissionPresets 服务交给 preload 使用。
exec /opt/node/bin/node \
  $NODE_FLAGS \
  --import=/opt/app/preload.mjs \
  /opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js \
  --profile web \
  --patch /opt/app/bridge.patch.yml \
  --no-open --host 127.0.0.1 --port 0
