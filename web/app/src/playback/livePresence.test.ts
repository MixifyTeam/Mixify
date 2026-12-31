// @vitest-environment happy-dom
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import { create } from 'zustand';

const player = create(() => ({ status: 'paused' }));
const party = create(() => ({ code: null as string | null }));
vi.mock('@/config', () => ({ config: { partyServerUrl: 'https://example.test' } }));
vi.mock('@/state/player', () => ({ usePlayer: player }));
vi.mock('@/party/listenTogether', () => ({ useParty: party }));
const { startLivePresence } = await import('./livePresence');

let stop: () => void;
const requests: boolean[] = [];
function visibility(hidden: boolean) {
  Object.defineProperty(document, 'hidden', { value: hidden, configurable: true });
  document.dispatchEvent(new Event('visibilitychange'));
}

beforeEach(() => {
  vi.useFakeTimers();
  player.setState({ status: 'paused' });
  party.setState({ code: null });
  requests.length = 0;
  vi.stubGlobal('fetch', vi.fn(async (_url, init) => {
    requests.push(JSON.parse(init.body).open);
    return { ok: true, json: async () => ({ intervalSec: 60 }) };
  }));
  visibility(true);
});
afterEach(() => {
  stop();
  Reflect.deleteProperty(document, 'hidden');
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

it('never starts hidden and idle, then stops after the tab is hidden again', async () => {
  stop = startLivePresence();
  await vi.advanceTimersByTimeAsync(600000);
  expect(requests).toEqual([]);
  visibility(false);
  visibility(true);
  await vi.advanceTimersByTimeAsync(600000);
  expect(requests).toEqual([true, false]);
});

it('keeps a hidden player or party active, then stops on pause and leave', async () => {
  stop = startLivePresence();
  player.setState({ status: 'playing' });
  await vi.advanceTimersByTimeAsync(70000);
  party.setState({ code: 'PARTY1' });
  player.setState({ status: 'paused' });
  await vi.advanceTimersByTimeAsync(70000);
  expect(requests).toEqual([true, true, true]);
  party.setState({ code: null });
  await vi.advanceTimersByTimeAsync(600000);
  expect(requests).toEqual([true, true, true, false]);
});

it('a page restored from cache restarts only once and cleanup cancels late timers', async () => {
  visibility(false);
  stop = startLivePresence();
  window.dispatchEvent(new Event('pagehide'));
  window.dispatchEvent(new Event('pageshow'));
  window.dispatchEvent(new Event('pageshow'));
  await vi.advanceTimersByTimeAsync(70000);
  expect(requests).toEqual([true, false, true, true]);
  stop();
  visibility(true);
  visibility(false);
  await vi.advanceTimersByTimeAsync(600000);
  expect(requests).toEqual([true, false, true, true, false]);
});
