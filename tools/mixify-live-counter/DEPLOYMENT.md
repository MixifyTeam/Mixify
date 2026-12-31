# Mixify listening counters

The existing `mixify-live-counter` Worker and its `CounterDO` binding serve all three counts. Keep the same Worker name, Durable Object name and migration history. This code needs no Render service or API keys in the client.

## Public endpoints

- `GET /api/stats/live` keeps its original `listeningNow` response and 150-second session timeout. The SVG badge still uses `/api/stats/live/badge.svg`.
- `GET /api/stats/today` returns `listenersToday`, `songsPlayedToday`, the ISO date and `Asia/Kolkata`. Both totals switch dates at midnight IST even if cleanup runs late.

Legacy clients send just a session ID to `POST /api/listening/heartbeat` and `/api/listening/stop`. Only newer participating Android builds send a random daily install ID and an IST day number. `POST /api/listening/play` adds a random play ID after 30 seconds of accumulated playback. Pauses, buffering and seeking do not add listening time. The same event ID is reused on retry. Crossfades and repeats enter through the player's track-change handler.

These are anonymous client reports, not verified people or royalty data. A reinstall or reset may produce a second ID. Offline plays can be missed. Previously released builds cannot reconstruct daily history. Playback names, media IDs, account IDs and emails are never sent. Midnight cleanup removes daily deduplication keys in batches. The Android preference is opt-in for a fresh install and respects saved choices.

## Deploy

From this directory, use a signed-in Wrangler 4 installation for the account that owns the existing Worker. Run `wrangler deploy --config wrangler.toml`. Check the live and today URLs before updating the website. Avoid test POSTs to production.

The main website is maintained separately. Run `node apply-site.mjs "PATH_TO_MIXIFY_SITE_SOURCE"` against its Warm Cream project. The script updates both homepages in public and their built copies if present. It checks the template first and can run again after rebuilds. Deploy the site with its existing Cloudflare config from the site directory. For the Windows project, run `npx --no-install wrangler deploy --config dist/server/wrangler.json` after confirming the build is current. No bindings or routes need to change.

New Android release builds default to https://mixify-live-counter.priyanshusharma3674.workers.dev. A local or CI override of `LIVE_COUNTER_URL` takes precedence. Debug builds don't submit counts. Test with the LiveCounterTest Android tests and the Worker tests in test/index.spec.ts.
