// dsh-lite ripgrep absolute-path shim.
//
// Husk's guest path shim rejects absolute `/...` stat/open from spawned
// processes unless the path is passed through, while DSH's glob/grep tools
// legitimately pass absolute paths like `/root/work`. This wrapper rewrites
// absolute search targets into cwd-relative paths before exec'ing the real
// packaged ripgrep binary. Husk rejects absolute stat/open from spawned
// processes even when the file exists, so any absolute path is rewritten to a
// relative path from cwd (e.g. `/opt/app` -> `../../opt/app`).
const { spawnSync } = require('node:child_process');
const path = require('node:path');

const [realRg, ...args] = process.argv.slice(2);
// Husk 下 process.cwd() 返回宿主真实路径（带 rootfs 前缀），而 DSH 传入的
// 搜索目标是 guest 路径（如 /root/work）。bridge 会把 guest cwd 通过
// DSH_LITE_GUEST_CWD 传进来；拿不到时退回 process.cwd()。
const cwd = process.env.DSH_LITE_GUEST_CWD || process.cwd();

function toRelative(abs) {
  if (typeof abs !== 'string' || !abs.startsWith('/')) return null;
  const rel = path.relative(cwd, path.posix.normalize(abs));
  if (path.isAbsolute(rel)) return null;
  if (rel === '') return '.';
  // Husk 下 spawnSync 的子进程 cwd 会回到 host 真实目录（带 rootfs 前缀），
  // 所以向上跨越 cwd 的相对路径会多退几层；用 host cwd 与 guest cwd 的
  // 差值换算成子进程视角下的相对路径，使两者指向同一 guest 位置。
  const hostCwd = process.cwd();
  const prefix = hostCwd.endsWith(cwd) ? hostCwd.slice(0, hostCwd.length - cwd.length) : '';
  if (!prefix) return rel.split(path.sep).join('/');
  const fromHost = path.relative(hostCwd, path.posix.join(prefix, path.posix.normalize(abs)));
  return fromHost.split(path.sep).join('/');
}

const out = [];
let afterDashDash = false;
for (const arg of args) {
  if (arg === '--') {
    afterDashDash = true;
    out.push(arg);
    continue;
  }
  if (afterDashDash) {
    const rel = toRelative(arg);
    out.push(rel === null ? arg : rel);
    continue;
  }
  const eq = arg.indexOf('=');
  if (eq > 0 && arg.startsWith('--') && arg.slice(eq + 1).startsWith('/')) {
    const rel = toRelative(arg.slice(eq + 1));
    out.push(rel === null ? arg : `${arg.slice(0, eq)}=${rel}`);
    continue;
  }
  out.push(arg);
}

const result = spawnSync(realRg, out, { stdio: 'inherit', env: process.env });
if (result.error) {
  process.stderr.write(String(result.error.message || result.error) + '\n');
  process.exit(1);
}
process.exit(result.status === null ? 1 : result.status);
