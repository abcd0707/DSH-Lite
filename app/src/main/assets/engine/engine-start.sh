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

cd /root/work

# 和 DSH 同一个进程加载 preload.mjs（Node --import），由它提供 /v1 并拦截
# DSH 的带 token 启动 URL。Cordis 插件 dsh-lite-bridge 再把 sessionController、
# credentials、permissionPresets 服务交给 preload 使用。
exec /opt/node/bin/node \
  --import=/opt/app/preload.mjs \
  /opt/dsh/node_modules/@deepseek-ai/dsh/lib/bin.js \
  --profile web \
  --patch /opt/app/bridge.patch.yml \
  --no-open --host 127.0.0.1 --port 0
