// DSH Lite bridge host plugin.
//
// The HTTP/WS surface lives in ../preload.mjs (same process, loaded with
// `node --import`). This Cordis plugin only publishes the DSH services that
// the preload needs, without importing any @deepseek-ai package.
//
// It is deliberately minimal and MIT: no DSH-Go code is copied.

export const name = 'dsh-lite-bridge';

import path from 'node:path';
import * as nodeFsPromises from 'node:fs/promises';
import * as nodeFsSync from 'node:fs';

const CUSTOM_CHANNEL_IDLE_TIMEOUT_MS = 60_000;

/**
 * 自定义渠道的 pi-ai 默认 streamIdleTimeoutMs 是 5 分钟；上游连接悄悄断掉时，
 * 5 分钟内不会触发 TIMEOUT，也就不会进入 dsh-llm-retry 的自动重试。把自建渠道
 * 的默认空闲检测缩短到 60 秒；用户显式设置的更短值不动。
 */
function normalizeCustomChannelTimeouts(settings) {
  try {
    const row = settings.describe({ redactSecrets: true }).find((entry) => entry.ns === 'llm-pi-ai');
    const providers = row?.value?.providers;
    if (!providers || typeof providers !== 'object') return;
    const patches = [];
    for (const [id, profile] of Object.entries(providers)) {
      if (!profile || typeof profile !== 'object') continue;
      if (!profile.api || !profile.baseURL || !Array.isArray(profile.models) || profile.models.length === 0) continue;
      const current = profile.streamIdleTimeoutMs;
      if (current !== undefined && current !== null && Number(current) > 0 && Number(current) < 300000) continue;
      patches.push({
        op: 'set',
        path: ['providers', id, 'streamIdleTimeoutMs'],
        value: CUSTOM_CHANNEL_IDLE_TIMEOUT_MS,
      });
    }
    if (patches.length === 0) return;
    settings.mutate('llm-pi-ai', patches, row.revision).then(() => {
      console.error(`[dsh-lite-bridge] normalized stream idle timeout for ${patches.length} custom channel(s)`);
    }).catch((error) => {
      console.error(`[dsh-lite-bridge] normalize custom channel timeout failed: ${error?.message || error}`);
    });
  } catch (error) {
    console.error(`[dsh-lite-bridge] normalize custom channel timeout failed: ${error?.message || error}`);
  }
}

export function apply(ctx) {
  // Cordis 会在插件卸载时自动清理 ctx.on 的监听。这里直接在插件上下文注册，
  // 不能放进后面的 ctx.inject 回调里：瀑布事件需要在 bridge 服务之外也能被
  // 监听，否则 DSH 的提问/审批会走 no-provider 路径，App 永远收不到请求。
  const askInteraction = globalThis.__dshLiteAskInteraction;
  const sessionIdOf = (request) => request?.agent?.session?.id || request?.agent?.id;
  if (typeof askInteraction === 'function' && typeof ctx.on === 'function') {
    ctx.on('approval/request', async (request, next) => {
      const sessionId = sessionIdOf(request);
      if (!sessionId) return next();
      const answer = await askInteraction(
        'approval',
        sessionId,
        {
          toolName: request.toolName,
          ...(request.callId === undefined ? {} : { callId: request.callId }),
          ...(request.reason === undefined ? {} : { reason: request.reason }),
          ...(request.displayReason === undefined ? {} : { displayReason: request.displayReason }),
        },
        request.signal,
      );
      if (!answer || !['allowed-once', 'rejected', 'cancelled'].includes(answer.outcome)) return next();
      return answer.outcome;
    });

    ctx.on('user-questions/request', async (request, next) => {
      const sessionId = sessionIdOf(request);
      if (!sessionId) return next();
      const answer = await askInteraction(
        'question',
        sessionId,
        {
          questions: request.questions,
          ...(request.wait === undefined ? {} : { wait: request.wait }),
        },
        request.signal,
      );
      if (!answer || !Array.isArray(answer.answers)) return next();
      return { answers: answer.answers };
    });
  }

  // 必须等 credentials 一起就绪；服务加载顺序不固定，只等 sessionController 时
  // ctx.get('credentials') 有时还是 undefined，App 设置页就会报 bridge_not_ready。
  // DSH Go 的模型渠道/模型目录功能需要连同 settings、llm、modelController、
  // agentDefaultModel 一起就绪；它们都由 web profile 的 base/settings-controller
  // 挂载。任何一个缺失都说明组合不完整，宁可桥不挂载也不要返回半套数据。
  ctx.inject([
    'sessionController',
    'credentials',
    'permissionPresets',
    'settings',
    'llm',
    'modelController',
    'agentDefaultModel',
  ], () => {
    const sessionController = ctx.get('sessionController');
    if (!sessionController) return;
    const credentials = ctx.get('credentials');
    const permissionPresets = ctx.get('permissionPresets');
    const settings = ctx.get('settings');
    const llm = ctx.get('llm');
    const modelController = ctx.get('modelController');
    const agentDefaultModel = ctx.get('agentDefaultModel');

    globalThis.__dshLiteBridge = {
      version: 'm2.3-0.1.0',
      sessionController,
      credentials,
      permissionPresets,
      settings,
      llm,
      modelController,
      agentDefaultModel,
    };

    if (typeof ctx.inject === 'function') {
      ctx.inject(['workspaceController', 'workspaceRegistry'], () => {
        const b = globalThis.__dshLiteBridge;
        if (!b) return;
        b.workspaceController = ctx.get('workspaceController');
        b.workspaceRegistry = ctx.get('workspaceRegistry');
        console.error('[dsh-lite-bridge] attached workspaceController +workspaceRegistry');
      });
    }

    console.error(
      '[dsh-lite-bridge] attached sessionController'
        + (credentials ? ' +credentials' : '')
        + (permissionPresets ? ' +permissionPresets' : '')
        + (settings ? ' +settings' : '')
        + (llm ? ' +llm' : '')
        + (modelController ? ' +modelController' : '')
        + (agentDefaultModel ? ' +agentDefaultModel' : ''),
    );

    // Husk 的 guest path shim 会让 rg 对绝对路径（如 /root/work）stat 失败；
    // 这里包装 ctx.subprocess.spawn，把 rg 的绝对路径参数相对化到 cwd。
    const subprocess = ctx.get('subprocess');
    const rgShim = '/opt/app/rg-shim.cjs';
    if (subprocess && typeof subprocess.spawn === 'function') {
      const originalSpawn = subprocess.spawn.bind(subprocess);
      subprocess.spawn = (spec) => {
        const argv = Array.isArray(spec?.argv) ? spec.argv : null;
        if (!argv || argv.length === 0 || typeof argv[0] !== 'string') {
          return originalSpawn(spec);
        }
        if (!argv[0].endsWith('/rg') && argv[0] !== 'rg') {
          return originalSpawn(spec);
        }
        const cwd = typeof spec.cwd === 'string' && spec.cwd ? spec.cwd : process.cwd();
        const next = [...argv.slice(1)];
        const toRel = (abs) => {
          if (typeof abs !== 'string' || !abs.startsWith('/')) return null;
          const rel = path.posix.relative(cwd, path.posix.normalize(abs));
          if (path.posix.isAbsolute(rel)) return null;
          if (rel === '') return '.';
          // 让 rg-shim.cjs 统一处理 host/guest cwd 换算，避免此处与子进程视角不一致。
          return abs;
        };
        let afterDashDash = false;
        for (let i = 0; i < next.length; i++) {
          const arg = next[i];
          if (arg === '--') {
            afterDashDash = true;
            continue;
          }
          if (afterDashDash) {
            const rel = toRel(arg);
            if (rel !== null) next[i] = rel;
            continue;
          }
          const eq = arg.indexOf('=');
          if (eq > 0 && arg.startsWith('--') && arg.slice(eq + 1).startsWith('/')) {
            const rel = toRel(arg.slice(eq + 1));
            if (rel !== null) next[i] = `${arg.slice(0, eq)}=${rel}`;
          }
        }
        const env = { ...(spec.env || {}), DSH_LITE_GUEST_CWD: cwd };
        return originalSpawn({ ...spec, argv: [process.execPath, rgShim, argv[0], ...next], env });
      };
    }

    // 在设置里管理已安装的插件与技能：从 DSH 安装目录与 profile 补丁读取，
    // 不依赖 Cordis 内部服务注入顺序，保证任何 profile 下都能稳定列出。
    const fsp = nodeFsPromises;
    const fsSync = nodeFsSync;
    const nodePath = path;
    const dshRoot = '/opt/dsh/node_modules/@deepseek-ai';
    const profilePatch = '/root/.dsh/profiles/web/cordis.patch.yml';
    const userSkillsDir = '/root/work/.dsh/skills';

    function parseFrontMatter(text) {
      const match = /^---\r?\n([\s\S]*?)\r?\n---/.exec(text);
      if (!match) return {};
      const out = {};
      for (const line of match[1].split(/\r?\n/)) {
        const kv = /^(name|description):\s*(.+)$/.exec(line.trim());
        if (kv) out[kv[1]] = kv[2].trim().replace(/^['"]|['"]$/g, '');
      }
      return out;
    }

    async function collectSkills(dir, source, out) {
      let entries;
      try { entries = await fsp.readdir(dir, { withFileTypes: true }); } catch { return; }
      for (const entry of entries) {
        if (entry.isDirectory()) {
          await collectSkills(nodePath.join(dir, entry.name), source, out);
        } else if (entry.name === 'SKILL.md') {
          const file = nodePath.join(dir, entry.name);
          try {
            const text = await fsp.readFile(file, 'utf8');
            const meta = parseFrontMatter(text);
            const name = meta.name || nodePath.basename(nodePath.dirname(file));
            if (!out.some((item) => item.name === name)) {
              out.push({
                name,
                description: meta.description || '',
                source,
                path: file,
              });
            }
          } catch {}
        }
      }
    }

    globalThis.__dshLiteExt = {
      async listPlugins() {
        const disabled = new Set();
        try {
          const text = await fsp.readFile(profilePatch, 'utf8');
          for (const match of text.matchAll(/^\s*-\s*id:\s*([^\s#]+)[\s\S]*?disabled:\s*true/gm)) {
            disabled.add(match[1]);
          }
          for (const match of text.matchAll(/^\s*-\s*id:\s*([^\s#]+)\s*\n\s*disabled:\s*true/gm)) {
            disabled.add(match[1]);
          }
        } catch {}
        const seen = new Set();
        const plugins = [];
        try {
          const pkgs = await fsp.readdir(dshRoot, { withFileTypes: true });
          for (const pkg of pkgs) {
            if (!pkg.isDirectory() || !pkg.name.startsWith('dsh-')) continue;
            const dir = nodePath.join(dshRoot, pkg.name);
            let manifest = {};
            try { manifest = JSON.parse(await fsp.readFile(nodePath.join(dir, 'package.json'), 'utf8')); } catch {}
            let hasPatch = false;
            try { fsSync.accessSync(nodePath.join(dir, 'cordis.patch.yml')); hasPatch = true; } catch {}
            if (!manifest.name || (!hasPatch && !manifest.dependencies?.['@deepseek-ai/cordis'])) continue;
            const id = pkg.name;
            if (seen.has(id)) continue;
            seen.add(id);
            plugins.push({
              id,
              name: manifest.name,
              description: manifest.description || '',
              version: manifest.version || '',
              enabled: !disabled.has(id),
              readOnly: false,
              patch: nodePath.join(dir, 'cordis.patch.yml'),
            });
          }
        } catch {}
        return plugins.sort((a, b) => a.name.localeCompare(b.name));
      },
      async setPluginEnabled(id, enabled) {
        const list = await this.listPlugins();
        const row = list.find((item) => item.id === id || item.name === id);
        if (!row) throw new Error('未找到插件：' + id);
        if (!row.patch) throw new Error('该插件没有补丁文件，无法切换');
        let text = '';
        try { text = await fsp.readFile(profilePatch, 'utf8'); } catch {}
        const lines = text.split('\n');
        const start = lines.findIndex((line) => /^\s*-\s*id:\s*/.test(line) &&
          line.split(/id:\s*/)[1]?.trim() === row.id);
        let end = start + 1;
        if (start >= 0) {
          while (end < lines.length && !/^\s*-\s*id:\s*|^\s*-\s*insert:/.test(lines[end])) end++;
          const slice = lines.slice(start, end);
          const disabledIdx = slice.findIndex((line) => /^\s*disabled:/.test(line));
          if (!enabled) {
            if (disabledIdx >= 0) slice[disabledIdx] = '  disabled: true';
            else slice.splice(1, 0, '  disabled: true');
          } else if (disabledIdx >= 0) {
            slice.splice(disabledIdx, 1);
          }
          lines.splice(start, end - start, ...slice);
        } else if (!enabled) {
          lines.push(`- id: ${row.id}`, '  disabled: true', '');
        }
        await fsp.mkdir(nodePath.dirname(profilePatch), { recursive: true });
        await fsp.writeFile(profilePatch, lines.join('\n'));
        return { ok: true, requiresRestart: true };
      },
      async listSkills() {
        const skills = [];
        for (const [dir, source] of [
          [dshRoot, 'DSH 内置'],
          [userSkillsDir, '用户技能'],
        ]) await collectSkills(dir, source, skills);
        return skills.sort((a, b) => a.name.localeCompare(b.name));
      },
    };
    console.error('[dsh-lite-bridge] attached plugin + skill management');

    if (settings) {
      setTimeout(() => normalizeCustomChannelTimeouts(settings), 0);
    }

    if (typeof ctx.effect === 'function') {
      ctx.effect(() => () => {
        if (globalThis.__dshLiteBridge?.version === 'm2.3-0.1.0') {
          globalThis.__dshLiteBridge = undefined;
        }
      }, 'dsh-lite-bridge: detach');
    }
  });
}
