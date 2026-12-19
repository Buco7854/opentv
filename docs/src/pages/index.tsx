import Link from '@docusaurus/Link';
import Layout from '@theme/Layout';
import ThemedImage from '@theme/ThemedImage';
import useBaseUrl from '@docusaurus/useBaseUrl';
import type { ReactNode } from 'react';
import styles from './index.module.css';

const repo = 'https://github.com/Buco7854/opentv';
const releaseApk = `${repo}/releases/latest/download/app-release.apk`;
const devApk = `${repo}/releases/download/dev/app-release.apk`;

/* Thin line glyphs (Lucide), same set as the apps. */
const ICONS: Record<string, ReactNode> = {
  playlist: <><path d="M21 5H3" /><path d="M10 12H3" /><path d="M10 19H3" /><path d="M15 12.003a1 1 0 0 1 1.517-.859l4.997 2.997a1 1 0 0 1 0 1.718l-4.997 2.997a1 1 0 0 1-1.517-.86z" /></>,
  calendar: <><path d="M8 2v4" /><path d="M16 2v4" /><rect width="18" height="18" x="3" y="4" rx="2" /><path d="M3 10h18" /></>,
  download: <><path d="M12 15V3" /><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" /><path d="m7 10 5 5 5-5" /></>,
  play: <path d="M5 5a2 2 0 0 1 3.008-1.728l11.997 6.998a2 2 0 0 1 .003 3.458l-12 7A2 2 0 0 1 5 19z" />,
  pip: <><path d="M21 9V6a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2v10c0 1.1.9 2 2 2h4" /><rect width="10" height="7" x="12" y="13" rx="2" /></>,
  lock: <><rect width="18" height="11" x="3" y="11" rx="2" /><path d="M7 11V7a5 5 0 0 1 10 0v4" /></>,
};

function Glyph({ name }: { name: string }) {
  return (
    <svg viewBox="0 0 24 24" className={styles.glyph} fill="none" stroke="currentColor"
         strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
      {ICONS[name]}
    </svg>
  );
}

const FEATURES: [string, string, string][] = [
  ['playlist', 'Your playlists', 'Add an M3U file, a playlist URL or an Xtream login. Switch sources without leaving your library.'],
  ['calendar', 'Live TV and catch-up', 'Check what’s on now. Open the guide to replay a programme if your provider keeps an archive.'],
  ['download', 'Offline viewing', 'Save films and episodes on Android or copy a finished server download to a supported browser.'],
  ['play', 'Continue watching', 'Resume a film or jump to the next episode with your preferred audio, subtitles and playback speed.'],
  ['pip', 'Picture-in-Picture', 'Keep the player in a floating window while you use other apps on supported devices.'],
  ['lock', 'Local or self-hosted', 'Use Android on its own or connect to a server you control to share playlists and progress across devices.'],
];

export default function Home() {
  return (
    <Layout description="Open-source IPTV for Android, Android TV and the web. Bring your M3U playlists or Xtream account and watch live TV, films and series.">
      <main className={styles.main}>
        <section className={styles.hero}>
          <div className={styles.intro}>
            <h1 className={styles.title}>OpenTV</h1>
            <p className={styles.tagline}>
              An open-source IPTV player for Android, Android TV and the web.
              Watch live TV, films and series from your own playlists.
            </p>
            <div className={styles.actions}>
              <Link className={styles.btnPrimary} href={releaseApk}>Download APK</Link>
              <Link className={styles.btnTonal} to="/guide/webclient">Web app</Link>
            </div>
            <Link className={styles.tour} to="/guide/webclient-tour">Take a visual tour <span aria-hidden="true">→</span></Link>
          </div>
          <ThemedImage
            className={styles.preview}
            alt="OpenTV Home showing Continue watching, live channels and the library sidebar"
            sources={{ dark: useBaseUrl('/img/web/home-dark.png'), light: useBaseUrl('/img/web/home-light.png') }}
          />
        </section>

        <p className={styles.notice}>
          <strong>Bring your own M3U playlist or Xtream login.</strong> OpenTV includes no channels or subscriptions.
        </p>

        <section className={styles.grid}>
          {FEATURES.map(([icon, title, text]) => (
            <div key={title} className={styles.card}>
              <Glyph name={icon} />
              <h3>{title}</h3>
              <p>{text}</p>
            </div>
          ))}
        </section>

        <section className={styles.channels}>
          <h2>Android downloads</h2>
          <p className={styles.channelsIntro}>
            Both APKs install directly on phones, tablets and Android TV.
            Check the <Link to="/guide/updating">update guide</Link> before switching builds,
            as catalog changes can reset saved data.
          </p>
          <div className={styles.channelCards}>
            <div className={styles.card}>
              <h3>Latest release</h3>
              <p>The most recent tagged, stable version. Use this for everyday viewing.</p>
              <Link className={styles.btnPrimary} href={releaseApk}>Download APK</Link>
            </div>
            <div className={styles.card}>
              <h3>Dev channel</h3>
              <p>Rebuilt from the latest commit on main, so it has the newest changes first.</p>
              <Link className={styles.btnTonal} href={devApk}>Download dev APK</Link>
            </div>
          </div>
          <p className={styles.channelsFoot}>
            <Link to="/guide/installation">Install on Android</Link> or{' '}
            <Link to="/download">compare the channels</Link>. Prefer a browser?{' '}
            <Link to="/guide/webclient">Use the web app</Link>.
          </p>
        </section>
      </main>
    </Layout>
  );
}
