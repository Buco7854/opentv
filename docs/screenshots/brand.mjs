// Build launcher, browser and documentation assets from one mask-safe mark.
import { readFileSync, writeFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import sharp from 'sharp';

const root = fileURLToPath(new URL('../../', import.meta.url));
const web = 'server/webapp/public/';
const docs = 'docs/static/';
const android = 'app/src/main/res/drawable/';
const write = (path, text) => writeFileSync(root + path, text.trim() + '\n');

const night = '#0D0E11';
const orange = '#FF885D';
const screen = 'M43 28L54 39L65 28 M36 39H72Q79 39 79 46V69Q79 76 72 76H36Q29 76 29 69V46Q29 39 36 39Z';
const play = 'M49 49L63 57.5L49 66Z';
const mark = `<path d="${screen}" stroke="${orange}" stroke-width="4.5" stroke-linecap="round" stroke-linejoin="round" fill="none"/>
  <path d="${play}" fill="#fff"/>`;
const icon = (radius) => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="108" height="108" role="img" aria-label="OpenTV">
  <rect width="108" height="108" rx="${radius}" fill="${night}"/>
  <g transform="translate(-10.8 -10.8) scale(1.2)">${mark}</g>
</svg>`;
write(web + 'icon.svg', icon(24));
write(docs + 'logo.svg', icon(24));
for (const size of [180, 192, 512]) {
  const name = size === 180 ? 'apple-touch-icon' : 'icon-' + size;
  await sharp(Buffer.from(icon(0)), { density: 512 }).resize(size).png().toFile(root + web + name + '.png');
}

function vector(name, content, width = 108, height = 108) {
  write(android + name + '.xml', `<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="${width}dp" android:height="${height}dp"
    android:viewportWidth="${width}" android:viewportHeight="${height}">
    ${content}
</vector>`);
}
const androidMark = (color) => `<path android:pathData="${screen}" android:fillColor="#00000000"
        android:strokeColor="${color}" android:strokeWidth="4.5"
        android:strokeLineCap="round" android:strokeLineJoin="round" />
    <path android:pathData="${play}" android:fillColor="#FFFFFF" />`;
vector('ic_launcher_background', `<path android:pathData="M0 0H108V108H0Z" android:fillColor="${night}" />`);
vector('ic_launcher_foreground', androidMark(orange));
vector('ic_launcher_monochrome', androidMark('#FFFFFF'));

// Android TV uses a vector so the wordmark stays sharp at television sizes.
vector('tv_banner', `<path android:pathData="M0 0H320V180H0Z">
        <aapt:attr name="android:fillColor">
            <gradient android:startX="0" android:startY="20" android:endX="320" android:endY="155"
                android:startColor="${night}" android:centerColor="#321E25" android:endColor="#EB7441" />
        </aapt:attr>
    </path>
    <path android:pathData="M278 113a13 13 0 1 1 26 0a13 13 0 1 1 -26 0" android:fillColor="#FFE4B9" />
    <path android:pathData="M0 144L63 134L112 139L162 120L198 118L218 109L260 132L320 106V180H0Z" android:fillColor="#52252C" />
    <path android:pathData="M0 127L87 143L152 134L188 142L219 131L270 144L320 117V180H0Z" android:fillColor="#21171F" />
    <path android:pathData="M0 142L94 156L146 147L238 163L320 136V180H0Z" android:fillColor="${night}" />
    <group android:translateX="13" android:translateY="32">
        ${androidMark(orange)}
    </group>
    <path android:strokeColor="#FFFFFF" android:strokeWidth="5.5" android:fillColor="#00000000"
        android:pathData="M131 87a12 15 0 1 1 -24 0a12 15 0 1 1 24 0Z M140 80V113 M140 91a9 11 0 1 1 18 0a9 11 0 1 1 -18 0Z M165 91H184C184 76 165 76 165 91C165 104 178 105 183 98 M192 78V104 M192 89C192 77 209 76 209 88V104 M211 72H237 M224 72V104 M243 71L254 101H256L267 71" />`, 320, 180);

// Reuse the sign-in illustration, flipped to leave space for the title.
const dusk = readFileSync(root + 'server/webapp/src/auth/dusk.svg', 'utf8');
const landscape = dusk.slice(dusk.indexOf('<defs>'), dusk.indexOf('</svg>'));
const banner = `<svg xmlns="http://www.w3.org/2000/svg" width="1200" height="360" viewBox="0 0 1200 360">
  <g transform="translate(1200 -282) scale(-.75 .75)">${landscape}</g>
  <linearGradient id="veil"><stop stop-color="${night}"/><stop offset=".34" stop-color="${night}" stop-opacity=".92"/><stop offset=".76" stop-color="${night}" stop-opacity="0"/></linearGradient>
  <rect width="1200" height="360" fill="url(#veil)"/>
  <g transform="translate(32 57) scale(1.65)">${mark}</g>
  <g font-family="Inter,DejaVu Sans,sans-serif" fill="#fff">
    <text x="202" y="178" font-size="88" font-weight="700" letter-spacing="-5">OpenTV</text>
    <text x="80" y="250" font-size="25" fill="#ffe5d9">Open-source IPTV for Android, Android TV and the web</text>
  </g>
</svg>`;
write(docs + 'banner.svg', banner);

// Link previews need a raster image with a taller aspect ratio than the README.
const social = banner.replace('height="360" viewBox="0 0 1200 360"', 'height="630" viewBox="0 -135 1200 630"')
  .replace('<rect width="1200" height="360"', '<rect y="-135" width="1200" height="630"')
  .replace('translate(1200 -282)', 'translate(1200 -255)');
await sharp(Buffer.from(social)).png().toFile(root + docs + 'social.png');
