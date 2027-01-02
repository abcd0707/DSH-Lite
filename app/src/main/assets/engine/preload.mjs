import http from 'node:http';
import fs from 'node:fs';
import crypto from 'node:crypto';
import os from 'node:os';
import util from 'node:util';
import { createRequire } from 'node:module';
import { execFileSync } from 'node:child_process';

const RUN_DIR = '/run/app';
const READY = `${RUN_DIR}/ready.json`;
const HEARTBEAT = `${RUN_DIR}/heartbeat`;
const API = 1;
const BRIDGE = 'm2.4-0.2.1';
const DSH_PKG = '/opt/dsh/node_modules/@deepseek-ai/dsh/package.json';
const START_TIMEOUT_MS = 100_000;
const PI_AI_NS = 'llm-pi-ai';
const sessionCreateRequests = new Map();
const interactionSockets = new Map();
const pendingInteractions = new Map();
let interactionSequence = 0;
const INTERACTION_TIMEOUT_MS = 10 * 60 * 1000;
const DEEPSEEK_ROUTE = 'deepseek-official';
const DEEPSEEK_KEY_REF = 'DEEPSEEK_API_KEY';
const PROVIDER_PROTOCOLS = [
  'openai-completions',
  'openai-responses',
  'anthropic-messages',
  'google-generative-ai',
];
const PROVIDER_ROUTE_PATTERN = /^[a-z][a-z0-9]*(?:-[a-z0-9]+)*$/;

fs.mkdirSync(RUN_DIR, { recursive: true });

// 这个文件通过 `node --import` 先于 DSH CLI 运行，和 DSH 在同一个进程里。
// 它提供 App 用的 /v1；DSH 服务由同进程的 Cordis 插件 dsh-lite-bridge 暴露在
// globalThis.__dshLiteBridge 上。这样不用从 Node 再 spawn 一个 Node。
const rawStderr = process.stderr.write.bind(process.stderr);

function log(message) {
  rawStderr(`[engine] ${message}\n`);
}

function redact(text) {
  return String(text)
    .replace(/token=[A-Za-z0-9._~-]+/g, 'token=<redacted>')
    .replace(/Bearer\s+\S+/g, 'Bearer <redacted>');
}

let dshVersion = null;
try {
  dshVersion = JSON.parse(fs.readFileSync(DSH_PKG, 'utf8')).version || null;
} catch {
  dshVersion = null;
}
if (!dshVersion) {
  log(`无法读取 DSH 版本：${DSH_PKG}`);
  process.exit(1);
}

const requireFromDsh = createRequire('/opt/dsh/package.json');
const { WebSocketServer } = requireFromDsh('ws');
const terminalSessions = new Set();

let nodePty = null;
function getNodePty() {
  if (!nodePty) nodePty = requireFromDsh('node-pty');
  return nodePty;
}

function firstLine(cmd, args) {
  try {
    const out = execFileSync(cmd, args, {
      encoding: 'utf8',
      timeout: 5000,
      stdio: ['ignore', 'pipe', 'ignore'],
    });
    return out.trim().split('\n')[0] || null;
  } catch {
    return null;
  }
}

function readOs() {
  try {
    const lines = fs.readFileSync('/etc/os-release', 'utf8').split('\n');
    const line = lines.find((l) => l.startsWith('PRETTY_NAME=')) || lines.find((l) => l.startsWith('NAME='));
    if (!line) return null;
    return line.slice(line.indexOf('=') + 1).replace(/^"|"$/g, '');
  } catch {
    return null;
  }
}

function getBridge() {
  const bridge = globalThis.__dshLiteBridge;
  return bridge && bridge.sessionController ? bridge : null;
}

function contentText(content) {
  if (!Array.isArray(content)) return '';
  return content
    .filter((block) => block && block.type === 'text' && typeof block.text === 'string')
    .map((block) => block.text)
    .join('');
}

function contentReasoning(content) {
  if (!Array.isArray(content)) return '';
  return content
    .filter((block) => block && block.type === 'reasoning' && typeof block.text === 'string')
    .map((block) => block.text)
    .join('');
}

function contentParts(content) {
  if (!Array.isArray(content)) return [];
  return content.filter((block) => block && typeof block === 'object');
}

const token = crypto.randomBytes(24).toString('hex');
const startedAt = Date.now();
let httpPort = 0;
let dshReady = false;
let readyWritten = false;
let heartbeatTimer = null;
let startupTimer = null;

function probe() {
  return {
    os: readOs(),
    kernel: os.release(),
    arch: process.arch,
    node: process.version,
    uid: String(process.getuid()),
    mali: fs.existsSync('/dev/mali0'),
    kgsl: fs.existsSync('/dev/kgsl-3d0'),
    blender: firstLine('blender', ['--version']),
    dsh: dshVersion,
    dshRunning: dshReady,
    bridgeReady: !!getBridge(),
  };
}

function memorySnapshot() {
  const result = {
    rssBytes: 0,
    heapUsedBytes: 0,
    heapTotalBytes: 0,
    externalBytes: 0,
    arrayBuffersBytes: 0,
    maxHeapBytes: 0,
    limitBytes: 0,
    source: 'node',
  };
  try {
    const mem = process.memoryUsage();
    result.rssBytes = mem.rss;
    result.heapUsedBytes = mem.heapUsed;
    result.heapTotalBytes = mem.heapTotal;
    result.externalBytes = mem.external;
    result.arrayBuffersBytes = mem.arrayBuffers || 0;
    const limits = process.resourceUsage ? null : null;
    void limits;
    try {
      // Node 24 exposes the current V8 heap limit via v8.getHeapStatistics().
      const v8 = requireFromDsh('node:v8');
      const stats = v8.getHeapStatistics();
      result.maxHeapBytes = stats.heap_size_limit || 0;
    } catch {
      // ignore
    }
  } catch {
    // ignore
  }
  try {
    // /proc/self/status 的 VmRSS 是内核视角的本进程常驻内存（包含原生库）。
    const status = fs.readFileSync('/proc/self/status', 'utf8');
    const vmRss = status.match(/^VmRSS:\s+(\d+)\s+kB/m);
    if (vmRss) result.rssBytes = Number(vmRss[1]) * 1024;
    const vmHwm = status.match(/^VmHWM:\s+(\d+)\s+kB/m);
    if (vmHwm) result.peakRssBytes = Number(vmHwm[1]) * 1024;
  } catch {
    // ignore
  }
  try {
    const raw = fs.readFileSync('/proc/self/limits', 'utf8');
    const as = raw.match(/^Max address space\s+(\S+)/m);
    if (as && as[1] !== 'unlimited') result.limitBytes = Number(as[1]);
    else result.limitBytes = 0;
  } catch {
    // ignore
  }
  return result;
}

function send(res, status, body) {
  const text = JSON.stringify(body);
  res.writeHead(status, {
    'content-type': 'application/json; charset=utf-8',
    'content-length': Buffer.byteLength(text),
  });
  res.end(text);
}

function readJsonBody(req) {
  return new Promise((resolve, reject) => {
    let data = '';
    req.setEncoding('utf8');
    req.on('data', (chunk) => {
      data += chunk;
      if (data.length > 1024 * 1024) {
        reject(new Error('body too large'));
        req.destroy();
      }
    });
    req.on('end', () => {
      try {
        resolve(data ? JSON.parse(data) : {});
      } catch {
        reject(new Error('invalid json'));
      }
    });
    req.on('error', reject);
  });
}

function slugifyProvider(text) {
  return String(text || '')
    .toLowerCase()
    .split(/[^a-z0-9]+/)
    .filter(Boolean)
    .join('-')
    .slice(0, 24)
    .replace(/-+$/g, '');
}

function newProviderId(name, baseURL, taken) {
  let slug = slugifyProvider(name);
  if (!slug) {
    try {
      const labels = new URL(String(baseURL)).hostname.split('.').filter(Boolean);
      if (labels.length > 1 && !/^\d+$/.test(labels[labels.length - 1])) labels.pop();
      if (labels.length > 1 && (labels[0] === 'api' || labels[0] === 'www')) labels.shift();
      slug = slugifyProvider(labels.join('-'));
    } catch {
      // 让后面的默认 slug 接管。
    }
  }
  if (!slug) slug = 'channel';
  let id = `custom-${slug}`;
  for (let n = 2; taken.has(id); n++) id = `custom-${slug}-${n}`;
  return id;
}

function deriveProviderKeyRef(route) {
  return `${route.toUpperCase().replace(/[^A-Z0-9]+/g, '_')}_API_KEY`;
}

function normalizeBaseURL(raw, api) {
  let url = String(raw || '').trim();
  if (!url) throw new Error('Base URL 不能为空');
  url = url.replace(/\/+$/g, '');
  for (const suffix of ['/chat/completions', '/completions', '/responses', '/v1/messages', '/messages']) {
    if (url.toLowerCase().endsWith(suffix)) {
      url = url.slice(0, -suffix.length);
      break;
    }
  }
  if (api === 'anthropic-messages' && url.toLowerCase().endsWith('/v1')) {
    url = url.slice(0, -3);
  }
  url = url.replace(/\/+$/g, '');
  let parsed;
  try {
    parsed = new URL(url);
  } catch {
    throw new Error('Base URL 格式不正确');
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    throw new Error('Base URL 只支持 http/https');
  }
  if (parsed.search || parsed.hash) throw new Error('Base URL 不能带 query 或 fragment');
  return url;
}

function providerSettings(bridge) {
  const row = bridge.settings.describe({ redactSecrets: true }).find((entry) => entry.ns === PI_AI_NS);
  const value = row && row.value && typeof row.value === 'object' ? row.value : {};
  const providers = value.providers && typeof value.providers === 'object' ? value.providers : {};
  return { row, providers };
}

function sanitizeProviderModels(input) {
  if (!Array.isArray(input) || input.length === 0) throw new Error('至少需要一个模型');
  const seen = new Set();
  const result = [];
  for (const entry of input) {
    if (!entry || typeof entry !== 'object') continue;
    const id = typeof entry.id === 'string' ? entry.id.trim() : '';
    if (!id) throw new Error('模型 ID 不能为空');
    if (seen.has(id)) throw new Error(`模型重复：${id}`);
    seen.add(id);
    const model = { id, name: typeof entry.name === 'string' && entry.name.trim() ? entry.name.trim() : id };
    if (Number.isSafeInteger(entry.contextWindow) && entry.contextWindow > 0) model.contextWindow = entry.contextWindow;
    if (Number.isSafeInteger(entry.maxTokens) && entry.maxTokens > 0) model.maxTokens = entry.maxTokens;
    const input = Array.isArray(entry.input)
      ? entry.input.filter((value) => value === 'text' || value === 'image')
      : [];
    // DSH Go 新建模型默认 text + image；自定义路由没有内置目录可继承时也要给出模态。
    model.input = input.length ? input : ['text', 'image'];
    if (entry.reasoningEfforts !== undefined) model.reasoningEfforts = entry.reasoningEfforts;
    result.push(model);
  }
  if (!result.length) throw new Error('至少需要一个模型');
  return result;
}

function providerDirectory(bridge) {
  try {
    return bridge.llm.listConfigurableProviders();
  } catch {
    return [];
  }
}

async function summarizeProvider(bridge, id, profile, activeSet, directory) {
  const apiKeyEnv = typeof profile.apiKeyEnv === 'string' && profile.apiKeyEnv ? profile.apiKeyEnv : null;
  let keyConfigured = null;
  if (apiKeyEnv) {
    try {
      keyConfigured = !!((await bridge.credentials.describe(apiKeyEnv))?.configured);
    } catch {
      keyConfigured = false;
    }
  }
  const active = activeSet.has(id);
  const editable = !!(profile.api && profile.baseURL && Array.isArray(profile.models) && profile.models.length > 0);
  const entry = (directory || []).find((provider) => provider.provider === id);
  let health = 'ready';
  if (entry?.error) health = 'misconfigured';
  else if (apiKeyEnv && keyConfigured === false) health = 'missingKey';
  else if (!active) health = 'inactive';
  return {
    id,
    name: profile.displayName || id,
    api: profile.api || null,
    baseURL: profile.baseURL || null,
    apiKeyEnv,
    keyConfigured,
    active,
    editable,
    removable: true,
    health,
    error: entry?.error || null,
    models: Array.isArray(profile.models) ? profile.models : [],
  };
}

async function buildProvidersResponse(bridge) {
  const { row, providers } = providerSettings(bridge);
  const activeSet = new Set(bridge.llm.listProviders().map((provider) => provider.id));
  const directory = providerDirectory(bridge);
  const summaries = [];
  for (const [id, profile] of Object.entries(providers)) {
    if (!id || !profile || typeof profile !== 'object') continue;
    summaries.push(await summarizeProvider(bridge, id, profile, activeSet, directory));
  }
  let deepseekConfigured = false;
  try {
    deepseekConfigured = !!((await bridge.credentials.describe(DEEPSEEK_KEY_REF))?.configured);
  } catch {
    deepseekConfigured = false;
  }
  return {
    supported: true,
    writable: bridge.settings.writable !== false,
    revision: row?.revision ?? 0,
    official: [
      {
        id: DEEPSEEK_ROUTE,
        provider: DEEPSEEK_ROUTE,
        name: 'DeepSeek 官方',
        keyRef: DEEPSEEK_KEY_REF,
        configured: deepseekConfigured,
      },
    ],
    providers: summaries,
    catalog: directory.map((entry) => ({
      provider: entry.provider,
      displayName: entry.displayName,
      settingsNs: entry.settingsNs,
      settingsPath: entry.settingsPath,
      declared: entry.declared,
      defaultBaseURL: entry.defaultBaseURL,
      nativeAuth: entry.nativeAuth,
      error: entry.error,
    })),
  };
}

async function waitForProvider(bridge, route, timeoutMs = 5000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      if (bridge.llm.listProviders().some((provider) => provider.id === route)) return true;
    } catch {
      return false;
    }
    await new Promise((resolve) => setTimeout(resolve, 200));
  }
  return false;
}

function sendWs(ws, payload) {
  if (ws.readyState !== 1) return;
  try {
    ws.send(JSON.stringify(payload));
  } catch {
    // 客户端已断开；由 close 处理。
  }
}

function terminalInteger(value, min, max) {
  const n = Number(value);
  if (!Number.isFinite(n)) return null;
  const i = Math.floor(n);
  return i >= min && i <= max ? i : null;
}

function handleTerminalSocket(ws) {
  let proc = null;
  let terminalCwd = '/root/work';
  try {
    const shell = fs.existsSync('/bin/bash') ? '/bin/bash' : '/bin/sh';
    terminalCwd = fs.existsSync('/root/work') ? '/root/work' : '/root';
    const env = {
      ...process.env,
      TERM: 'xterm-256color',
      COLORTERM: 'truecolor',
      LANG: process.env.LANG || 'C.UTF-8',
      LC_ALL: process.env.LC_ALL || 'C.UTF-8',
      HOME: '/root',
      USER: 'root',
      LOGNAME: 'root',
      SHELL: shell,
    };
    proc = getNodePty().spawn(shell, shell.endsWith('/bash') ? ['-l'] : [], {
      name: 'xterm-256color',
      cols: 80,
      rows: 24,
      cwd: terminalCwd,
      env,
    });
  } catch (error) {
    sendWs(ws, { type: 'error', message: `终端启动失败：${error?.message || error}` });
    try {
      ws.close();
    } catch {
      // ignore
    }
    return;
  }

  terminalSessions.add(proc);
  log(`终端已启动（pid ${proc.pid}，${terminalCwd}）`);
  sendWs(ws, { type: 'ready', pid: proc.pid, cwd: terminalCwd });

  proc.onData((data) => sendWs(ws, { type: 'output', data }));
  proc.onExit(({ exitCode, signal }) => {
    terminalSessions.delete(proc);
    sendWs(ws, { type: 'exit', code: exitCode, signal });
    try {
      ws.close();
    } catch {
      // ignore
    }
  });

  ws.on('message', (raw) => {
    let message;
    try {
      message = JSON.parse(String(raw));
    } catch {
      return;
    }
    if (!message || typeof message !== 'object') return;
    if (message.type === 'input' && typeof message.data === 'string') {
      if (message.data.length <= 64 * 1024) proc.write(message.data);
      return;
    }
    if (message.type === 'resize') {
      const cols = terminalInteger(message.cols, 20, 500);
      const rows = terminalInteger(message.rows, 5, 300);
      if (cols && rows) {
        try {
          proc.resize(cols, rows);
        } catch {
          // pty 可能已经退出；由 exit 处理。
        }
      }
      return;
    }
    if (message.type === 'ping') sendWs(ws, { type: 'pong' });
  });

  const close = () => {
    terminalSessions.delete(proc);
    try {
      proc.kill();
    } catch {
      // 已经退出。
    }
  };
  ws.on('close', close);
  ws.on('error', close);
}

function mapDurableEvent(ws, event) {
  if (!event || typeof event !== 'object') return;
  const data = event.data || {};
  switch (event.type) {
    case 'user/message': {
      // 只显示真人输入；DSH 注入的 synthetic user/message 不进聊天记录。
      if (data.source && data.source.kind !== 'user') return;
      const text = contentText(data.content);
      if (text) sendWs(ws, {
        type: 'user.message',
        text,
        seq: event.seq ?? null,
        time: event.time ?? null,
      });
      return;
    }
    case 'assistant/message': {
      const content = data.message?.content;
      const text = contentText(content);
      const reasoning = contentReasoning(content);
      if (text || reasoning || data.usage) {
        const source = data.message?.source;
        sendWs(ws, {
          type: 'assistant.message',
          text,
          reasoning,
          content: contentParts(content),
          ...(data.usage === undefined ? {} : { usage: data.usage }),
          ...(data.contextPressure === undefined ? {} : { contextPressure: data.contextPressure }),
          ...(data.interrupted === true ? { interrupted: true } : {}),
          ...(source && typeof source === 'object'
            ? { model: { provider: source.provider ?? null, model: source.model ?? null } }
            : {}),
          seq: event.seq ?? null,
          time: event.time ?? null,
        });
      }
      return;
    }
    case 'tool/call':
      sendWs(ws, {
        type: 'tool.call',
        callId: data.callId || null,
        name: data.name || 'tool',
        arguments: data.arguments || '',
        seq: event.seq ?? null,
        time: event.time ?? null,
        turn: data.turn ?? null,
        step: data.step ?? null,
      });
      return;
    case 'tool/result':
      sendWs(ws, {
        type: 'tool.result',
        callId: data.message?.toolCallId || null,
        text: contentText(data.message?.content),
        parts: contentParts(data.message?.content),
        isError: !!data.message?.isError,
        ...(data.error === undefined ? {} : { error: data.error }),
        ...(data.meta === undefined ? {} : { meta: data.meta }),
        seq: event.seq ?? null,
        time: event.time ?? null,
      });
      return;
    case 'turn/start':
      sendWs(ws, {
        type: 'turn.started',
        turn: data.turn ?? null,
        seq: event.seq ?? null,
        time: event.time ?? null,
      });
      return;
    case 'turn/end': {
      const reason = data.reason ?? null;
      sendWs(ws, {
        type: 'turn.finished',
        turn: data.turn ?? null,
        reason,
        seq: event.seq ?? null,
        time: event.time ?? null,
      });
      if (reason && reason.kind === 'error') {
        const message = reason.error?.message || reason.message || '模型请求失败';
        sendWs(ws, { type: 'error', message });
      }
      return;
    }
    case 'llm/retry':
      sendWs(ws, {
        type: 'llm.retry',
        turn: data.turn ?? null,
        step: data.step ?? null,
        provider: data.provider ?? null,
        retry: data.retry ?? 0,
        maxRetries: data.maxRetries ?? null,
        delayMs: data.delayMs ?? null,
        mode: data.mode ?? null,
        ...(data.failure === undefined ? {} : { failure: data.failure }),
        seq: event.seq ?? null,
        time: event.time ?? null,
      });
      return;
    case 'model/selection':
      sendWs(ws, {
        type: 'model.changed',
        selection: data,
        seq: event.seq ?? null,
        time: event.time ?? null,
      });
      return;
    case 'permission/preset':
      sendWs(ws, {
        type: 'permission.changed',
        preset: data.preset ?? null,
        seq: event.seq ?? null,
        time: event.time ?? null,
      });
      return;
    case 'deliverables/presented': {
      // AI 通过 present 工具交付的文件；App 在聊天里显示文件卡片并可交外部应用打开。
      const files = Array.isArray(data.files) ? data.files.filter((file) => file && typeof file.path === 'string') : [];
      if (files.length === 0) return;
      sendWs(ws, {
        type: 'deliverables.presented',
        turn: data.turn ?? null,
        callId: data.callId ?? null,
        files: files.map((file) => ({
          path: file.path,
          ...(file.description ? { description: file.description } : {}),
        })),
        seq: event.seq ?? null,
        time: event.time ?? null,
      });
      return;
    }
    case 'session/title':
      if (typeof data.title === 'string' && data.title) {
        sendWs(ws, {
          type: 'session.title',
          title: data.title,
          seq: event.seq ?? null,
          time: event.time ?? null,
        });
      }
      return;
    default:
      // system/developer/request/compaction 等事件不直接进入聊天 UI。
      return;
  }
}

function mapAssistantStream(ws, frame) {
  if (!frame || typeof frame !== 'object') return;
  switch (frame.type) {
    case 'start':
      sendWs(ws, {
        type: 'assistant.start',
        attemptId: frame.attemptId || null,
        turn: frame.turn ?? null,
        step: frame.step ?? null,
      });
      return;
    case 'chunk': {
      const chunk = frame.chunk;
      if (chunk && chunk.type === 'text-delta' && typeof chunk.text === 'string') {
        sendWs(ws, { type: 'assistant.delta', text: chunk.text });
      }
      if (chunk && chunk.type === 'reasoning-delta' && typeof chunk.text === 'string') {
        sendWs(ws, { type: 'assistant.reasoning.delta', text: chunk.text });
      }
      if (chunk && chunk.type === 'tool-call-delta') {
        sendWs(ws, {
          type: 'assistant.tool.delta',
          id: chunk.id ?? null,
          name: chunk.name ?? null,
          argumentsDelta: chunk.argumentsDelta ?? '',
        });
      }
      return;
    }
    case 'end':
      sendWs(ws, { type: 'assistant.end', outcome: frame.outcome ?? null });
      return;
    default:
      return;
  }
}

function handleFollowFrame(ws, frame) {
  if (!frame || typeof frame !== 'object') return;
  if (frame.type === 'snapshot') {
    sendWs(ws, { type: 'snapshot.started' });
    const values = frame.projections?.values;
    if (values && typeof values === 'object') {
      const permission = values.permissions?.currentValue;
      if (typeof permission === 'string' && permission) {
        sendWs(ws, { type: 'permission.changed', preset: permission });
      }
      const title = values.title?.title;
      if (typeof title === 'string' && title) {
        sendWs(ws, { type: 'session.title', title });
      }
    }
    for (const record of frame.records || []) {
      if (record?.type === 'event') mapDurableEvent(ws, record.event);
    }
    sendWs(ws, { type: 'snapshot.finished' });
    return;
  }
  if (frame.type === 'event') {
    mapDurableEvent(ws, frame.event);
    return;
  }
  if (frame.type === 'assistant-stream') {
    mapAssistantStream(ws, frame.frame);
  }
}

function addInteractionSocket(sessionId, ws) {
  let sockets = interactionSockets.get(sessionId);
  if (!sockets) {
    sockets = new Set();
    interactionSockets.set(sessionId, sockets);
  }
  sockets.add(ws);
}

function removeInteractionSocket(sessionId, ws) {
  const sockets = interactionSockets.get(sessionId);
  if (!sockets) return;
  sockets.delete(ws);
  if (sockets.size === 0) interactionSockets.delete(sessionId);
}

function emitInteraction(sessionId, payload) {
  const sockets = interactionSockets.get(sessionId);
  if (!sockets) return 0;
  let delivered = 0;
  for (const socket of [...sockets]) {
    if (socket.readyState === 1) {
      sendWs(socket, payload);
      delivered += 1;
    }
  }
  return delivered;
}

/**
 * 把一个来自 DSH 的审批/提问请求送到当前会话的 App WebSocket，并等待用户回答。
 * 返回 null 表示没有客户端应答（由 DSH 的 next() 继续走失败关闭路径）。
 */
function askInteraction(kind, sessionId, payload, signal) {
  if (!sessionId) return Promise.resolve(null);
  const sockets = interactionSockets.get(sessionId);
  if (!sockets || sockets.size === 0) return Promise.resolve(null);
  const id = `interaction-${++interactionSequence}`;
  return new Promise((resolve) => {
    let finished = false;
    let timer = null;
    const finish = (value) => {
      if (finished) return;
      finished = true;
      if (timer) clearTimeout(timer);
      if (signal) {
        try {
          signal.removeEventListener('abort', onAbort);
        } catch {
          // ignore
        }
      }
      pendingInteractions.delete(id);
      emitInteraction(sessionId, { type: 'interaction.cancelled', id });
      resolve(value);
    };
    const onAbort = () => finish(null);
    const entry = {
      id,
      kind,
      sessionId,
      frame: {
        type: 'interaction.request',
        id,
        kind,
        sessionId,
        ...payload,
      },
      finish,
    };
    pendingInteractions.set(id, entry);
    if (signal) {
      if (signal.aborted) {
        finish(null);
        return;
      }
      signal.addEventListener('abort', onAbort, { once: true });
    }
    timer = setTimeout(() => finish(null), INTERACTION_TIMEOUT_MS);
    if (emitInteraction(sessionId, entry.frame) === 0) finish(null);
  });
}

globalThis.__dshLiteAskInteraction = askInteraction;

async function handleEventSocket(ws, sessionId) {
  const bridge = getBridge();
  if (!bridge) {
    sendWs(ws, { type: 'error', message: 'bridge not ready' });
    ws.close();
    return;
  }

  const controller = new AbortController();
  ws.on('close', () => {
    controller.abort();
    removeInteractionSocket(sessionId, ws);
  });
  ws.on('error', () => controller.abort());
  addInteractionSocket(sessionId, ws);
  sendWs(ws, { type: 'connected', sessionId });
  for (const pending of pendingInteractions.values()) {
    if (pending.sessionId === sessionId) sendWs(ws, pending.frame);
  }

  try {
    const frames = await bridge.sessionController.follow(
      {
        address: { kind: 'session', sessionId },
        activate: true,
        assistantStream: true,
        maxMessages: 100,
      },
      controller.signal,
    );
    for await (const frame of frames) {
      if (ws.readyState !== 1) break;
      handleFollowFrame(ws, frame);
    }
  } catch (error) {
    if (!controller.signal.aborted) {
      sendWs(ws, { type: 'error', message: String(error?.message || error) });
    }
    try {
      ws.close();
    } catch {
      // ignore
    }
  }
}

async function handleHttp(req, res) {
  if (req.headers.authorization !== `Bearer ${token}`) {
    send(res, 401, { error: 'unauthorized' });
    return;
  }
  const url = new URL(req.url, 'http://127.0.0.1');
  const pathname = url.pathname;

  if (req.method === 'GET' && pathname === '/v1/meta') {
    const bridge = getBridge();
    send(res, 200, {
      api: API,
      engine: { dsh: dshVersion, bridge: BRIDGE },
      pid: process.pid,
      node: process.version,
      dsh: { running: dshReady, version: dshVersion },
      bridgeReady: !!bridge,
    });
    return;
  }
  if (req.method === 'GET' && pathname === '/v1/probe') {
    send(res, 200, probe());
    return;
  }
  if (req.method === 'GET' && pathname === '/v1/memory') {
    send(res, 200, memorySnapshot());
    return;
  }
  if (pathname === '/v1/extensions' && req.method === 'GET') {
    const ext = globalThis.__dshLiteExt;
    if (!ext) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    try {
      const [plugins, skills] = await Promise.all([
        ext.listPlugins().catch((error) => ({ error: String(error?.message || error) })),
        ext.listSkills().catch((error) => ({ error: String(error?.message || error) })),
      ]);
      send(res, 200, {
        plugins: Array.isArray(plugins) ? plugins : [],
        skills: Array.isArray(skills) ? skills : [],
        errors: [
          ...(plugins?.error ? [plugins.error] : []),
          ...(skills?.error ? [skills.error] : []),
        ],
      });
    } catch (error) {
      send(res, 500, { error: String(error?.message || error) });
    }
    return;
  }
  if (pathname === '/v1/extensions/plugin' && req.method === 'POST') {
    const ext = globalThis.__dshLiteExt;
    if (!ext) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    try {
      const body = await readJsonBody(req);
      const id = String(body?.id || '');
      const enabled = body?.enabled === true;
      if (!id) {
        send(res, 400, { error: 'missing_id' });
        return;
      }
      await ext.setPluginEnabled(id, enabled);
      send(res, 200, { ok: true });
    } catch (error) {
      send(res, 500, { error: String(error?.message || error) });
    }
    return;
  }
  // 内置文件管理器：列出/读取/删除/创建目录，限制在 /root/work 与 /sdcard 之内。
  const fmBase = '/v1/files';
  if (pathname === fmBase && req.method === 'GET') {
    const fsp = await import('node:fs/promises');
    const nodePath = await import('node:path');
    const requested = url.searchParams.get('path') || '/root/work';
    const root = nodePath.resolve('/root/work');
    const target = nodePath.resolve(requested);
    const allowed = target === root || target.startsWith(root + '/') ||
      target === '/sdcard' || target.startsWith('/sdcard/');
    if (!allowed) {
      send(res, 403, { error: 'forbidden' });
      return;
    }
    try {
      const entries = await fsp.readdir(target, { withFileTypes: true });
      const items = entries.map((e) => ({
        name: e.name,
        path: nodePath.join(target, e.name),
        directory: e.isDirectory(),
        size: e.isFile() ? Number(e.size || 0) : 0,
      })).sort((a, b) => (a.directory === b.directory ? a.name.localeCompare(b.name) : a.directory ? -1 : 1));
      send(res, 200, { path: target, entries: items });
    } catch (error) {
      send(res, 400, { error: String(error?.message || error) });
    }
    return;
  }
  if (pathname === fmBase + '/delete' && req.method === 'POST') {
    const fsp = await import('node:fs/promises');
    const nodePath = await import('node:path');
    const body = await readJsonBody(req);
    const target = nodePath.resolve(String(body?.path || ''));
    const allowed = target.startsWith('/root/work/') || target.startsWith('/sdcard/');
    if (!allowed || target === '/root/work' || target === '/sdcard') {
      send(res, 403, { error: 'forbidden' });
      return;
    }
    try {
      await fsp.rm(target, { recursive: true, force: true });
      send(res, 200, { ok: true });
    } catch (error) {
      send(res, 400, { error: String(error?.message || error) });
    }
    return;
  }
  if (pathname === fmBase + '/mkdir' && req.method === 'POST') {
    const fsp = await import('node:fs/promises');
    const nodePath = await import('node:path');
    const body = await readJsonBody(req);
    const target = nodePath.resolve(String(body?.path || ''));
    const allowed = (target === '/root/work' || target.startsWith('/root/work/')) &&
      target !== '/root/work';
    if (!allowed) {
      send(res, 403, { error: 'forbidden' });
      return;
    }
    try {
      await fsp.mkdir(target, { recursive: true });
      send(res, 200, { ok: true });
    } catch (error) {
      send(res, 400, { error: String(error?.message || error) });
    }
    return;
  }
  if (pathname === fmBase + '/read' && req.method === 'GET') {
    const fsp = await import('node:fs/promises');
    const nodePath = await import('node:path');
    const target = nodePath.resolve(url.searchParams.get('path') || '');
    const allowed = target.startsWith('/root/work/') || target.startsWith('/sdcard/');
    if (!allowed) {
      send(res, 403, { error: 'forbidden' });
      return;
    }
    try {
      const stat = await fsp.stat(target);
      if (stat.size > 512 * 1024) {
        send(res, 413, { error: 'file_too_large' });
        return;
      }
      const content = await fsp.readFile(target, 'utf8');
      send(res, 200, { path: target, content });
    } catch (error) {
      send(res, 400, { error: String(error?.message || error) });
    }
    return;
  }
  if (pathname === fmBase + '/write' && req.method === 'POST') {
    const fsp = await import('node:fs/promises');
    const nodePath = await import('node:path');
    const body = await readJsonBody(req);
    const target = nodePath.resolve(String(body?.path || ''));
    if (!target.startsWith('/root/work/')) {
      send(res, 403, { error: 'forbidden' });
      return;
    }
    try {
      await fsp.mkdir(nodePath.dirname(target), { recursive: true });
      await fsp.writeFile(target, Buffer.from(String(body?.base64 || ''), 'base64'));
      send(res, 200, { ok: true, path: target });
    } catch (error) {
      send(res, 400, { error: String(error?.message || error) });
    }
    return;
  }

  if (pathname === '/v1/providers') {
    const bridge = getBridge();
    if (!bridge?.settings || !bridge?.llm) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (req.method === 'GET') {
      send(res, 200, await buildProvidersResponse(bridge));
      return;
    }
    if (req.method === 'POST') {
      const body = await readJsonBody(req);
      const { row, providers } = providerSettings(bridge);
      const existingId = typeof body.id === 'string' && body.id.trim() ? body.id.trim() : null;
      const existing = existingId ? providers[existingId] : null;
      if (existingId && !PROVIDER_ROUTE_PATTERN.test(existingId)) {
        send(res, 400, { error: 'invalid_provider_id', message: '提供商 ID 只能包含小写字母、数字和短横线' });
        return;
      }
      if (existingId && !existing) {
        send(res, 404, { error: 'provider_not_found', message: '提供商不存在' });
        return;
      }
      const route = existingId || newProviderId(body.name, body.baseURL, new Set(Object.keys(providers)));
      if (!PROVIDER_ROUTE_PATTERN.test(route)) {
        send(res, 400, { error: 'invalid_provider_id', message: '无法生成合法的提供商 ID' });
        return;
      }
      const name = ((typeof body.name === 'string' ? body.name.trim() : '') || existing?.displayName || route).slice(0, 64);
      const api = typeof body.api === 'string' && body.api ? body.api : existing?.api;
      if (!PROVIDER_PROTOCOLS.includes(api)) {
        send(res, 400, { error: 'invalid_protocol', message: '不支持的 API 协议' });
        return;
      }
      const rawBaseURL = typeof body.baseURL === 'string' && body.baseURL ? body.baseURL : existing?.baseURL;
      const baseURL = normalizeBaseURL(rawBaseURL, api);
      const models = sanitizeProviderModels(body.models !== undefined ? body.models : existing?.models);
      const apiKey = typeof body.apiKey === 'string' ? body.apiKey.trim() : '';
      const keyRef = existing?.apiKeyEnv || (apiKey ? deriveProviderKeyRef(route) : null);
      const profile = { ...(existing || {}), displayName: name, api, baseURL, models };
      if (keyRef && (apiKey || existing?.apiKeyEnv)) profile.apiKeyEnv = keyRef;
      const requestedIdle = Number(body.streamIdleTimeoutMs);
      if (Number.isSafeInteger(requestedIdle) && requestedIdle > 0) {
        profile.streamIdleTimeoutMs = requestedIdle;
      } else if (profile.streamIdleTimeoutMs == null || Number(profile.streamIdleTimeoutMs) >= 300000) {
        // 与桥插件启动迁移一致：缩短自建渠道空闲检测，尽快进入 DSH 的自动重试。
        profile.streamIdleTimeoutMs = 60000;
      }
      if (body.headers !== undefined) {
        if (body.headers && typeof body.headers === 'object' && !Array.isArray(body.headers)) {
          profile.headers = body.headers;
        } else {
          delete profile.headers;
        }
      }
      await bridge.settings.mutate(
        PI_AI_NS,
        [{ op: 'set', path: ['providers', route], value: profile }],
        body.expectedRevision ?? row?.revision,
      );
      if (apiKey && profile.apiKeyEnv) {
        await bridge.credentials.set(profile.apiKeyEnv, apiKey);
      }
      await waitForProvider(bridge, route);
      const after = providerSettings(bridge);
      const activeSet = new Set(bridge.llm.listProviders().map((provider) => provider.id));
      const directory = providerDirectory(bridge);
      const summary = await summarizeProvider(bridge, route, after.providers[route] || profile, activeSet, directory);
      send(res, 200, { ok: true, id: route, provider: summary, keySaved: !!apiKey });
      return;
    }
    send(res, 405, { error: 'method_not_allowed' });
    return;
  }

  if (pathname === '/v1/providers/discover') {
    const bridge = getBridge();
    if (!bridge?.llm) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (req.method !== 'POST') {
      send(res, 405, { error: 'method_not_allowed' });
      return;
    }
    const body = await readJsonBody(req);
    const request = {};
    if (typeof body.provider === 'string' && body.provider) request.provider = body.provider;
    const api = typeof body.api === 'string' && body.api ? body.api : null;
    if (api) request.api = api;
    if (typeof body.baseURL === 'string' && body.baseURL) {
      request.baseURL = normalizeBaseURL(body.baseURL, api || 'openai-completions');
    }
    if (typeof body.apiKey === 'string' && body.apiKey.trim()) request.apiKey = body.apiKey.trim();
    if (!request.provider && !request.baseURL) {
      send(res, 400, { error: 'empty_discovery', message: '需要 provider 或 Base URL' });
      return;
    }
    try {
      const discovered = await bridge.llm.discoverModels(PI_AI_NS, request, AbortSignal.timeout(30000));
      if (discovered.length === 0) {
        send(res, 200, {
          models: [],
          error: `端点 ${request.baseURL}/models 返回了空的模型列表（HTTP 200），请检查服务端是否启用了模型`,
          code: 'EMPTY_MODEL_LIST',
        });
        return;
      }
      send(res, 200, {
        models: discovered.map((model) => ({
          id: model.id,
          ...(model.name === undefined ? {} : { name: model.name }),
          ...(model.contextWindow === undefined ? {} : { contextWindow: model.contextWindow }),
          ...(model.maxTokens === undefined ? {} : { maxTokens: model.maxTokens }),
          ...(model.inputModalities === undefined ? {} : { input: model.inputModalities }),
        })),
      });
    } catch (error) {
      // 把真实失败原因（连不上 / 401 / 404 / JSON 错误）回传给 App，
      // 避免只显示笼统的「没有发现模型」而无法定位。
      const message = String(error?.message || error);
      const code = String(error?.code || 'DISCOVERY_FAILED');
      send(res, 200, { models: [], error: message, code });
    }
    return;
  }

  if (pathname === '/v1/providers/delete') {
    const bridge = getBridge();
    if (!bridge?.settings) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (req.method !== 'POST') {
      send(res, 405, { error: 'method_not_allowed' });
      return;
    }
    const body = await readJsonBody(req);
    const id = typeof body.id === 'string' ? body.id.trim() : '';
    if (!id) {
      send(res, 400, { error: 'invalid_provider_id', message: '缺少提供商 ID' });
      return;
    }
    const { row, providers } = providerSettings(bridge);
    const profile = providers[id];
    if (!profile) {
      send(res, 404, { error: 'provider_not_found', message: '提供商不存在' });
      return;
    }
    await bridge.settings.mutate(
      PI_AI_NS,
      [{ op: 'unset', path: ['providers', id] }],
      body.expectedRevision ?? row?.revision,
    );
    const after = providerSettings(bridge).providers;
    const keyRef = profile.apiKeyEnv;
    if (typeof keyRef === 'string' && keyRef && !Object.values(after).some((entry) => entry?.apiKeyEnv === keyRef)) {
      try {
        await bridge.credentials.unset(keyRef);
      } catch (error) {
        log(`移除提供商凭据失败：${error?.message || error}`);
      }
    }
    send(res, 200, { ok: true });
    return;
  }

  if (pathname === '/v1/models') {
    const bridge = getBridge();
    if (!bridge?.modelController) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (req.method !== 'GET') {
      send(res, 405, { error: 'method_not_allowed' });
      return;
    }
    const catalog = await bridge.modelController.catalog();
    // 只报告 DSH 真实接受的 reasoningEffort。目录里没给 reasoning.efforts 的
    // 自定义渠道，用 resolveCallConfig 逐个试探候选档位，避免伪造档位导致
    // UNSUPPORTED_REASONING_EFFORT，也避免把思考深度整个藏掉。
    const candidates = ['off', 'minimal', 'low', 'medium', 'high', 'xhigh', 'max'];
    const effortNames = {
      off: '关闭', minimal: '极低', low: '低', medium: '中', high: '高', xhigh: '极高', max: '最大',
    };
    const probeEfforts = async (provider, model) => {
      const supported = [];
      for (const id of candidates) {
        try {
          await Promise.race([
            bridge.llm.resolveCallConfig({ provider, model, reasoningEffort: id }),
            new Promise((_, reject) => setTimeout(() => reject(new Error('probe timeout')), 1500)),
          ]);
          supported.push({ id, name: effortNames[id] || id });
        } catch {
          // 该档位不被此模型支持。
        }
      }
      return supported;
    };
    const groups = await Promise.all(catalog.groups.map(async (group) => ({
      id: group.id,
      name: group.name,
      models: await Promise.all(group.models.map(async (model) => {
        const declared = Array.isArray(model.reasoning?.efforts) ? model.reasoning.efforts : [];
        const efforts = declared.length > 1
          ? declared
          : await probeEfforts(group.id, model.id);
        return {
          id: model.id,
          name: model.name,
          ...(model.description === undefined ? {} : { description: model.description }),
          provider: group.id,
          efforts,
          ...(model.reasoning?.defaultEffort === undefined ? {} : { defaultEffort: model.reasoning.defaultEffort }),
          ...(model.badge === undefined ? {} : { badge: model.badge }),
        };
      })),
    })));
    send(res, 200, {
      default: catalog.default,
      routableProviders: catalog.routableProviders,
      groups,
      failures: catalog.failures,
    });
    return;
  }

  if (pathname === '/v1/permissions' && req.method === 'GET') {
    const bridge = getBridge();
    if (!bridge) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (!bridge.permissionPresets) {
      send(res, 503, { error: 'permission_presets_unavailable' });
      return;
    }
    send(res, 200, bridge.permissionPresets.catalog());
    return;
  }

  if (pathname === '/v1/default-model') {
    const bridge = getBridge();
    if (!bridge?.agentDefaultModel) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (req.method !== 'POST') {
      send(res, 405, { error: 'method_not_allowed' });
      return;
    }
    const body = await readJsonBody(req);
    const provider = typeof body.provider === 'string' ? body.provider.trim() : '';
    const model = typeof body.model === 'string' ? body.model.trim() : '';
    if (!provider || !model) {
      send(res, 400, { error: 'invalid_selection', message: '缺少 provider 或 model' });
      return;
    }
    const selection = {
      provider,
      model,
      ...(typeof body.reasoningEffort === 'string' && body.reasoningEffort
        ? { reasoningEffort: body.reasoningEffort }
        : {}),
    };
    await bridge.agentDefaultModel.saveSelection(selection);
    send(res, 200, { ok: true, selection });
    return;
  }

  const sessionModelMatch = pathname.match(/^\/v1\/sessions\/([^/]+)\/model$/);
  if (sessionModelMatch) {
    const bridge = getBridge();
    if (!bridge) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    const sessionId = decodeURIComponent(sessionModelMatch[1]);
    if (req.method === 'GET') {
      const result = await bridge.sessionController.projections(
        { sessionId },
        AbortSignal.timeout(10000),
      );
      const values = result && typeof result === 'object' && result.values && typeof result.values === 'object'
        ? result.values
        : {};
      const projection = values.modelSelection && typeof values.modelSelection === 'object'
        ? values.modelSelection
        : null;
      send(res, 200, { current: projection ? (projection.next ?? projection.lastUsed ?? null) : null });
      return;
    }
    if (req.method === 'POST') {
      const body = await readJsonBody(req);
      const provider = typeof body.provider === 'string' ? body.provider.trim() : '';
      const model = typeof body.model === 'string' ? body.model.trim() : '';
      if (!provider || !model) {
        send(res, 400, { error: 'invalid_selection', message: '缺少 provider 或 model' });
        return;
      }
      const selectionArg = {
        sessionId,
        provider,
        model,
        ...(typeof body.reasoningEffort === 'string' && body.reasoningEffort
          ? { reasoningEffort: body.reasoningEffort }
          : {}),
      };
      const selected = await bridge.sessionController.selectModel(selectionArg)
        .catch((error) => {
          if (!selectionArg.reasoningEffort || !/UNSUPPORTED_REASONING_EFFORT|does not support reasoning effort/i
            .test(String(error?.message || error))) throw error;
          delete selectionArg.reasoningEffort;
          return bridge.sessionController.selectModel(selectionArg);
        });
      send(res, 200, { selected: selected.selected });
      return;
    }
    send(res, 405, { error: 'method_not_allowed' });
    return;
  }

  if (pathname === '/v1/settings/deepseek') {
    const bridge = getBridge();
    if (!bridge?.credentials) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (req.method === 'GET') {
      const info = await bridge.credentials.describe('DEEPSEEK_API_KEY');
      send(res, 200, { configured: !!info?.configured, info });
      return;
    }
    if (req.method === 'POST') {
      const body = await readJsonBody(req);
      const apiKey = typeof body.apiKey === 'string' ? body.apiKey.trim() : '';
      if (!apiKey) {
        send(res, 400, { error: 'empty_api_key' });
        return;
      }
      await bridge.credentials.set('DEEPSEEK_API_KEY', apiKey);
      send(res, 200, { configured: true });
      return;
    }
    send(res, 405, { error: 'method_not_allowed' });
    return;
  }

  const sessionPermissionMatch = pathname.match(/^\/v1\/sessions\/([^/]+)\/permission$/);
  if (sessionPermissionMatch) {
    const bridge = getBridge();
    if (!bridge) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    const sessionId = decodeURIComponent(sessionPermissionMatch[1]);
    if (req.method === 'GET') {
      const result = await bridge.sessionController.projections(
        { sessionId },
        AbortSignal.timeout(10000),
      );
      const values = result && typeof result === 'object' && result.values && typeof result.values === 'object'
        ? result.values
        : {};
      const currentValue = values.permissions?.currentValue ?? null;
      send(res, 200, {
        currentValue,
        catalog: bridge.permissionPresets ? bridge.permissionPresets.catalog() : null,
      });
      return;
    }
    if (req.method === 'POST') {
      if (!bridge.permissionPresets) {
        send(res, 503, { error: 'permission_presets_unavailable' });
        return;
      }
      const body = await readJsonBody(req);
      const preset = typeof body.preset === 'string' && body.preset ? body.preset : '';
      if (!preset) {
        send(res, 400, { error: 'missing_preset', message: '缺少 preset' });
        return;
      }
      const result = await bridge.permissionPresets.setPreset({ sessionId, preset });
      send(res, 200, result);
      return;
    }
    send(res, 405, { error: 'method_not_allowed' });
    return;
  }

  const interactionMatch = pathname.match(/^\/v1\/sessions\/([^/]+)\/interaction$/);
  if (interactionMatch) {
    if (req.method !== 'POST') {
      send(res, 405, { error: 'method_not_allowed' });
      return;
    }
    const sessionId = decodeURIComponent(interactionMatch[1]);
    const body = await readJsonBody(req);
    const requestId = typeof body.requestId === 'string' ? body.requestId : '';
    const pending = pendingInteractions.get(requestId);
    if (!pending || pending.sessionId !== sessionId) {
      send(res, 404, { error: 'interaction_not_found', message: '该审批或提问已结束' });
      return;
    }
    if (pending.kind === 'approval') {
      const outcome = body.outcome;
      if (!['allowed-once', 'rejected', 'cancelled'].includes(outcome)) {
        send(res, 400, { error: 'invalid_outcome', message: '审批结果无效' });
        return;
      }
      pending.finish({ outcome });
      send(res, 200, { ok: true });
      return;
    }
    if (pending.kind === 'question') {
      if (!Array.isArray(body.answers)) {
        send(res, 400, { error: 'invalid_answers', message: '缺少回答内容' });
        return;
      }
      pending.finish({ answers: body.answers });
      send(res, 200, { ok: true });
      return;
    }
    send(res, 400, { error: 'unsupported_interaction' });
    return;
  }

  if (pathname === '/v1/sessions') {
    const bridge = getBridge();
    if (!bridge) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (req.method === 'GET') {
      const result = await bridge.sessionController.list({}, AbortSignal.timeout(10000));
      const archivedSessionIds = bridge.workspaceRegistry?.archivedSessionIds ?? [];
      send(res, 200, { ...result, archivedSessionIds });
      return;
    }
    if (req.method === 'POST') {
      const body = await readJsonBody(req);
      const cwd = typeof body.cwd === 'string' && body.cwd ? body.cwd : '/root/work';
      const provider = typeof body.provider === 'string' ? body.provider.trim() : '';
      const model = typeof body.model === 'string' ? body.model.trim() : '';
      const reasoningEffort = typeof body.reasoningEffort === 'string' ? body.reasoningEffort : '';
      if ((provider && !model) || (!provider && model)) {
        send(res, 400, { error: 'invalid_selection', message: 'provider 和 model 需要同时提供' });
        return;
      }
      const request = { cwd };
      if (typeof body.agentPreset === 'string' && body.agentPreset) request.agentPreset = body.agentPreset;
      const createKey = typeof body.clientRequestId === 'string' && body.clientRequestId
        ? body.clientRequestId
        : '';
      if (createKey) {
        const cached = sessionCreateRequests.get(createKey);
        if (cached) {
          try {
            send(res, 200, await cached);
          } catch (error) {
            sessionCreateRequests.delete(createKey);
            throw error;
          }
          return;
        }
      }
      const work = (async () => {
        const result = await bridge.sessionController.create(request);
        const sessionId = result.sessionId;
        let selected = null;
        if (provider && model) {
          const selectionArg = {
            sessionId,
            provider,
            model,
            ...(reasoningEffort ? { reasoningEffort } : {}),
          };
          // 自定义渠道可能没有声明 reasoningEfforts；传入未声明的档位会让
          // pi-ai 抛 UNSUPPORTED_REASONING_EFFORT，导致新对话创建失败。
          const selection = await bridge.sessionController.selectModel(selectionArg)
            .catch((error) => {
              if (!reasoningEffort || !/UNSUPPORTED_REASONING_EFFORT|does not support reasoning effort/i
                .test(String(error?.message || error))) throw error;
              delete selectionArg.reasoningEffort;
              return bridge.sessionController.selectModel(selectionArg);
            });
          selected = selection.selected ?? null;
        }
        return { ...result, selected };
      })();
      if (createKey) {
        sessionCreateRequests.set(createKey, work);
        if (sessionCreateRequests.size > 100) {
          const oldest = sessionCreateRequests.keys().next().value;
          if (oldest !== undefined) sessionCreateRequests.delete(oldest);
        }
      }
      try {
        send(res, 200, await work);
      } catch (error) {
        if (createKey) sessionCreateRequests.delete(createKey);
        throw error;
      }
      return;
    }
    send(res, 405, { error: 'method_not_allowed' });
    return;
  }

  if (pathname === '/v1/sessions/search' && req.method === 'GET') {
    const bridge = getBridge();
    if (!bridge) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    const query = (url.searchParams.get('q') || '').trim();
    if (!query) {
      send(res, 400, { error: 'empty_query', message: '搜索内容不能为空' });
      return;
    }
    const result = await bridge.sessionController.search({ query }, AbortSignal.timeout(15000));
    send(res, 200, result);
    return;
  }

  const sessionRenameMatch = pathname.match(/^\/v1\/sessions\/([^/]+)\/rename$/);
  if (sessionRenameMatch) {
    if (req.method !== 'POST') {
      send(res, 405, { error: 'method_not_allowed' });
      return;
    }
    const bridge = getBridge();
    if (!bridge) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    const sessionId = decodeURIComponent(sessionRenameMatch[1]);
    const body = await readJsonBody(req);
    const title = typeof body.title === 'string' ? body.title.trim() : '';
    if (!title) {
      send(res, 400, { error: 'empty_title', message: '标题不能为空' });
      return;
    }
    const result = await bridge.sessionController.rename({ sessionId, title });
    send(res, 200, result);
    return;
  }

  const sessionArchiveMatch = pathname.match(/^\/v1\/sessions\/([^/]+)\/(archive|unarchive)$/);
  if (sessionArchiveMatch) {
    if (req.method !== 'POST') {
      send(res, 405, { error: 'method_not_allowed' });
      return;
    }
    const bridge = getBridge();
    if (!bridge) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (!bridge.workspaceController) {
      send(res, 503, { error: 'workspace_controller_unavailable', message: '当前引擎没有工作区归档服务' });
      return;
    }
    const sessionId = decodeURIComponent(sessionArchiveMatch[1]);
    const action = sessionArchiveMatch[2];
    const body = await readJsonBody(req);
    const result = action === 'archive'
      ? await bridge.workspaceController.archiveSession({
        sessionId,
        ...(body.stopActivity === false ? {} : { stopActivity: true }),
      })
      : await bridge.workspaceController.unarchiveSession({ sessionId });
    send(res, 200, result);
    return;
  }

  const sessionMatch = pathname.match(/^\/v1\/sessions\/([^/]+)\/(prompt|cancel)$/);
  if (sessionMatch) {
    const bridge = getBridge();
    if (!bridge) {
      send(res, 503, { error: 'bridge_not_ready' });
      return;
    }
    if (req.method !== 'POST') {
      send(res, 405, { error: 'method_not_allowed' });
      return;
    }
    const sessionId = decodeURIComponent(sessionMatch[1]);
    const action = sessionMatch[2];
    const body = await readJsonBody(req);

    if (action === 'prompt') {
      const text = typeof body.text === 'string' ? body.text : '';
      const attachments = Array.isArray(body.attachments) ? body.attachments : [];
      if (!text.trim() && attachments.length === 0) {
        send(res, 400, { error: 'empty_prompt' });
        return;
      }
      const content = [];
      if (text.trim()) content.push({ type: 'text', text });
      // 图片直接以 base64 内联；其它文件先落到工作区，让模型用 read/bash 访问。
      const fs = await import('node:fs/promises');
      const pathMod = await import('node:path');
      for (let i = 0; i < attachments.length; i++) {
        const item = attachments[i];
        if (!item || typeof item.data !== 'string') continue;
        const name = pathMod.basename(String(item.name || `upload-${i}`)).replace(/[^A-Za-z0-9._\-\u4e00-\u9fff]/g, '_');
        const imageMime = typeof item.mimeType === 'string' && item.mimeType.startsWith('image/')
          ? item.mimeType.replace('image/jpg', 'image/jpeg')
          : null;
        if (imageMime && ['image/png', 'image/jpeg', 'image/gif', 'image/webp'].includes(imageMime)) {
          content.push({ type: 'image', mediaType: imageMime, data: item.data, name });
        } else {
          const dir = '/root/work/uploads';
          await fs.mkdir(dir, { recursive: true });
          const target = pathMod.join(dir, `${Date.now()}-${name}`);
          await fs.writeFile(target, Buffer.from(item.data, 'base64'));
          content.push({ type: 'text', text: `[用户上传的文件：${target}，可用 read/bash 读取]` });
        }
      }
      const result = await bridge.sessionController.prompt(
        {
          requestId: typeof body.requestId === 'string' && body.requestId
            ? body.requestId
            : crypto.randomUUID(),
          sessionId,
          mode: 'queue',
          content,
        },
        AbortSignal.timeout(15000),
      );
      send(res, 200, result);
      return;
    }

    if (action === 'cancel') {
      const result = await bridge.sessionController.cancel({ sessionId });
      send(res, 200, result);
      return;
    }

  }

  send(res, 404, { error: 'not_found' });
}

const server = http.createServer((req, res) => {
  handleHttp(req, res).catch((error) => {
    log(`HTTP handler error: ${error?.message || error}`);
    if (!res.headersSent) {
      send(res, 500, { error: 'internal_error', message: String(error?.message || error) });
    }
  });
});

server.on('error', (err) => {
  log(`HTTP server error: ${err.message}`);
  process.exit(1);
});

const wss = new WebSocketServer({ noServer: true });

server.on('upgrade', (req, socket, head) => {
  const url = new URL(req.url, 'http://127.0.0.1');
  if (url.pathname === '/v1/terminal') {
    const queryToken = url.searchParams.get('token');
    if (req.headers.authorization !== `Bearer ${token}` && queryToken !== token) {
      socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
      socket.destroy();
      return;
    }
    wss.handleUpgrade(req, socket, head, (ws) => {
      handleTerminalSocket(ws);
    });
    return;
  }
  if (url.pathname !== '/v1/events') {
    socket.destroy();
    return;
  }
  if (req.headers.authorization !== `Bearer ${token}`) {
    socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
    socket.destroy();
    return;
  }
  const sessionId = url.searchParams.get('sessionId');
  if (!sessionId) {
    socket.write('HTTP/1.1 400 Bad Request\r\n\r\n');
    socket.destroy();
    return;
  }
  wss.handleUpgrade(req, socket, head, (ws) => {
    void handleEventSocket(ws, sessionId);
  });
});

server.listen(0, '127.0.0.1', () => {
  const addr = server.address();
  httpPort = typeof addr === 'object' && addr ? addr.port : 0;
  log(`/v1 监听 127.0.0.1:${httpPort}（等待 DSH 就绪）`);
  maybeWriteReady();
});

function writeHeartbeat() {
  try {
    fs.writeFileSync(HEARTBEAT, String(Date.now()));
  } catch {
    // 高低压环境里偶发写失败交给 husk-init 的心跳超时处理。
  }
}

function maybeWriteReady() {
  if (readyWritten || !httpPort || !dshReady) return;
  readyWritten = true;
  if (startupTimer) {
    clearTimeout(startupTimer);
    startupTimer = null;
  }
  const ready = {
    schema: 1,
    api: API,
    port: httpPort,
    token,
    pid: process.pid,
    engine: `dsh-${dshVersion}`,
    bridge: BRIDGE,
    dsh: { version: dshVersion, status: 'ready' },
    startedAt,
  };
  const tmp = `${READY}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify(ready), { mode: 0o600 });
  fs.renameSync(tmp, READY);
  writeHeartbeat();
  if (heartbeatTimer) clearInterval(heartbeatTimer);
  heartbeatTimer = setInterval(writeHeartbeat, 5000);
  log(`引擎已就绪：DSH ${dshVersion} + bridge ${BRIDGE}`);
}

function markDshReady() {
  if (dshReady) return;
  dshReady = true;
  log('DSH web 已就绪（内部地址/token 不写日志）');
  maybeWriteReady();
}

// DSH web 通过 console.log 打印带 token 的启动 URL（WebApp 的 printUrl）。
// 我们在它之前接管 console，丢弃这一行，同时识别就绪；其他日志里如果出现
// token= 也做脱敏。不要直接把 token 交给 husk-init 写进 engine.log。
for (const method of ['log', 'info', 'warn', 'error', 'debug']) {
  const original = console[method].bind(console);
  console[method] = (...args) => {
    const formatted = util.format(...args);
    const clean = formatted.replace(/\u001b\[[0-9;]*m/g, '');
    if (/dsh web:\s*https?:\/\//.test(clean)) {
      markDshReady();
      return;
    }
    if (/token=[A-Za-z0-9._~-]+/.test(formatted)) {
      original(redact(formatted));
      return;
    }
    original(...args);
  };
}

startupTimer = setTimeout(() => {
  if (!dshReady) {
    log(`等待 DSH web 就绪超时（${START_TIMEOUT_MS}ms）`);
    process.exit(1);
  }
}, START_TIMEOUT_MS);

process.on('exit', () => {
  for (const proc of terminalSessions) {
    try {
      proc.kill();
    } catch {
      // ignore
    }
  }
  terminalSessions.clear();
  try {
    fs.rmSync(READY, { force: true });
  } catch {
    // ignore
  }
});

log(`preload 已加载：等待 DSH ${dshVersion} web`);
