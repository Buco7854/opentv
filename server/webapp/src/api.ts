// Typed facade for the OpenTV server API. Types mirror the server-owned Kotlin DTOs.
// HTTP/authentication policy lives in api/http.ts; browser preferences do not
// belong to this server-data boundary.

import {
  API_PREFIX, INTERACTIVE_READ_MS, PROVIDER_TIMEOUT_MS, RequestBehavior, browserApiHttp, post, put,
} from './api/http';
import type { ClientKind } from './auth/types';

export { ApiError } from './api/http';

export const ChannelKind = { LIVE: 0, MOVIE: 1, SERIES: 2 } as const;

export const DownloadStatus = {
  QUEUED: 'QUEUED',
  RUNNING: 'RUNNING',
  DONE: 'DONE',
  FAILED: 'FAILED',
  CANCELLED: 'CANCELLED',
  PAUSED: 'PAUSED',
} as const;
export type DownloadStatus = typeof DownloadStatus[keyof typeof DownloadStatus];

export type PlaylistMode = 'xtream' | 'url' | 'file';

export const PlaylistEditField = {
  NAME: 'NAME',
  SERVER: 'SERVER',
  USERNAME: 'USERNAME',
  PASSWORD: 'PASSWORD',
  URL: 'URL',
  EPG_URL: 'EPG_URL',
  CONTENT: 'CONTENT',
} as const;
export type PlaylistEditField = typeof PlaylistEditField[keyof typeof PlaylistEditField];

export const PlaylistEpgRefreshStatus = {
  SUCCEEDED: 'SUCCEEDED',
  FAILED: 'FAILED',
  NOT_CONFIGURED: 'NOT_CONFIGURED',
} as const;
export type PlaylistEpgRefreshStatus =
  typeof PlaylistEpgRefreshStatus[keyof typeof PlaylistEpgRefreshStatus];

export const PlaylistRefreshJobStatus = {
  QUEUED: 'QUEUED',
  RUNNING: 'RUNNING',
  SUCCEEDED: 'SUCCEEDED',
  FAILED: 'FAILED',
} as const;
export type PlaylistRefreshJobStatus =
  typeof PlaylistRefreshJobStatus[keyof typeof PlaylistRefreshJobStatus];

/** Credential-free playlist listing. Stored provider details never return to the browser. */
export interface Playlist {
  id: number;
  name: string;
  mode: PlaylistMode;
  hasXtreamPanel: boolean;
  lastRefreshedMs: number;
  channelCount: number;
}

export interface PlaylistEdit {
  id: number;
  name: string;
  mode: PlaylistMode;
  fields: PlaylistEditField[];
  storedFields: PlaylistEditField[];
}

export interface PlaylistRefreshResult {
  playlist: Playlist;
  catalogChanged: boolean;
  epgStatus: PlaylistEpgRefreshStatus;
}

export interface PlaylistRefreshJob {
  id: string;
  status: PlaylistRefreshJobStatus;
  result: PlaylistRefreshResult | null;
}

/** Allowed background intervals in hours; 0 disables scheduled refresh. */
export const REFRESH_INTERVAL_HOURS = [0, 6, 12, 24, 48] as const;

/** Per-source background maintenance; `preferredHour` is the server's local hour. */
export interface PlaylistSchedule {
  intervalHours: number;
  guideIntervalHours: number;
  preferredHour: number;
}

/** Administrator-only maintenance state; it carries no provider address or credential. */
export interface PlaylistRefreshState {
  schedule: PlaylistSchedule;
  lastRefreshedMs: number;
  guideLastRefreshedMs: number;
  nextRefreshMs: number | null;
  nextGuideMs: number | null;
  running: boolean;
  failed: boolean;
}

export const PlaylistDeleteEffect = {
  CACHED_GUIDE_DATA: 'CACHED_GUIDE_DATA',
  USER_FAVORITES: 'USER_FAVORITES',
  USER_WATCH_PROGRESS: 'USER_WATCH_PROGRESS',
  USER_DOWNLOADS: 'USER_DOWNLOADS',
} as const;
export type PlaylistDeleteEffect =
  typeof PlaylistDeleteEffect[keyof typeof PlaylistDeleteEffect];

export interface PlaylistDeleteInfo {
  id: number;
  name: string;
  warning: string;
  effects: PlaylistDeleteEffect[];
}

export const PlaylistOperation = {
  REFRESH: 'REFRESH',
  EDIT: 'EDIT',
  DELETE: 'DELETE',
  CLEAR_WATCH_PROGRESS: 'CLEAR_WATCH_PROGRESS',
  CORRECT_CATEGORY_TYPE: 'CORRECT_CATEGORY_TYPE',
  VIEW_PROVIDER_ACCOUNT: 'VIEW_PROVIDER_ACCOUNT',
} as const;
export type PlaylistOperation = typeof PlaylistOperation[keyof typeof PlaylistOperation];

export const PlaylistOperationExecution = {
  IN_APP: 'IN_APP',
  BROWSER: 'BROWSER',
} as const;
export type PlaylistOperationExecution =
  typeof PlaylistOperationExecution[keyof typeof PlaylistOperationExecution];

export interface PlaylistOperationCapability {
  operation: PlaylistOperation;
  execution: PlaylistOperationExecution;
  browserPath: string | null;
}

export interface PlaylistCapabilities {
  operations: PlaylistOperationCapability[];
}

export interface Channel {
  contentId: string;
  id: number;
  playlistId: number;
  name: string;
  logo: string | null;
  groupTitle: string;
  tvgId: string | null;
  kind: number;
  seriesKey: string | null;
  season: number | null;
  episode: number | null;
  position: number;
  xtreamStreamId: string | null;
  catchupDays: number;
  hasCatchup: boolean;
  description: string | null;
  durationSecs: number | null;
  airDate: string | null;
}

export interface ChannelListItem {
  contentId: string;
  id: number;
  name: string;
  logo: string | null;
  tvgId: string | null;
  kind: number;
  xtreamStreamId: string | null;
  catchupDays: number;
  hasCatchup: boolean;
}

export interface ChannelDecorationRequest { tvgIds: string[] }

export interface EpisodeListItem {
  contentId: string;
  id: number;
  playlistId: number;
  name: string;
  logo: string | null;
  groupTitle: string;
  kind: number;
  seriesKey: string | null;
  season: number | null;
  episode: number | null;
  durationSecs: number | null;
  airDate: string | null;
}

export const hasCatchup = (
  c: Pick<Channel, 'hasCatchup'>,
) => c.hasCatchup;

/** Xtream channels have a per-channel panel guide; M3U needs stored programme rows. */
export const canShowGuide = (
  c: Pick<Channel, 'xtreamStreamId' | 'tvgId'>,
  guideIds: Set<string>,
) =>
  c.xtreamStreamId != null || (c.tvgId != null && guideIds.has(c.tvgId));

export interface GroupCount { groupTitle: string; count: number }
export interface SeriesGroup {
  contentId: string;
  seriesKey: string;
  count: number;
  logo: string | null;
  groupTitle: string;
}

export interface XtreamSeries {
  contentId: string;
  playlistId: number;
  seriesId: string;
  name: string;
  categoryName: string;
  cover: string | null;
  plot: string | null;
  castNames: string | null;
  genre: string | null;
  rating: number | null;
  episodesFetchedAtMs: number;
}

export interface XtreamSeriesListItem {
  contentId: string;
  seriesId: string;
  name: string;
  cover: string | null;
  genre: string | null;
  rating: number | null;
}

export interface ListingPage<T> {
  items: T[];
  total: number;
  offset: number;
  limit: number;
}

export interface EpisodeNeighbor { contentId: string; title: string }

export interface EpisodeNeighbors {
  previous: EpisodeNeighbor | null;
  next: EpisodeNeighbor | null;
}

export interface EpisodePage extends ListingPage<EpisodeListItem> {
  seasons: number[];
  seriesContentId: string | null;
  groupTitle: string | null;
}

export interface Programme {
  id: number;
  playlistId: number;
  tvgId: string;
  title: string;
  description: string | null;
  startMs: number;
  endMs: number;
}
export interface GuideEntry { title: string; description: string | null; startMs: number; endMs: number; replayable: boolean }

export interface AccountInfo {
  activeConnections: number;
  maxConnections: number;
  status: string;
  expiresAtMs: number | null;
  isTrial: boolean;
  createdAtMs: number | null;
  timezone: string | null;
  fetchedAtMs: number;
  stale: boolean;
}

export interface Metadata {
  cacheKey: string;
  title: string | null;
  year: string | null;
  overview: string | null;
  rating: number | null;
  castNames: string | null;
  castJson: string | null;
  posterUrl: string | null;
  infoLine: string | null;
  sourceId: string | null;
  fetchedAtMs: number;
}

export interface Favorite {
  contentId: string;
  playlistId: number;
  key: string;
  kind: number;
  addedMs: number;
}
export interface ResumePoint {
  watched: boolean;
  contentId: string;
  positionMs: number;
  durationMs: number;
  updatedMs: number;
}

export interface SeriesHit {
  contentId: string;
  seriesKey: string;
  count: number;
  logo: string | null;
  groupTitle: string;
  xtreamSeriesId: string | null;
}

export interface UserFavoriteSeries {
  contentId: string;
  playlistId: number;
  seriesKey: string;
  count: number;
  logo: string | null;
  groupTitle: string;
  xtreamSeriesId: string | null;
}

export interface SearchResults { live: Channel[]; movies: Channel[]; series: SeriesHit[] }

export interface PlaylistDetail {
  playlist: Playlist;
  isXtreamNative: boolean;
  liveCount: number;
  movieCount: number;
  seriesCount: number;
}

export interface PlaylistUpsertRequest {
  mode: PlaylistMode;
  name: string;
  server?: string;
  username?: string;
  password?: string;
  url?: string;
  epgUrl?: string;
  content?: string;
}

export interface PlaylistUpdateRequest {
  name?: string;
  server?: string;
  username?: string;
  password?: string;
  url?: string;
  epgUrl?: string;
  content?: string;
}

export interface Download {
  id: string;
  contentId: string;
  title: string;
  status: DownloadStatus;
  active: boolean;
  suspended: boolean;
  totalBytes: number;
  downloadedBytes: number;
  error: string | null;
  createdMs: number;
  fileToken: string | null;
  fileTokenExpiresAtMs: number | null;
}

export interface PlaybackCreateRequest {
  contentId: string;
  mode?: 'play' | 'catchup' | 'download';
  clientInstanceId?: string;
  catchupStartMs?: number;
  catchupDurationMs?: number;
  downloadId?: string;
  capabilities?: ClientCapabilities;
}

export interface ClientCapabilities {
  videoCodecs: string[];
  audioCodecs: string[];
  selectsTracksInBand?: boolean;
}

export interface PlaybackLease {
  id: string;
  contentId: string;
  playlistId: number;
  mediaGrant: string;
  mediaGrantExpiresAtMs: number;
  streamUrl: string | null;
  sharedHlsUrl: string | null;
  relayUrl: string | null;
  transcodeUrl: string | null;
  remuxStartUrl: string;
  downloadFileUrl: string | null;
}

export interface ServerInfoDto {
  product: 'opentv';
  apiVersion: 1;
  version: string;
}

export interface MediaGrant {
  token: string;
  expiresAtMs: number;
}

export interface RemuxAvailable { available: boolean }

export interface RemuxStart {
  id: string;
  playlistUrl: string;
  duration: number | null;
  audioTracks: string[];
  subtitleTracks: string[];
  nativeVideoCopy: boolean;
  audio: number;
}

/** What a player reports about current playback (mirrors server SessionHeartbeatDto). */
export interface SessionHeartbeat {
  id: string;
  title: string;
  kind: 'live' | 'movie' | 'series' | 'catchup' | 'download';
  logo: string | null;
  positionMs: number;
  durationMs: number;
  paused: boolean;
  live: boolean;
  // The Kotlin contract accepts a free-form engine label. The web emits hls/mpegts/native/remux;
  // Android emits exoplayer, so this cannot truthfully be a web-only literal union.
  engine: string;
  direct: boolean;
  audioTranscoded: boolean;
  /** Server is still probing the file to choose remux vs transcode; mode is undecided. */
  preparing: boolean;
  remuxId: string | null;
}

/** Driver playback state mirrored to a watch-together room's other members.
 *  `seek` marks a deliberate jump (apply exactly) vs. a periodic anchor (only fix big drift). */
export interface SyncState { positionMs: number; paused: boolean; rate: number; seek: boolean }

/** One viewer in a watch-together room. */
export interface RoomMember { id: string; name: string; host: boolean; controller: boolean }

export type SessionCommandType =
  | 'pause' | 'play' | 'message' | 'join-request' | 'join-response'
  | 'control-request' | 'control-response' | 'sync' | 'room-state'
  | 'room-ended' | 'room-audio' | 'room-go';

/** Complete server-to-client command shape; Kotlin serialization emits every defaulted field. */
export interface SessionCommand {
  type: SessionCommandType;
  sequence: number | null;
  text: string | null;
  peerId: string | null;
  peerName: string | null;
  requestId: string | null;
  accepted: boolean | null;
  quiet: boolean;
  sync: SyncState | null;
  members: RoomMember[] | null;
  audioIndex: number | null;
  generation: number | null;
}

/** Sparse client-to-server command; omitted fields use the Kotlin DTO defaults. */
export interface SessionCommandInput {
  type: 'pause' | 'play' | 'message' | 'sync';
  text?: string;
  sync?: SyncState;
}

export interface HeartbeatResponse { commands: SessionCommand[] }

export interface Message { message: string }

/** A viewer already on this exact content/source playback variant. */
export interface WatchIntentPeer { id: string; name: string; sameAccount: boolean }
/** Who else is on this playback variant, and whether the provider's connections are all in use. */
export interface WatchIntent {
  sameContent: WatchIntentPeer[];
  full: boolean;
  limit: number;
  requiresJoin: boolean;
}

export interface RemuxDiag {
  videoCodec: string;
  transcodeVideo: boolean;
  videoEncoder: string;
  nativeVideoCopy: boolean;
  audioCodec: string;
  audioChannels: number | null;
  audioLabel: string | null;
  subtitleCount: number;
  segmentCount: number;
  timeshift: boolean;
  providerKey: string;
  connectionLimit: number;
  ffmpegRunning: boolean;
  durationSec: number | null;
  lastLog: string | null;
}

export interface SessionStream {
  /** Stored from the client's free-form heartbeat engine report. */
  engine: string;
  direct: boolean;
  audioTranscoded: boolean;
  preparing: boolean;
  remux: RemuxDiag | null;
}

/** One active viewer on the activity dashboard. */
export interface Session {
  id: string;
  userId: string;
  username: string;
  displayName: string;
  clientKind: ClientKind;
  ip: string;
  userAgent: string;
  playlistName: string | null;
  title: string;
  kind: SessionHeartbeat['kind'];
  logo: string | null;
  positionMs: number;
  durationMs: number;
  paused: boolean;
  live: boolean;
  startedAtMs: number;
  lastSeenMs: number;
  stream: SessionStream;
  /** Set when the viewer is in a watch-together room; roomSize counts its members. */
  roomId: string | null;
  roomSize: number;
}

export interface XtreamSeriesDetail { series: XtreamSeries; episodes: Channel[]; error: string | null }
export interface FavoritesResolved { live: Channel[]; movies: Channel[]; series: SeriesHit[] }
export interface UserFavoritesResolved {
  live: Channel[];
  movies: Channel[];
  series: UserFavoriteSeries[];
}
export interface Settings { userAgent: string; downloadLimit: number; pageSize: number }

/**
 * How the browser names one piece of content.
 *
 * A stable `contentId` survives a catalog refresh; the numeric channel id does not - every
 * refresh deletes and re-inserts the rows, handing out fresh ids. Links are built from the
 * content id, and a numeric one is still accepted so an older bookmark or an open tab keeps
 * resolving.
 */
export type ContentRef = string | number;

const contentPath = (ref: ContentRef) =>
  /^\d+$/.test(String(ref))
    ? `/channels/${ref}`
    : `/content/${encodeURIComponent(String(ref))}`;

const j = <T>(path: string, options?: RequestInit, behavior?: RequestBehavior) =>
  browserApiHttp.json<T>(path, options, behavior);
const catalogRead = <T>(path: string, options?: RequestInit) =>
  j<T>(path, options, { timeoutMs: INTERACTIVE_READ_MS });
const provider = { timeoutMs: PROVIDER_TIMEOUT_MS };
const apiFetch = (path: string, options?: RequestInit) =>
  browserApiHttp.raw(path, options);

function listChannels(
  id: number, kind: number, group: string, offset: number, limit: number, filter?: string, signal?: AbortSignal,
): Promise<ListingPage<ChannelListItem>>;
/** Compatibility signature for existing API test doubles; production callers always page. */
function listChannels(id: number, kind: number, group: string): Promise<ChannelListItem[]>;
function listChannels(
  id: number, kind: number, group: string, offset = 0, limit = 50, filter = '', signal?: AbortSignal,
): Promise<ListingPage<ChannelListItem> | ChannelListItem[]> {
  return catalogRead<ListingPage<ChannelListItem>>(
    `/playlists/${id}/channels?kind=${kind}&group=${encodeURIComponent(group)}`
    + `&offset=${offset}&limit=${limit}&filter=${encodeURIComponent(filter)}`, { signal },
  );
}

function listSeriesGroups(
  id: number, group: string, offset: number, limit: number, filter?: string, signal?: AbortSignal,
): Promise<ListingPage<SeriesGroup>>;
/** Compatibility signature for existing API test doubles; production callers always page. */
function listSeriesGroups(id: number, group: string): Promise<SeriesGroup[]>;
function listSeriesGroups(
  id: number, group: string, offset = 0, limit = 50, filter = '', signal?: AbortSignal,
): Promise<ListingPage<SeriesGroup> | SeriesGroup[]> {
  return catalogRead<ListingPage<SeriesGroup>>(
    `/playlists/${id}/series-groups?group=${encodeURIComponent(group)}`
    + `&offset=${offset}&limit=${limit}&filter=${encodeURIComponent(filter)}`, { signal },
  );
}

function listXtreamSeries(
  id: number, category: string, offset: number, limit: number, filter?: string, signal?: AbortSignal,
): Promise<ListingPage<XtreamSeriesListItem>>;
/** Compatibility signature for existing API test doubles; production callers always page. */
function listXtreamSeries(id: number, category: string): Promise<XtreamSeriesListItem[]>;
function listXtreamSeries(
  id: number, category: string, offset = 0, limit = 50, filter = '', signal?: AbortSignal,
): Promise<ListingPage<XtreamSeriesListItem> | XtreamSeriesListItem[]> {
  return catalogRead<ListingPage<XtreamSeriesListItem>>(
    `/playlists/${id}/xtream-series?category=${encodeURIComponent(category)}`
    + `&offset=${offset}&limit=${limit}&filter=${encodeURIComponent(filter)}`, { signal },
  );
}

export const api = {
  serverInfo: () => j<ServerInfoDto>('/server-info'),
  // `broadcastAuthFailure: false` is for a read started before the session is confirmed
  // (see library.tsx): /auth/me stays the only request that decides a session's fate.
  playlists: (behavior?: Pick<RequestBehavior, 'broadcastAuthFailure'>) =>
    j<Playlist[]>('/playlists', undefined, { ...behavior, timeoutMs: INTERACTIVE_READ_MS }),
  playlistCapabilities: (id: number) =>
    catalogRead<PlaylistCapabilities>(`/playlists/${id}/capabilities`),
  playlistEdit: (id: number) => j<PlaylistEdit>(`/playlists/${id}/edit`),
  addPlaylist: (req: PlaylistUpsertRequest) => j<Playlist>('/playlists', post(req)),
  updatePlaylist: (id: number, req: PlaylistUpdateRequest) =>
    j<Playlist>(`/playlists/${id}`, put(req)),
  playlistDeleteInfo: (id: number) =>
    j<PlaylistDeleteInfo>(`/playlists/${id}/delete-info`),
  deletePlaylist: (id: number) => j<null>(`/playlists/${id}`, { method: 'DELETE' }),
  refreshPlaylist: (id: number, force: boolean) =>
    j<PlaylistRefreshResult>(
      `/playlists/${id}/refresh?force=${force}`,
      { method: 'POST' },
      provider,
    ),
  // Queues the refresh and returns immediately instead of holding the request open for
  // however long the upstream provider takes; poll refreshJobStatus for the outcome.
  startRefreshJob: (id: number, force: boolean) =>
    j<PlaylistRefreshJob>(`/playlists/${id}/refresh-jobs?force=${force}`, { method: 'POST' }),
  refreshJobStatus: (id: number, refreshId: string) =>
    j<PlaylistRefreshJob>(`/playlists/${id}/refresh-jobs/${encodeURIComponent(refreshId)}`),
  playlistSchedule: (id: number) =>
    j<PlaylistRefreshState>(`/playlists/${id}/schedule`),
  updatePlaylistSchedule: (id: number, schedule: PlaylistSchedule) =>
    j<PlaylistRefreshState>(`/playlists/${id}/schedule`, put(schedule)),
  clearProgress: (id: number) => j<null>(`/playlists/${id}/clear-progress`, { method: 'POST' }),
  playlistDetail: (id: number) => catalogRead<PlaylistDetail>(`/playlists/${id}`),
  groups: (id: number, kind: number) => catalogRead<GroupCount[]>(`/playlists/${id}/groups?kind=${kind}`),
  channels: listChannels,
  seriesGroups: listSeriesGroups,
  xtreamSeries: listXtreamSeries,
  nowAiring: (id: number, tvgIds: string[]) =>
    j<Record<string, Programme>>(
      `/playlists/${id}/now-airing`,
      post({ tvgIds } satisfies ChannelDecorationRequest),
    ),
  guideIds: (id: number, tvgIds: string[]) =>
    j<string[]>(
      `/playlists/${id}/guide-ids`,
      post({ tvgIds } satisfies ChannelDecorationRequest),
    ),
  search: (id: number, q: string, signal?: AbortSignal) =>
    catalogRead<SearchResults>(`/playlists/${id}/search?q=${encodeURIComponent(q)}`, { signal }),
  account: (id: number, force: boolean) =>
    j<AccountInfo>(`/playlists/${id}/account?force=${force}`, undefined, provider),
  setGroupKind: (id: number, groupTitle: string, kind: number | null) =>
    j<null>(`/playlists/${id}/group-kind`, put({ groupTitle, kind })),
  favorites: (id: number) => catalogRead<Favorite[]>(`/playlists/${id}/favorites`),
  addFavorite: (id: number, contentId: string) =>
    j<null>(`/playlists/${id}/favorites`, put({ contentId })),
  removeFavorite: (id: number, contentId: string) =>
    j<null>(`/playlists/${id}/favorites?contentId=${encodeURIComponent(contentId)}`, { method: 'DELETE' }),
  favoritesResolved: (id: number) => catalogRead<FavoritesResolved>(`/playlists/${id}/favorites/resolved`),
  userFavoritesResolved: () => catalogRead<UserFavoritesResolved>('/favorites/resolved'),
  episodes: (id: number, seriesKey: string, offset: number, limit: number, season?: number) =>
    j<EpisodePage>(
      `/playlists/${id}/series/${encodeURIComponent(seriesKey)}/episodes`
      + `?offset=${offset}&limit=${limit}${season == null ? '' : `&season=${season}`}`,
    ),
  xseries: (id: number, seriesId: string, signal?: AbortSignal) =>
    j<XtreamSeriesDetail>(`/playlists/${id}/xseries/${encodeURIComponent(seriesId)}`, { signal }),
  xseriesSummary: (id: number, seriesId: string, signal: AbortSignal) =>
    catalogRead<XtreamSeries>(`/playlists/${id}/xseries/${encodeURIComponent(seriesId)}/summary`, { signal }),
  channel: (ref: ContentRef) => catalogRead<Channel>(contentPath(ref)),
  episodeNeighbors: (contentId: string) =>
    catalogRead<EpisodeNeighbors>(`/content/${encodeURIComponent(contentId)}/episode-neighbors`),
  guide: (ref: ContentRef, signal?: AbortSignal) => j<GuideEntry[]>(`${contentPath(ref)}/guide`, { signal }),
  vodInfo: (ref: ContentRef, enrich = true) =>
    j<Metadata>(`${contentPath(ref)}/vod-info?enrich=${enrich}`),
  meta: (type: 'movie' | 'series', title: string, signal?: AbortSignal) =>
    j<Metadata>(`/meta?type=${type}&title=${encodeURIComponent(title)}`, { signal }),
  metaEpisode: (series: string, season: number, episode: number, signal?: AbortSignal) =>
    j<Metadata>(`/meta/episode?series=${encodeURIComponent(series)}&season=${season}&episode=${episode}`, { signal }),
  remuxAvailable: () => catalogRead<RemuxAvailable>('/remux/available'),
  remuxStart: (startUrl: string, audio = 0, timeshift = false, audioLabel?: string) => {
    const url = new URL(startUrl, window.location.origin);
    url.searchParams.set('audio', String(audio));
    if (audioLabel) url.searchParams.set('audioLabel', audioLabel);
    if (timeshift) url.searchParams.set('timeshift', '1'); else url.searchParams.delete('timeshift');
    const path = url.pathname.startsWith(API_PREFIX)
      ? url.pathname.slice(API_PREFIX.length) : url.pathname;
    return j<RemuxStart>(path + url.search, { method: 'POST' });
  },
  /** Release a remux resource using its owning lease and current media grant. */
  remuxStop: (id: string, leaseId: string, grant: string) =>
    apiFetch(
      `/remux/${encodeURIComponent(id)}?sid=${encodeURIComponent(leaseId)}&g=${encodeURIComponent(grant)}`,
      { method: 'DELETE', keepalive: true },
    ).catch(() => {}),
  createPlayback: (request: PlaybackCreateRequest) => j<PlaybackLease>('/playback', post(request), { timeoutMs: INTERACTIVE_READ_MS }),
  playbackSocketUrl: async (id: string) => {
    const access = await j<MediaGrant>(
      `/playback/${encodeURIComponent(id)}/ws-token`,
      { method: 'POST' },
    );
    return browserApiHttp.socketUrl(`/playback/${encodeURIComponent(id)}/ws`, access.token);
  },
  /** keepalive so a heartbeat still fires from the player's unmount/unload. */
  playbackHeartbeat: (id: string, body: SessionHeartbeat) =>
    j<HeartbeatResponse>(
      `/playback/${encodeURIComponent(id)}/heartbeat`,
      { ...post(body), keepalive: true },
    ),
  playbackEnd: (id: string, scope?: 'solo') =>
    browserApiHttp.raw(`/playback/${encodeURIComponent(id)}${scope === 'solo' ? '/solo' : ''}`, {
      method: 'DELETE', keepalive: true,
    }, { timeoutMs: 2_500 }).catch(() => {}),
  refreshMediaGrant: (id: string) =>
    j<MediaGrant>(`/playback/${encodeURIComponent(id)}/media-grant`, { method: 'POST' }),
  /** Who else is watching this content, and whether the provider is at its limit. */
  playbackIntent: (id: string) =>
    j<WatchIntent>(`/playback/${encodeURIComponent(id)}/intent`, { method: 'POST' }),
  /** Confirm that this lease may play independently; same-account duplicates are refused. */
  watchAlone: (id: string) =>
    j<null>(`/playback/${encodeURIComponent(id)}/watch-alone`, { method: 'POST' }),
  /** Ask [hostId]'s viewer to admit us into a watch-together room. */
  joinRequest: (id: string, peerId: string) =>
    j<null>(`/playback/${encodeURIComponent(id)}/join-request`, post({ peerId })),
  /** The host's answer to a pending join request. */
  joinAnswer: (id: string, requestId: string, accept: boolean) =>
    j<null>(`/playback/${encodeURIComponent(id)}/join-answer`, post({ requestId, accept })),
  /** Host pushes its playback state to the room. keepalive so a final pause still lands. */
  sessionSync: (id: string, state: SyncState) =>
    apiFetch(`/playback/${encodeURIComponent(id)}/sync`, { ...post(state), keepalive: true }).catch(() => {}),
  /** A guest asks the room's host to let it control playback too. */
  requestControl: (id: string, requested = true) =>
    j<null>(`/playback/${encodeURIComponent(id)}/request-control`, post({ requested })),
  /** Host grants or refuses a guest's control request. */
  grantControl: (hostId: string, peerId: string, grant: boolean) =>
    j<null>(`/playback/${encodeURIComponent(hostId)}/grant-control`, post({ peerId, grant })),
  /** Host hands a member control (or takes it back) directly, no request needed. */
  setControl: (hostId: string, targetId: string, grant: boolean) =>
    j<null>(`/playback/${encodeURIComponent(hostId)}/set-control`, post({ targetId, grant })),
  /** A controller sets the room's shared audio track; every member re-requests the remux with it. */
  roomAudio: (id: string, audioIndex: number) =>
    j<null>(`/playback/${encodeURIComponent(id)}/room-audio`, post({ audioIndex })),
  /** A member reports it finished reloading after a track change; the room resumes once all have. */
  sessionReady: (id: string, generation: number) =>
    apiFetch(
      `/playback/${encodeURIComponent(id)}/ready`,
      { ...post({ generation }), keepalive: true },
    ).catch(() => {}),
  /** Host removes a member from the room. */
  kick: (hostId: string, targetId: string) =>
    j<null>(`/playback/${encodeURIComponent(hostId)}/kick`, post({ targetId })),
  sessionLeave: (id: string) =>
    j<null>(`/playback/${encodeURIComponent(id)}/leave`, { method: 'POST', keepalive: true }),
  adminPlayback: (signal?: AbortSignal) => catalogRead<Session[]>('/admin/playback', { signal }),
  adminPlaybackCommand: (id: string, command: SessionCommandInput) =>
    j<null>(`/admin/playback/${encodeURIComponent(id)}/command`, post(command)),
  adminPlaybackEnd: (id: string) =>
    j<null>(`/admin/playback/${encodeURIComponent(id)}`, { method: 'DELETE' }),
  resumeAll: (timeoutMs = INTERACTIVE_READ_MS) => j<ResumePoint[]>('/resume', undefined, { timeoutMs }),
  saveResume: (contentId: string, positionMs: number, durationMs: number) =>
    j<null>('/resume', put({ contentId, positionMs, durationMs })),
  markWatched: (contentId: string) =>
    j<null>('/resume', put({ contentId, positionMs: 0, durationMs: 0, watched: true })),
  deleteResume: (contentId: string) =>
    j<null>(`/resume?contentId=${encodeURIComponent(contentId)}`, { method: 'DELETE' }),
  settings: () => catalogRead<Settings>('/settings'),
  saveSettings: (s: Settings, keepalive = false) =>
    j<null>('/settings', { ...put(s), keepalive }),
  downloads: () => catalogRead<Download[]>('/downloads'),
  enqueueDownload: (contentId: string) => j<Message>('/downloads', post({ contentId })),
  pauseDownload: (id: string) => j<null>(`/downloads/${encodeURIComponent(id)}/pause`, { method: 'POST' }),
  resumeDownload: (id: string) => j<null>(`/downloads/${encodeURIComponent(id)}/resume`, { method: 'POST' }),
  retryDownload: (id: string) => j<null>(`/downloads/${encodeURIComponent(id)}/retry`, { method: 'POST' }),
  deleteDownload: (id: string) => j<null>(`/downloads/${encodeURIComponent(id)}`, { method: 'DELETE' }),
};

export const imgUrl = (u: string) => `${API_PREFIX}/img?u=${encodeURIComponent(u)}`;
export const downloadFileUrl = (id: string, token: string, save = false) => {
  const params = new URLSearchParams({ token });
  if (save) params.set('save', '1');
  return `${API_PREFIX}/downloads/${encodeURIComponent(id)}/file?${params}`;
};
