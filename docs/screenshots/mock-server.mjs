// Mock API for the documentation screenshots: fake, illustrative data for every
// screen, plus placeholder poster/logo/avatar art as SVG for /api/v1/img.
import http from 'node:http';

const PORT = 8080;
const now = Date.now();
const DAY = 86_400_000;

// ---- helpers ----
const hash = (s) => { let h = 2166136261; for (let i = 0; i < s.length; i++) { h ^= s.charCodeAt(i); h = Math.imul(h, 16777619); } return h >>> 0; };
const hue = (s) => hash(s) % 360;
const initials = (s) => s.replace(/[^\p{L}\p{N} ]/gu, '').split(/\s+/).filter(Boolean).map((w) => w[0]).join('').slice(0, 3).toUpperCase();

function posterSvg(title) {
  // Original landscape illustrations. Keep the horizon in the upper third
  // so the artwork also works when cropped into the Home feature.
  const seed = hash(title);
  const h = title.startsWith('Dune') ? 19 : seed % 360;
  const x = 170 + seed % 130;
  const y = 154 + seed % 56;
  const ridge = (depth) => Array.from({ length: 22 }, (_, i) =>
    `${i * 20},${Math.round(205 + 29 * depth + Math.sin(i / 4 + seed + depth) * 28 - hash(title + depth + ':' + i) % 17)}`
  ).join(' ');
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 400 600">
  <defs>
    <linearGradient id="sky" x2="0" y2="1">
      <stop stop-color="hsl(${h - 39} 36% 12%)"/>
      <stop offset=".25" stop-color="hsl(${h} 74% 56%)"/>
      <stop offset=".41" stop-color="hsl(${h + 22} 94% 79%)"/>
    </linearGradient>
    <radialGradient id="glow"><stop stop-color="#fff5bb"/><stop offset="1" stop-color="#ffd57d" stop-opacity="0"/></radialGradient>
  </defs>
  <rect width="400" height="600" fill="url(#sky)"/>
  <circle cx="${x}" cy="${y}" r="134" fill="url(#glow)"/>
  <circle cx="${x}" cy="${y}" r="${22 + seed % 27}" fill="#fff3cd"/>
  ${[0, 1, 2, 3, 4].map(d => `<polygon points="0,600 ${ridge(d)} 400,600" fill="hsl(${h - d * 9} 44% ${43 - d * 9}%)"/>`).join('')}
  <text x="200" y="445" fill="#ffefdf" letter-spacing="3" text-anchor="middle" font-family="sans-serif" font-weight="700" font-size="17">${title.split(' (')[0].slice(0, 21).toUpperCase().replaceAll('&', '&amp;')}</text>
</svg>`;
}
function logoSvg(name) {
  const h = hue(name);
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 200 200">
  <rect width="200" height="200" rx="36" fill="hsl(${h} 45% 30%)"/>
  <rect width="200" height="200" rx="36" fill="url(#s)"/>
  <defs><linearGradient id="s" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="rgba(255,255,255,0.12)"/><stop offset="1" stop-color="rgba(0,0,0,0.12)"/></linearGradient></defs>
  <text x="100" y="100" font-family="Barlow, Arial, sans-serif" font-size="72" font-weight="600"
    fill="#fff" text-anchor="middle" dominant-baseline="central">${initials(name)}</text>
</svg>`;
}
function avatarSvg(name) {
  const h = hue(name);
  return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 300 300">
  <rect width="300" height="300" fill="hsl(${h} 40% 34%)"/>
  <circle cx="150" cy="120" r="58" fill="rgba(255,255,255,0.85)"/>
  <path d="M52 300c0-62 44-104 98-104s98 42 98 104z" fill="rgba(255,255,255,0.85)"/>
</svg>`;
}

// ---- data ----
const playlists = [
  { id: 1, name: 'Living Room', mode: 'xtream', hasXtreamPanel: true, lastRefreshedMs: now - 2 * 3600_000, channelCount: 4820 },
  { id: 2, name: 'Sports & News', mode: 'url', hasXtreamPanel: false, lastRefreshedMs: now - 26 * 3600_000, channelCount: 640 },
];

const liveGroups = [
  ['United Kingdom', 42], ['Sports', 68], ['United States', 55], ['France', 37], ['Documentary', 24], ['Kids', 19],
];
const movieGroups = [['Action', 320], ['Sci-Fi', 210], ['Comedy', 415], ['Drama', 380], ['Animation', 140], ['Thriller', 260]];
const seriesCats = [['Netflix', 180], ['Apple TV+', 64], ['HBO', 96], ['Drama', 220], ['Comedy', 150]];

const liveNames = [
  'BBC One HD', 'BBC Two HD', 'ITV1 HD', 'Channel 4 HD', 'Sky Sports Main Event', 'Sky Sports Premier League',
  'TNT Sports 1', 'CNN International', 'BBC News', 'Eurosport 1 HD',
];
const movieTitles = [
  'Dune: Part Two (2024) 4K', 'Oppenheimer (2023) FHD', 'The Batman (2022) 4K HDR', 'Blade Runner 2049 4K',
  'Interstellar (2014) FHD', 'Everything Everywhere All at Once', 'Top Gun: Maverick 4K', 'Poor Things (2023) FHD',
  'Sicario (2015) FHD', 'Arrival (2016) 4K', 'Whiplash (2014) FHD', 'Parasite (2019) 4K',
];
const seriesTitles = [
  ['The Bear', 'Comedy · Drama', 8.6], ['Severance', 'Sci-Fi · Thriller', 8.7], ['Shogun', 'Drama · History', 9.0],
  ['Slow Horses', 'Thriller', 8.3], ['Fallout', 'Sci-Fi · Action', 8.5], ['Ted Lasso', 'Comedy', 8.8],
  ['Succession', 'Drama', 8.9], ['The Last of Us', 'Drama · Horror', 8.7], ['True Detective', 'Crime', 8.6],
  ['Andor', 'Sci-Fi', 8.4], ['Dark', 'Sci-Fi · Mystery', 8.7], ['Chernobyl', 'Drama · History', 9.3],
];

// channel id spaces: live 2001+, movie 1001+, episode 3001+
const byId = new Map();
function makeLive(i, group) {
  const name = liveNames[i % liveNames.length];
  const c = {
    contentId: `content-live-${2001 + i}`, id: 2001 + i, playlistId: 1, name, logo: `logo:${name}`,
    groupTitle: group, tvgId: `tvg.${2001 + i}`, kind: 0, seriesKey: null, season: null, episode: null,
    position: i, xtreamStreamId: String(2001 + i), catchupDays: i % 2 === 0 ? 7 : 0,
    hasCatchup: i % 2 === 0,
    description: null, durationSecs: null, airDate: null,
  };
  byId.set(c.id, c); return c;
}
function makeMovie(i, group) {
  const name = movieTitles[i % movieTitles.length];
  const c = {
    contentId: `content-movie-${1001 + i}`, id: 1001 + i, playlistId: 1, name, logo: `poster:${name}`,
    groupTitle: group, tvgId: null, kind: 1, seriesKey: null, season: null, episode: null,
    position: i, xtreamStreamId: String(1001 + i), catchupDays: 0, hasCatchup: false, description: i === 0
      ? 'On the desert planet Arrakis, Paul faces a choice between the future he fears and the people he loves.'
      : null,
    durationSecs: 7200 + (i % 5) * 600, airDate: null,
  };
  byId.set(c.id, c); return c;
}
const liveChannels = liveNames.map((_, i) => makeLive(i, 'United Kingdom'));
const movies = movieTitles.map((_, i) => makeMovie(i, i % 2 ? 'Sci-Fi' : 'Action'));

function episodesFor(seriesId, title, count = 8) {
  return Array.from({ length: count }, (_, k) => {
    const id = 3000 + seriesId * 20 + k;
    const c = {
      contentId: `content-episode-${id}`, id, playlistId: 1, name: `Episode ${k + 1}`, logo: `poster:${title} ${k}`,
      groupTitle: 'Series', tvgId: null, kind: 2, seriesKey: `xs:${seriesId}`,
      season: 1, episode: k + 1, position: k, xtreamStreamId: String(id), catchupDays: 0,
      hasCatchup: false,
      description: `In episode ${k + 1}, the story deepens as the characters face a new turn.`,
      durationSecs: 1800 + (k % 3) * 600, airDate: `2024-0${1 + (k % 8)}-1${k % 9}`,
    };
    byId.set(id, c); return c;
  });
}
const xtreamSeries = seriesTitles.map(([name, genre, rating], i) => ({
  contentId: `content-series-${5001 + i}`, playlistId: 1, seriesId: String(5001 + i), name, categoryName: i % 2 ? 'Apple TV+' : 'Netflix',
  cover: `poster:${name}`, plot: `${name} follows a sharp, character-driven story that critics and audiences keep coming back to.`,
  castNames: 'Ayo Edebiri, Jeremy Allen White, Ebon Moss-Bachrach', genre, rating,
  episodesFetchedAtMs: now - DAY,
}));
seriesTitles.forEach(([name], i) => episodesFor(5001 + i, name, 8));

const castJson = JSON.stringify([
  { n: 'Timothée Chalamet', p: 'avatar:Timothee Chalamet' },
  { n: 'Zendaya', p: 'avatar:Zendaya' },
  { n: 'Rebecca Ferguson', p: 'avatar:Rebecca Ferguson' },
  { n: 'Javier Bardem', p: null },
  { n: 'Josh Brolin', p: 'avatar:Josh Brolin' },
]);
function movieMeta(c) {
  return {
    cacheKey: `movie:${c.contentId}`,
    title: c.name.replace(/\s*\(.*?\)\s*/g, ' ').replace(/\b(4K|FHD|HDR|UHD)\b/g, '').trim(),
    year: (c.name.match(/\((\d{4})\)/) || [])[1] ?? '2024', overview:
      'A sweeping, visually staggering epic that pairs blockbuster spectacle with real emotional weight, and rarely lets up across its runtime.',
    rating: 8.4, castNames: 'Timothée Chalamet, Zendaya, Rebecca Ferguson', castJson,
    posterUrl: c.logo, infoLine: '2h 46m · Sci-Fi · PG-13',
    sourceId: '1001', fetchedAtMs: now - DAY,
  };
}

const sessionUsers = [
  ['user-alex', 'alex', 'Alex'],
  ['user-sam', 'sam', 'Sam'],
  ['user-morgan', 'morgan', 'Morgan'],
  ['user-jules', 'jules', 'Jules'],
];
const sessions = [
  {
    id: 'a', ip: '192.168.1.42', userAgent: 'Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126 Mobile Safari/537.36',
    playlistName: 'Living Room', title: 'Dune: Part Two (2024)', kind: 'movie', logo: 'poster:Dune: Part Two (2024) 4K',
    positionMs: 2_640_000, durationMs: 9_960_000, paused: false, live: false, startedAtMs: now - 44 * 60_000, lastSeenMs: now,
    stream: {
      engine: 'remux', direct: true, audioTranscoded: false, preparing: false,
      remux: { videoCodec: 'hevc', transcodeVideo: true, videoEncoder: 'libx264', nativeVideoCopy: false, audioCodec: 'eac3', audioChannels: 6, audioLabel: 'English', subtitleCount: 2, segmentCount: 3320, timeshift: false, providerKey: 'line.provider.tv:8080', connectionLimit: 2, ffmpegRunning: true, durationSec: 9960, lastLog: null },
    },
  },
  {
    id: 'b', ip: '192.168.1.15', userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:126.0) Gecko/20100101 Firefox/126.0',
    playlistName: 'Living Room', title: 'The Bear · S03E01', kind: 'series', logo: 'poster:The Bear',
    positionMs: 540_000, durationMs: 1_980_000, paused: true, live: false, startedAtMs: now - 9 * 60_000, lastSeenMs: now,
    stream: {
      engine: 'remux', direct: true, audioTranscoded: false, preparing: false,
      remux: { videoCodec: 'h264', transcodeVideo: false, videoEncoder: 'libx264', nativeVideoCopy: false, audioCodec: 'aac', audioChannels: 2, audioLabel: 'English', subtitleCount: 1, segmentCount: 330, timeshift: false, providerKey: 'line.provider.tv:8080', connectionLimit: 2, ffmpegRunning: false, durationSec: 1980, lastLog: null },
    },
  },
  {
    id: 'c', ip: '10.0.0.7', userAgent: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15',
    playlistName: 'Living Room', title: 'Sky Sports Main Event', kind: 'live', logo: 'logo:Sky Sports Main Event',
    positionMs: 0, durationMs: 0, paused: false, live: true, startedAtMs: now - 3 * 60_000, lastSeenMs: now,
    stream: { engine: 'hls', direct: false, audioTranscoded: false, preparing: false, remux: null },
  },
  {
    id: 'd', ip: '100.64.0.3', userAgent: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126 Safari/537.36 Edg/126',
    playlistName: 'Living Room', title: 'Oppenheimer (2023)', kind: 'movie', logo: 'poster:Oppenheimer (2023) FHD',
    positionMs: 0, durationMs: 0, paused: false, live: false, startedAtMs: now - 5_000, lastSeenMs: now,
    stream: { engine: 'native', direct: false, audioTranscoded: false, preparing: true, remux: null },
  },
].map((session, index) => ({
  ...session,
  userId: sessionUsers[index][0],
  username: sessionUsers[index][1],
  displayName: sessionUsers[index][2],
  clientKind: 'BROWSER',
  roomId: null,
  roomSize: 0,
}));

const downloads = [
  { id: 'download-1', contentId: 'content-movie-1001', title: 'Dune: Part Two (2024)', status: 'RUNNING', active: true, suspended: false, totalBytes: 8_400_000_000, downloadedBytes: 5_500_000_000, error: null, createdMs: now - 20 * 60_000, fileToken: 'docs-file-1', fileTokenExpiresAtMs: now + 5 * 60_000 },
  { id: 'download-2', contentId: 'content-episode-103021', title: 'The Bear S03E01', status: 'DONE', active: true, suspended: false, totalBytes: 1_200_000_000, downloadedBytes: 1_200_000_000, error: null, createdMs: now - 3 * DAY, fileToken: 'docs-file-2', fileTokenExpiresAtMs: now + 5 * 60_000 },
  { id: 'download-3', contentId: 'content-movie-1005', title: 'Interstellar (2014)', status: 'PAUSED', active: false, suspended: false, totalBytes: 6_100_000_000, downloadedBytes: 2_200_000_000, error: null, createdMs: now - DAY, fileToken: null, fileTokenExpiresAtMs: null },
  { id: 'download-4', contentId: 'content-movie-1010', title: 'Arrival (2016)', status: 'QUEUED', active: true, suspended: false, totalBytes: 0, downloadedBytes: 0, error: null, createdMs: now - 60_000, fileToken: null, fileTokenExpiresAtMs: null },
];

const guideEntries = () => {
  const base = now - 4 * 3600_000; const out = []; let t0 = base;
  const titles = ['Morning News', 'The Big Match: Highlights', 'Documentary: Deep Ocean', 'Live: Premier League', 'Evening Bulletin', 'Late Film: Heist', 'Midnight Movie'];
  for (let i = 0; i < titles.length; i++) {
    const len = (60 + (i % 3) * 30) * 60_000;
    out.push({ title: titles[i], description: i % 2 ? 'A closer look at tonight’s schedule, with analysis and interviews from the team.' : null, startMs: t0, endMs: t0 + len, replayable: t0 + len < now });
    t0 += len;
  }
  return out;
};

const account = { activeConnections: 1, maxConnections: 2, status: 'Active', expiresAtMs: now + 214 * DAY, username: 'living_room', isTrial: false, createdAtMs: now - 400 * DAY };

// ---- routing ----
function send(res, body, type = 'application/json') {
  res.writeHead(200, { 'Content-Type': type, 'Access-Control-Allow-Origin': '*', 'Cache-Control': 'no-store' });
  res.end(typeof body === 'string' ? body : JSON.stringify(body));
}

const server = http.createServer((req, res) => {
  const u = new URL(req.url, 'http://x');
  // The screenshot fixture models the same v1 API as the bundled client while
  // keeping the compact route table below readable.
  const p = u.pathname.replace(/^\/api\/v1(?=\/|$)/, '/api');
  const q = (k) => u.searchParams.get(k);
  const seg = p.split('/').filter(Boolean); // ["api", ...]
  const page = (items) => {
    const offset = Math.max(0, Number(q('offset')) || 0);
    const limit = Math.max(1, Number(q('limit')) || 50);
    const filter = (q('filter') || '').trim().toLocaleLowerCase();
    const filtered = filter
      ? items.filter((item) => String(item.name || item.seriesKey || '').toLocaleLowerCase().includes(filter))
      : items;
    return { items: filtered.slice(offset, offset + limit), total: filtered.length, offset, limit };
  };
  const channelListing = (c) => ({
    contentId: c.contentId, id: c.id, name: c.name, logo: c.logo, tvgId: c.tvgId,
    kind: c.kind, xtreamStreamId: c.xtreamStreamId, catchupDays: c.catchupDays,
    hasCatchup: c.hasCatchup,
  });
  const episodeListing = (c) => ({
    contentId: c.contentId, id: c.id, playlistId: c.playlistId, name: c.name,
    logo: c.logo, groupTitle: c.groupTitle, kind: c.kind, seriesKey: c.seriesKey,
    season: c.season, episode: c.episode, durationSecs: c.durationSecs, airDate: c.airDate,
  });
  const seriesListing = (s) => ({
    contentId: s.contentId, seriesId: s.seriesId, name: s.name, cover: s.cover,
    genre: s.genre, rating: s.rating,
  });

  if (p === '/api/auth/capabilities') return send(res, {
    passwordEnabled: true, oidcEnabled: true,
    passkeyLoginEnabled: true, deviceLinkEnabled: true, bootstrapRequired: false,
    webAuthnRpId: 'localhost', oidcStartUrl: '/api/v1/auth/oidc/start',
  });
  if (p === '/api/auth/me' && !req.headers.authorization) {
    res.writeHead(401, { 'Content-Type': 'application/json' });
    return res.end(JSON.stringify({ code: 'unauthorized', message: 'Sign in' }));
  }
  if (p === '/api/admin/users') return send(res, [
    ['admin-docs', 'admin', 'Alex Morgan'], ...sessionUsers, ['user-lina', 'lina', 'Lina Park'],
  ].map(([id, username, displayName], i) => ({
    id, username, displayName, manualRole: i ? 'USER' : 'ADMIN', effectiveRole: i ? 'USER' : 'ADMIN',
    status: i === 3 ? 'INVITED' : i === 5 ? 'DISABLED' : 'ACTIVE', playlistIds: i ? [1] : [1, 2],
    settableStatuses: ['ACTIVE', 'DISABLED'], createdAtMs: now - 36 * DAY,
    lastLoginAtMs: i === 3 ? null : now - i * 3200000, authMethods: ['PASSWORD'],
  })));
  if (p === '/api/auth/me') return send(res, {
    id: 'admin-docs', username: 'admin', displayName: 'Alex Morgan',
    role: 'ADMIN', authMethod: 'PASSWORD', clientKind: 'BROWSER',
    authSessionId: 'docs-session', playlistIds: [1, 2], hasPassword: true,
  });
  if (p === '/api/auth/totp/status') return send(res, {
    enrolled: true, confirmedAtMs: now - 30 * DAY,
  });
  if (['/api/auth/webauthn/credentials', '/api/auth/progress', '/api/auth/sessions'].includes(p)) return send(res, []);
  if (p === '/api/server-info') return send(res, {
    product: 'opentv', apiVersion: 1, version: 'docs',
  });

  if (p.includes('/refresh-jobs')) return send(res, { id: 'docs-refresh', status: 'SUCCEEDED', result: { playlist: playlists[0], catalogChanged: false, epgStatus: 'NOT_CONFIGURED' } });
  if (p === '/api/auth/link/lookup') return send(res, { deviceName: 'OpenTV on Android', userAgent: 'OpenTV Android', ip: '192.0.2.2', requestedAtMs: now, expiresAtMs: now + 300_000, browserSignIn: true });
  if (p === '/api/auth/link/approve' || p === '/api/auth/link/deny') return send(res, 'null');
  if (req.method !== 'GET') { res.writeHead(200, { 'Access-Control-Allow-Origin': '*' }); return res.end('{}'); }

  if (p === '/api/img') {
    const raw = decodeURIComponent(q('u') || '');
    const [kind, ...rest] = raw.split(':'); const label = rest.join(':') || raw;
    const svg = kind === 'logo' ? logoSvg(label) : kind === 'avatar' ? avatarSvg(label) : posterSvg(label);
    return send(res, svg, 'image/svg+xml');
  }
  if (p === '/api/playlists') return send(res, playlists);
  if (p === '/api/remux/available') return send(res, { available: true });
  if (p === '/api/settings') return send(res, { userAgent: '', downloadLimit: 1, pageSize: 50 });
  if (p === '/api/downloads') return send(res, downloads);
  if (p === '/api/admin/playback') return send(res, sessions);
  if (p === '/api/favorites/resolved') return send(res, { live: liveChannels.slice(0, 6), movies: [movies[0], movies[2], movies[6]], series: xtreamSeries.slice(0, 4).map((item) => ({ playlistId: item.playlistId, contentId: item.contentId, seriesKey: item.name, count: 0, logo: item.cover, groupTitle: item.categoryName, xtreamSeriesId: item.seriesId })) });
  if (p === '/api/resume') return send(res, [0, 4, 9, 2, 3].map((index, i) => ({
    contentId: movies[index].contentId, positionMs: 2_640_000 + i * 920_000,
    durationMs: movies[index].durationSecs * 1000, updatedMs: now - i * DAY, watched: false,
  })));

  if (seg[1] === 'playlists' && seg[2]) {
    const id = Number(seg[2]); const pl = playlists.find((x) => x.id === id) || playlists[0];
    const sub = seg[3];
    if (!sub) return send(res, { playlist: pl, isXtreamNative: pl.hasXtreamPanel, liveCount: 1240, movieCount: 3150, seriesCount: 430 });
    if (sub === 'capabilities') return send(res, { operations: [
      'REFRESH', 'EDIT', 'DELETE', 'CLEAR_WATCH_PROGRESS', 'VIEW_PROVIDER_ACCOUNT', 'CORRECT_CATEGORY_TYPE',
    ].map((operation) => ({ operation, execution: 'IN_APP', browserPath: null })) });
    if (sub === 'account') return send(res, account);
    if (sub === 'groups') { const k = Number(q('kind')); const g = k === 0 ? liveGroups : k === 1 ? movieGroups : seriesCats; return send(res, g.map(([groupTitle, count]) => ({ groupTitle, count }))); }
    if (sub === 'channels') { const k = Number(q('kind')); return send(res, page((k === 1 ? movies : liveChannels).map(channelListing))); }
    if (sub === 'series-groups') return send(res, page([]));
    if (sub === 'xtream-series') return send(res, page(xtreamSeries.map(seriesListing)));
    if (sub === 'now-airing') { const m = {}; liveChannels.forEach((c, i) => { m[c.tvgId] = { tvgId: c.tvgId, title: guideEntries()[i % 7].title, description: null, startMs: now - (10 + i) * 60_000, endMs: now + (35 - i) * 60_000 }; }); return send(res, m); }
    if (sub === 'guide-ids') return send(res, liveChannels.map((c) => c.tvgId));
    if (sub === 'favorites' && seg[4] === 'resolved') return send(res, { live: liveChannels.slice(0, 6), movies: [movies[0], movies[2], movies[6]], series: xtreamSeries.slice(0, 4).map((s) => ({ contentId: s.contentId, seriesKey: s.name, count: 0, logo: s.cover, groupTitle: s.categoryName, xtreamSeriesId: s.seriesId })) });
    if (sub === 'favorites') return send(res, [
      { contentId: movies[0].contentId, playlistId: 1, key: movies[0].contentId, kind: 1, addedMs: now },
      { contentId: xtreamSeries[0].contentId, playlistId: 1, key: xtreamSeries[0].contentId, kind: 2, addedMs: now },
      { contentId: liveChannels[4].contentId, playlistId: 1, key: liveChannels[4].contentId, kind: 0, addedMs: now },
    ]);
    if (sub === 'search') return send(res, { live: liveChannels.slice(0, 3), movies: movies.slice(0, 4), series: xtreamSeries.slice(0, 3).map((s) => ({ contentId: s.contentId, seriesKey: s.name, count: 0, logo: s.cover, groupTitle: s.categoryName, xtreamSeriesId: s.seriesId })) });
    if (sub === 'series' && seg[5] === 'episodes') {
      const all = episodesFor(5001, xtreamSeries[0].name, 8).map(episodeListing);
      return send(res, { ...page(all), seasons: [1], seriesContentId: xtreamSeries[0].contentId, groupTitle: 'Series' });
    }
    if (sub === 'xseries') { const sid = seg[4]; const s = xtreamSeries.find((x) => x.seriesId === sid) || xtreamSeries[0]; return send(res, { series: s, episodes: episodesFor(Number(sid), s.name, 8), error: null }); }
  }

  if (seg[1] === 'content' && seg[2]) {
    const c = [...byId.values()].find((channel) => channel.contentId === seg[2]);
    if (c) return send(res, seg[3] === 'vod-info' ? movieMeta(c) : seg[3] === 'guide' ? guideEntries() : c);
    res.writeHead(404); return res.end('{}');
  }

  if (seg[1] === 'channels' && seg[2]) {
    const id = Number(seg[2]); const c = byId.get(id) || movies[0]; const sub = seg[3];
    if (!sub) return send(res, c);
    if (sub === 'vod-info') return send(res, movieMeta(c));
    if (sub === 'guide') return send(res, guideEntries());
  }
  if (p === '/api/meta' || p === '/api/meta/episode') return send(res, {
    cacheKey: '', title: null, year: null, overview: null, rating: null,
    castNames: null, castJson: null, posterUrl: null, infoLine: null,
    sourceId: null, fetchedAtMs: 0,
  });

  // default: empty list / object
  return send(res, p.includes('groups') || p.includes('channels') || p.includes('series') ? [] : {});
});

server.listen(PORT, '127.0.0.1', () => console.log(`mock api on :${PORT}`));
