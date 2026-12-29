#!/usr/bin/env bash
# M0 开发用的运行时资产构建脚本（在能执行 aarch64 二进制的 Ubuntu 24.04 上运行，本机 proot 即可）。
#
# 产出：
#   app/src/main/assets/runtime/husk-arm64.tar  （Husk 0.0.55 发布包，解压后）
#   app/src/main/assets/runtime/rootfs.tar      （预装 rootfs + Node + DSH 0.3.0-rc.2）
#
# 设备侧只解包+启动，不再跑 install-husk：它的 pass 2 用 env -i 嵌套 exec，在
# Android 17/vivo 的 seccomp 下会 Bad system call。LinuxHub 也是预装 rootfs。
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$DIR"

ASSETS="$DIR/../app/src/main/assets/runtime"
mkdir -p "$ASSETS"

HUSK_URL="https://github.com/xishanp/Husk/releases/download/v0.0.55/husk-arm64.tar.gz"
HUSK_SHA="98c3198af1df030c89ef943fbfb291e284daf99c92ff791e36ef070c48ee17a6"
UBUNTU_URL="https://cdimage.ubuntu.com/ubuntu-base/releases/24.04/release/ubuntu-base-24.04.5-base-arm64.tar.gz"
UBUNTU_SHA="a91d5a93010193712d346d761372b7c9db6dfcf093893161c64ca107f05914f2"

HUSK_TGZ="$DIR/husk-arm64.tar.gz"
UBUNTU_TGZ="$DIR/ubuntu-base-24.04.5-base-arm64.tar.gz"
DSH_VERSION="0.3.0-rc.2"
DSH_DIR="$DIR/dsh"

download() {
  local url="$1" out="$2" sha="$3"
  if [ ! -f "$out" ]; then
    echo "下载 $out"
    curl -fL --http1.1 --retry 3 -o "$out" "$url"
  fi
  echo "$sha  $out" | sha256sum -c -
}

download "$HUSK_URL" "$HUSK_TGZ" "$HUSK_SHA"
download "$UBUNTU_URL" "$UBUNTU_TGZ" "$UBUNTU_SHA"

NODE_SRC="${NODE_SRC:-/opt/node/bin/node}"
if [ ! -x "$NODE_SRC" ]; then
  echo "找不到 Node 24 二进制：$NODE_SRC（可用 NODE_SRC=... 指定）" >&2
  exit 1
fi
echo "Node: $("$NODE_SRC" -v)"

echo "组装 rootfs（base）…"
rm -rf "$DIR/rootfs" "$DIR/rootfs-base.tar" "$DIR/rootfs-installed" "$DIR/rootfs.tar"
mkdir -p "$DIR/rootfs"
tar -xzf "$UBUNTU_TGZ" -C "$DIR/rootfs"

# 关键：install-husk.sh 的 pass 2 会在它自己的 libc 补丁步骤之前，先通过 loader
# 运行 guest 的 /bin/sh 和 tar。Android seccomp 会把 set_robust_list / rseq 判成
# SIGSYS；stock libc 一启动就 “Bad system call”。真机上实测会卡在这里（pass 2,
# rc=159）。Husk 发布包里已经带着打好两处补丁的 libc，这里必须在 rootfs 里先放好。
rm -rf "$DIR/husk-dist"
mkdir -p "$DIR/husk-dist"
tar -xzf "$HUSK_TGZ" -C "$DIR/husk-dist"
cp "$DIR/husk-dist/libc.so.6" "$DIR/rootfs/usr/lib/aarch64-linux-gnu/libc.so.6"
chmod 755 "$DIR/rootfs/usr/lib/aarch64-linux-gnu/libc.so.6"

mkdir -p "$DIR/rootfs/opt/node/bin"
cp "$NODE_SRC" "$DIR/rootfs/opt/node/bin/node"
chmod 755 "$DIR/rootfs/opt/node/bin/node"

tar --numeric-owner -cf "$DIR/rootfs-base.tar" -C "$DIR/rootfs" .

echo "构建期执行 install-husk.sh（设备上不再执行）…"
rm -rf "$DIR/install-tmp"
mkdir -p "$DIR/install-tmp"
env -i \
  PATH=/usr/bin:/bin \
  TMPDIR="$DIR/install-tmp" \
  HOME="$DIR" \
  GLIBC_TUNABLES=glibc.pthread.rseq=0 \
  sh "$DIR/husk-dist/install-husk.sh" \
    --rootfs "$DIR/rootfs-base.tar" \
    --dest "$DIR/rootfs-installed" \
    --loader "$DIR/husk-dist/libld.so"

echo "清理设备无关的构建残留…"
R="$DIR/rootfs-installed"
rm -rf "$R"/tmp/* "$R"/tmp/.[!.]* 2>/dev/null || true
rm -rf "$R"/run/husk/* "$R"/var/log/husk/* 2>/dev/null || true
rm -f "$R"/var/lib/husk/owners 2>/dev/null || true

echo "加入 DSH $DSH_VERSION…"
if [ ! -f "$DSH_DIR/node_modules/@deepseek-ai/dsh/lib/bin.js" ]; then
  if [ ! -f "$DSH_DIR/package.json" ] || [ ! -f "$DSH_DIR/package-lock.json" ]; then
    echo "缺少 $DSH_DIR/package.json 或 package-lock.json（DSH 依赖锁）" >&2
    exit 1
  fi
  ( cd "$DSH_DIR" && npm ci --ignore-scripts --omit=dev --no-audit --no-fund )
fi
got_dsh="$("$NODE_SRC" -p "require('$DSH_DIR/node_modules/@deepseek-ai/dsh/package.json').version")"
[ "$got_dsh" = "$DSH_VERSION" ] || {
  echo "DSH 版本不对：$got_dsh != $DSH_VERSION" >&2
  exit 1
}
rm -rf "$R/opt/dsh"
cp -a "$DSH_DIR" "$R/opt/dsh"
mkdir -p "$R/root/work"
rm -rf "$R/root/.dsh"

# 预装后的 rootfs 里没有硬链接/绝对符号链接了；--hard-dereference 让设备上的
# toybox tar 一次解包成功（不要指望它像 pass 2 那样经 loader 重建硬链接）。
tar --hard-dereference --numeric-owner -cf "$DIR/rootfs.tar" -C "$R" .

echo "写入 assets…"
gunzip -c "$HUSK_TGZ" > "$ASSETS/husk-arm64.tar"
cp "$DIR/rootfs.tar" "$ASSETS/rootfs.tar"

ls -lh "$ASSETS/husk-arm64.tar" "$ASSETS/rootfs.tar"
echo "完成。之后执行：cd $DIR/.. && gradle9 assembleDebug --no-daemon"
