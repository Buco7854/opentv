// Settings. Playback prefs are per-browser; network + downloads settings live
// on the server. Mirrors SettingsScreen.kt.

import { useEffect, useRef, useState } from 'react';
import { useSearchParams } from 'react-router';
import { api, Settings } from '../api';
import { Icon } from '../components/Icons';
import { WorkspaceNavigation } from '../components/WorkspaceNavigation';
import { Segmented, Select, Spinner, TextField, ScreenHeader } from '../components/Primitives';
import { GENERIC, reportError } from '../errors';
import { getLocale, Language, languageSetting, t } from '../i18n';
import { applyTheme, prefs, Theme } from '../preferences';
import { useAuth } from '../auth/AuthProvider';
import './settings.css';

const USER_AGENT_PRESETS: [string, string][] = [
  ['', ''],
  ['VLC/3.0.20 LibVLC/3.0.20', 'VLC'],
  ['IPTVSmartersPlayer', 'IPTV Smarters'],
  ['Kodi/20.0 (Linux; Android) Inputstream.adaptive', 'Kodi'],
  ['TiviMate/4.7.0 (Android)', 'TiviMate'],
];

const SECTIONS = ['appearance', 'playback', 'downloads', 'network', 'about'] as const;
type SectionId = typeof SECTIONS[number];
const sectionLabel = (id: SectionId) => t(`settings.${id}`);

export function SettingsScreen() {
  const { user } = useAuth();
  const admin = user?.role === 'ADMIN';
  const [server, setServer] = useState<Settings | null>(null);
  const [seek, setSeek] = useState(prefs.seekSeconds);
  const [resize, setResize] = useState(prefs.resizeMode);
  const [theme, setTheme] = useState<Theme>(prefs.theme);
  const [language, setLanguage] = useState<Language>(languageSetting.get());
  const [params] = useSearchParams();
  const saveTimer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const pendingSettings = useRef<Settings | null>(null);
  const accepted = useRef<Settings | null>(null);

  useEffect(() => {
    if (!admin) {
      accepted.current = null;
      setServer(null);
      return;
    }
    api.settings()
      .then((next) => {
        accepted.current = next;
        setServer(next);
      })
      .catch((cause) => reportError(cause, { [GENERIC]: () => t('settings.loadFailed') }));
  }, [admin]);

  useEffect(() => () => {
    clearTimeout(saveTimer.current);
    const pending = pendingSettings.current;
    pendingSettings.current = null;
    // Last write on the way out: nothing is left to render an error into, and the tab is
    // already closing. Losing it silently is the only option, so keep it in the log.
    if (pending) void api.saveSettings(pending, true).catch(console.warn);
  }, []);

  // Debounced persist so typing a custom User-Agent doesn't spam the server.
  const saveServer = (next: Settings, immediate = false) => {
    setServer(next);
    clearTimeout(saveTimer.current);
    pendingSettings.current = next;
    const run = () => {
      pendingSettings.current = null;
      return api.saveSettings(next)
        .then(() => { accepted.current = next; })
        .catch((cause: unknown) => {
          setServer(accepted.current);
          reportError(cause);
        });
    };
    if (immediate) void run(); else saveTimer.current = setTimeout(() => void run(), 500);
  };

  const visibleSections = SECTIONS.filter(id => admin || (id !== 'downloads' && id !== 'network'));
  const current = visibleSections.find(id => id === params.get('section')) ?? 'appearance';

  return (
    <>
      <ScreenHeader compact title={t('settings.title')} />
      <WorkspaceNavigation className="settings-navigation" label={t('settings.title')} active={current}
        destinations={visibleSections.map(id => ({
          id, label: sectionLabel(id), to: id === 'appearance' ? '/settings' : `/settings?section=${id}`,
        }))} />
      <div className="settings-content">
        {current === 'appearance' && (
          <>
            <ThemePicker selected={theme} onSelect={(next) => {
              setTheme(next);
              prefs.theme = next;
              applyTheme(next);
            }} />
            <section className="language-picker">
              <h2>{t('settings.language')}</h2>
              <div>
                <Icon name="settings" />
                <Select<Language>
                  ariaLabel={t('settings.language')}
                  options={[
                    ['auto', `${getLocale() === 'fr' ? 'Français' : 'English'} · ${t('settings.languageAuto')}`],
                    ['en', 'English'], ['fr', 'Français'],
                  ]}
                  selected={language}
                  onSelect={(next) => { setLanguage(next); languageSetting.set(next); }}
                />
              </div>
            </section>
          </>
        )}

        {current === 'playback' && (
          <Section title={sectionLabel('playback')}>
            <ChipSetting
              label={t('settings.seekStep')}
              options={[[5, '5 s'], [10, '10 s'], [30, '30 s']]}
              selected={seek}
              onSelect={(v) => { setSeek(v); prefs.seekSeconds = v; }}
            />
            <div className="divider" />
            <ChipSetting
              label={t('settings.scaling')}
              options={[['fit', t('settings.scaleFit')], ['zoom', t('settings.scaleZoom')], ['stretch', t('settings.scaleStretch')]]}
              selected={resize}
              onSelect={(v) => { setResize(v); prefs.resizeMode = v; }}
              hint={t('settings.playbackHint')}
            />
          </Section>
        )}

        {admin && current === 'downloads' && (
          server === null ? <Spinner /> : (
            <Section title={sectionLabel('downloads')}>
              <ChipSetting
                label={t('settings.simultaneous')}
                options={[[1, '1'], [2, '2'], [3, '3']]}
                selected={server.downloadLimit}
                onSelect={(v) => saveServer({ ...server, downloadLimit: v }, true)}
                hint={t('settings.downloadsHint')}
              />
            </Section>
          )
        )}

        {admin && current === 'network' && (
          server === null ? <Spinner /> : (
            <Section title={sectionLabel('network')}>
              <div>
                <div className="setting-label">{t('settings.userAgent')}</div>
                <Segmented
                  options={USER_AGENT_PRESETS.map(([v, label]) =>
                    [v, label || t('settings.uaDefault')] as [string, string])}
                  selected={USER_AGENT_PRESETS.some(([v]) => v === server.userAgent) ? server.userAgent : ' '}
                  onSelect={(v) => saveServer({ ...server, userAgent: v }, true)}
                />
                <div className="mt-2.5">
                  <TextField label={t('settings.customUserAgent')} value={server.userAgent}
                             onChange={(v) => saveServer({ ...server, userAgent: v })} />
                </div>
                <Hint>{t('settings.networkHint')}</Hint>
              </div>
            </Section>
          )
        )}

        {current === 'about' && (
          <Section title={sectionLabel('about')}>
            {server !== null && (
              <>
                <div>
                  <div className="setting-label">{t('settings.pageSize')}</div>
                  <Hint>{t('settings.pageSizeHint', { count: server.pageSize })}</Hint>
                </div>
                <div className="divider" />
              </>
            )}
            <div>
              <div className="setting-label">{t('settings.access')}</div>
              <Hint>{t('settings.accessHint')}</Hint>
            </div>
          </Section>
        )}
      </div>
    </>
  );
}

function ThemePicker({ selected, onSelect }: { selected: Theme; onSelect: (theme: Theme) => void }) {
  const options: [Theme, string][] = [
    ['dark', t('settings.themeDark')], ['light', t('settings.themeLight')], ['system', t('settings.themeAuto')],
  ];
  return <section className="theme-picker" aria-labelledby="theme-label">
    <h2 id="theme-label">{t('settings.theme')}</h2>
    <div className="theme-options">
      {options.map(([id, label]) => (
        <button key={id} type="button" onClick={() => onSelect(id)} aria-pressed={selected === id}>
          <span aria-hidden="true" className={`theme-preview ${id}`} />
          <span className="theme-name">
            <svg width="17" height="17" viewBox="0 0 24 24" fill="none" stroke="currentColor"
                 strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
              {id === 'dark' ? <path d="M21 13A9 9 0 0 1 11 3a9 9 0 1 0 10 10Z" />
                : id === 'light' ? <><circle cx="12" cy="12" r="4" /><path d="M12 2v2m0 16v2M4.93 4.93l1.41 1.41m11.32 11.32 1.41 1.41M2 12h2m16 0h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41" /></>
                : <><rect x="2" y="3" width="20" height="14" rx="2" /><path d="M12 17v4M8 21h8" /></>}
            </svg>
            {label}
            {selected === id && <Icon name="check" />}
          </span>
        </button>
      ))}
    </div>
    <Hint>{t('settings.themeHint')}</Hint>
  </section>;
}

function Section({ title, children }: { title: string; children: React.ReactNode }) {
  return (
    <div className="settings-section">
      <h2>{title}</h2>
      <div className="settings-card">{children}</div>
    </div>
  );
}

function Hint({ children }: { children: React.ReactNode }) {
  return <p className="setting-hint">{children}</p>;
}

function ChipSetting<T extends string | number>({ label, options, selected, onSelect, hint }: {
  label: string;
  options: [T, string][];
  selected: T;
  onSelect: (value: T) => void;
  hint?: string;
}) {
  return (
    <div>
      <div className="setting-label">{label}</div>
      <Segmented options={options} selected={selected} onSelect={onSelect} />
      {hint && <Hint>{hint}</Hint>}
    </div>
  );
}
