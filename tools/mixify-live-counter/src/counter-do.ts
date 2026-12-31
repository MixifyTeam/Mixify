const DAY_MS = 86_400_000;
const IST = 19_800_000;
const STALE_TIMEOUT_MS = 150_000;
export const istDay = (now: number) => Math.floor((now + IST) / DAY_MS);

type EventData = { sessionId: string; listenerId?: string; day?: number; playId?: string };
type Totals = { listenersToday: number; songsPlayedToday: number };
const empty = (): Totals => ({ listenersToday: 0, songsPlayedToday: 0 });

export class CounterDO {
  constructor(private readonly state: DurableObjectState) {}

  // All daily writes are atomic. Replayed events and simultaneous devices cannot double count.
  private async record(event: EventData, now: number) {
    const day = istDay(now);
    if (!event.listenerId || day !== event.day) return;
    const prefix = 'daily:' + day + ':';
    const listener = prefix + 'listener:' + event.listenerId;
    const play = event.playId ? prefix + 'play:' + event.playId : undefined;
    await this.state.storage.transaction(async tx => {
      const keys = play ? [listener, play] : [listener];
      const seen = await tx.get<boolean>(keys);
      if (seen.size === keys.length) return;
      const totals = await tx.get<Totals>(prefix + 'totals') ?? empty();
      if (!seen.has(listener)) {
        await tx.put(listener, true);
        totals.listenersToday++;
      }
      if (play && !seen.has(play)) {
        await tx.put(play, true);
        totals.songsPlayedToday++;
      }
      await tx.put(prefix + 'totals', totals);
      if (await tx.getAlarm() === null) await tx.setAlarm((day + 1) * DAY_MS - IST);
    });
  }

  // Dates scope all reads even if the midnight cleanup is delayed. Only expired daily keys are removed.
  async alarm() {
    const day = istDay(Date.now());
    const storage = this.state.storage;
    const old = await storage.list({ prefix: 'daily:', end: 'daily:' + day + ':', limit: 100 });
    if (old.size) await storage.delete([...old.keys()]);
    if (old.size === 100) await storage.setAlarm(Date.now() + 1000);
    else if (await storage.get('daily:' + day + ':totals')) await storage.setAlarm((day + 1) * DAY_MS - IST);
  }

  private async live(now: number) {
    const sessions = await this.state.storage.list<number>({ prefix: 'sess:' });
    const stale: string[] = [];
    for (const [key, when] of sessions) if (now - when > STALE_TIMEOUT_MS) stale.push(key);
    for (let i = 0; i < stale.length; i += 100) await this.state.storage.delete(stale.slice(i, i + 100));
    return sessions.size - stale.length;
  }

  async fetch(request: Request): Promise<Response> {
    const path = new URL(request.url).pathname;
    const storage = this.state.storage;
    if (path === '/today') {
      const day = istDay(Date.now());
      const stats = await storage.get<Totals>('daily:' + day + ':totals') ?? empty();
      return Response.json({ ...stats, date: new Date(day * DAY_MS).toISOString().slice(0, 10), timezone: 'Asia/Kolkata' });
    }
    if (path === '/live') return Response.json({ listeningNow: await this.live(Date.now()) });
    if (request.method !== 'POST') return new Response(null, { status: 404 });
    const event = await request.json<EventData>();
    const now = Date.now();
    const key = 'sess:' + event.sessionId;
    if (path === '/play') {
      if (event.day !== istDay(now)) return new Response(null, { status: 409 });
      await this.record(event, now);
      return Response.json({ success: true });
    }
    if (path === '/heartbeat') {
      await storage.put(key, now);
      // Pre-update APKs send only sessionId. Keep them in Listening Now only.
      if (event.listenerId) await this.record(event, now);
    } else if (path === '/stop') {
      await storage.delete(key);
    } else return new Response(null, { status: 404 });
    return Response.json({ success: true, count: await this.live(now) });
  }
}
