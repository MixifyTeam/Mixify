import { config } from '@/config';
import { useParty } from '@/party/listenTogether';
import { usePlayer } from '@/state/player';

/**
 * Tells the Mixify server this tab is open, so it can count the web player
 * beside the phone and PC apps (`GET /api/stats/live`), as the apps do
 * (Presence.kt). One small POST every few minutes while visible, playing or in a party. The
 * server sets the interval in each reply. Closing the tab sends a
 * close so the count drops straight away; if that is lost, the server forgets
 * the tab a minute or two after its last ping.
 *
 * Only a random per-browser UUID and the platform are sent, never anything
 * about the listener or what they play.
 */

const ID_KEY = 'mixify:presence-id';
const DEFAULT_INTERVAL_SEC = 300;
const MIN_INTERVAL_SEC = 60;
const MAX_INTERVAL_SEC = 3600;
const CLOSE_DEBOUNCE_MS = 2_000;

function installId(): string {
  try {
    const held = localStorage.getItem(ID_KEY);
    if (held) return held;
    const fresh = crypto.randomUUID();
    localStorage.setItem(ID_KEY, fresh);
    return fresh;
  } catch {
    // Storage blocked: an id per page load still counts this tab once.
    return crypto.randomUUID();
  }
}

export function startLivePresence(): () => void {
  const server = config.partyServerUrl.replace(/\/+$/, '');
  if (!server) return () => {};
  const endpoint = `${server}/api/presence`;
  const id = installId();
  let intervalSec = DEFAULT_INTERVAL_SEC;
  let announced = false;
  let active = false;
  let suspended = false;
  let generation = 0;
  let timer: ReturnType<typeof setTimeout> | undefined;
  let closeTimer: ReturnType<typeof setTimeout> | undefined;

  const send = async (open: boolean, version = generation) => {
    // Set before sending: a ping that times out may still have been counted, so it still needs a close.
    announced = open;
    try {
      // keepalive lets the close outlive the page.
      const response = await fetch(endpoint, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ id, platform: 'browser', open }),
        keepalive: true,
      });
      if (!open || !response.ok) return;
      const reply = (await response.json()) as { intervalSec?: unknown };
      if (version === generation && typeof reply.intervalSec === 'number') intervalSec = reply.intervalSec;
    } catch {
      // Offline or the server is down. The next ping is soon enough.
    }
  };

  const loop = async (version: number) => {
    await send(true, version);
    // A late response from before a tab switch must never restart an old loop.
    if (version !== generation) return;
    const base = Math.min(Math.max(intervalSec, MIN_INTERVAL_SEC), MAX_INTERVAL_SEC) * 1000;
    timer = setTimeout(() => void loop(version), base * (0.9 + Math.random() * 0.2));
  };

  const update = () => {
    const { status } = usePlayer.getState();
    const listening = status === 'playing' || status === 'buffering';
    const next = !suspended && (!document.hidden || listening || !!useParty.getState().code);
    if (next === active) return;
    active = next;
    generation++;
    clearTimeout(timer);
    clearTimeout(closeTimer);
    if (active) void loop(generation);
    else if (announced) closeTimer = setTimeout(() => void send(false), CLOSE_DEBOUNCE_MS);
  };

  const onPageHide = () => {
    suspended = true;
    update();
    clearTimeout(closeTimer);
    if (announced) void send(false);
  };
  const onPageShow = () => {
    suspended = false;
    update();
  };

  const unsubscribePlayer = usePlayer.subscribe((state, prev) => {
    if (state.status !== prev.status) update();
  });
  const unsubscribeParty = useParty.subscribe((state, prev) => {
    if (state.code !== prev.code) update();
  });
  document.addEventListener('visibilitychange', update);
  window.addEventListener('pagehide', onPageHide);
  window.addEventListener('pageshow', onPageShow);
  update();
  return () => {
    unsubscribePlayer();
    unsubscribeParty();
    document.removeEventListener('visibilitychange', update);
    window.removeEventListener('pagehide', onPageHide);
    window.removeEventListener('pageshow', onPageShow);
    onPageHide();
  };
}
