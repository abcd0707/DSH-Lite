// DSH Lite bridge host plugin.
//
// The HTTP/WS surface lives in ../preload.mjs (same process, loaded with
// `node --import`). This Cordis plugin only publishes the DSH services that
// the preload needs, without importing any @deepseek-ai package.
//
// It is deliberately minimal and MIT: no DSH-Go code is copied.

export const name = 'dsh-lite-bridge';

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
      version: 'm2.2-0.1.0',
      sessionController,
      credentials,
      permissionPresets,
      settings,
      llm,
      modelController,
      agentDefaultModel,
    };

    console.error(
      '[dsh-lite-bridge] attached sessionController'
        + (credentials ? ' +credentials' : '')
        + (permissionPresets ? ' +permissionPresets' : '')
        + (settings ? ' +settings' : '')
        + (llm ? ' +llm' : '')
        + (modelController ? ' +modelController' : '')
        + (agentDefaultModel ? ' +agentDefaultModel' : ''),
    );

    if (settings) {
      setTimeout(() => normalizeCustomChannelTimeouts(settings), 0);
    }

    if (typeof ctx.effect === 'function') {
      ctx.effect(() => () => {
        if (globalThis.__dshLiteBridge?.version === 'm2.2-0.1.0') {
          globalThis.__dshLiteBridge = undefined;
        }
      }, 'dsh-lite-bridge: detach');
    }
  });
}
