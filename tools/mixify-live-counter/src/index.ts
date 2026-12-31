export interface Env {
  COUNTER_DO: DurableObjectNamespace;
}

export { CounterDO } from './counter-do';

const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const statsHeaders = {
  'Content-Type': 'application/json',
  'Cache-Control': 'no-store',
  'Access-Control-Allow-Origin': '*',
};

function liveBadge(count: number): Response {
  const countStr = String(count);

  const labelText = 'LISTENING NOW';
  const labelWidth = 118;
  const countWidth = Math.max(32, countStr.length * 10 + 16);
  const totalWidth = labelWidth + countWidth;

  const labelX = Math.round(labelWidth / 2);
  const countX = Math.round(labelWidth + countWidth / 2);

  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${totalWidth}" height="28" role="img" aria-label="${labelText}: ${countStr}">
  <title>${labelText}: ${countStr}</title>
  <g shape-rendering="crispEdges">
    <rect width="${labelWidth}" height="28" fill="#0d1117"/>
    <rect x="${labelWidth}" width="${countWidth}" height="28" fill="#ff4775"/>
  </g>
  <g fill="#fff" text-anchor="middle" font-family="Verdana,Geneva,DejaVu Sans,sans-serif" text-rendering="geometricPrecision" font-size="10" font-weight="bold">
    <text x="${labelX}" y="18" fill="#fff">${labelText}</text>
    <text x="${countX}" y="18" fill="#fff">${countStr}</text>
  </g>
</svg>`;

  return new Response(svg, { headers: { 'Content-Type': 'image/svg+xml', 'Cache-Control': 'no-store' } });
}

export default {
  async fetch(request: Request, env: Env, _ctx: ExecutionContext): Promise<Response> {
    const path = new URL(request.url).pathname;
    const ns = env.COUNTER_DO;
    const counter = () => ns.get(ns.idFromName('mixify-live-counter'));
    if (request.method === 'GET') {
      if (path === '/api/stats/today') {
        const res = await counter().fetch('https://counter/today');
        return new Response(res.body, { status: res.status, headers: statsHeaders });
      }
      if (path === '/api/stats/live' || path === '/api/stats/live/badge.svg') {
        const res = await counter().fetch('https://counter/live');
        if (!res.ok) return new Response(null, { status: 503 });
        if (path.endsWith('.svg')) return liveBadge((await res.json<{ listeningNow: number }>()).listeningNow);
        return new Response(res.body, { headers: statsHeaders });
      }
    }
    const action = /^\/api\/listening\/(heartbeat|stop|play)$/.exec(path)?.[1];
    if (request.method !== 'POST' || !action) return new Response('Not found', { status: 404 });
    if (Number(request.headers.get('Content-Length')) > 1024) return new Response(null, { status: 413 });
    const invalid = () => Response.json({ error: 'Invalid counter event' }, { status: 400 });
    const event = await request.json<Record<string, unknown>>().catch(() => null);
    if (!event || typeof event.sessionId !== 'string' || !event.sessionId || event.sessionId.length > 255) return invalid();
    const { sessionId, listenerId, playId, day } = event;
    if (listenerId !== undefined || action === 'play') {
      if (typeof listenerId !== 'string' || !uuid.test(listenerId) || !Number.isSafeInteger(day)) return invalid();
    }
    if (action === 'play' && (typeof playId !== 'string' || !uuid.test(playId))) return invalid();
    const res = await counter().fetch('https://counter/' + action, {
      method: 'POST',
      body: JSON.stringify({ sessionId, listenerId, day, playId: action === 'play' ? playId : undefined }),
    });
    return new Response(res.body, { status: res.status, headers: { 'Content-Type': 'application/json' } });
  },
};
