// Vista uses the same path coordinates on the web and in Android VectorDrawables.
// Keep gradient coordinates in user space so Android doesn't need SVG bounding boxes.
const aerial = 'M37 19L50 32L63 19';
const screen = 'M16 45Q16 32 29 32H71Q84 32 84 45V66Q84 79 71 79H29Q16 79 16 66Z';
const square = 'M0 0H100V100H0Z';
const gradients = {
  backdrop: [[45, 20, 83], [[0, '30212D'], [.56, '1C141E'], [1, '0E0D15']]],
  sunset: [[0, 0, 0, 100], [[0, '6D2842'], [.26, 'E05240'], [.48, 'FF9244'], [.66, 'FFD78A'], [1, 'C23F31']]],
  sunlight: [[52, 54, 47], [[0, 'FFEDAB'], [.36, 'FFCE58', .92], [1, 'FF9030', 0]]],
  shadow: [[0, 49, 97, 62.77], [[0, '6C2540'], [.5, 'AD3C39'], [1, '54223A']]],
  dune: [[0, 62.7, 88, 81.35], [[0, 'FC7441'], [.48, 'E04538'], [1, '641737']]],
  rim: [[0, 32, 0, 79], [[0, 'FFF6C2', .42], [.52, 'FFD281', .38], [1, 'FF8850', .52]]],
};
const landscape = [
  [square, 'sunset'],
  [square, 'sunlight'],
  ['M38.2 53a13.8 13.8 0 1 1 27.6 0a13.8 13.8 0 1 1 -27.6 0Z', '#FFF6C4'],
  ['M0 28L24 36L40 38L0 36Z M61 46L78 43L98 44Z', '#FFF1CA', .32],
  ['M0 42L11 46L25 54L31 54L46 61L54 59L59 60L74 51L79 52L100 44V100H0Z', '#DC5A35'],
  ['M0 49L16 56L21 55L36 62L46 64L58 65L70 61L74 61L89 53L100 56V100H0Z', 'shadow'],
  ['M0 57C22 58 47 79 100 74V100H0Z', '#411B36'],
  ['M0 85C25 84 53 60 100 63V100H0Z', 'dune'],
  ['M0 85C25 84 53 60 100 63C66 64 34 86 0 91Z', '#FF9E59'],
];

function svgGradient(id) {
  const [[x, y, z, endY], stops] = gradients[id];
  const type = endY === undefined ? 'radialGradient' : 'linearGradient';
  const position = endY === undefined ? `cx="${x}" cy="${y}" r="${z}"` : `x1="${x}" y1="${y}" x2="${z}" y2="${endY}"`;
  const colors = stops.map(([offset, color, opacity = 1]) =>
    `<stop offset="${offset}" stop-color="#${color}" stop-opacity="${opacity}"/>`).join('');
  return `<${type} id="${id}" gradientUnits="userSpaceOnUse" ${position}>${colors}</${type}>`;
}

export const mark = `<defs>
    <clipPath id="screen"><path d="${screen}"/></clipPath>
    ${['sunset', 'sunlight', 'shadow', 'dune', 'rim'].map(svgGradient).join('\n    ')}
  </defs>
  <path d="${aerial}" fill="none" stroke="#FF9866" stroke-width="5.6" stroke-linecap="round"/>
  <g clip-path="url(#screen)">
    <g transform="translate(12 16) scale(.76)">
      ${landscape.map(([d, paint, opacity = 1]) =>
        `<path d="${d}" fill="${paint.startsWith('#') ? paint : 'url(#' + paint + ')'}" opacity="${opacity}"/>`).join('\n      ')}
    </g>
  </g>
  <path d="${screen}" fill="none" stroke="url(#rim)" stroke-width=".42"/>`;

export const icon = radius => `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100" width="100" height="100" role="img" aria-label="OpenTV">
  <defs>${svgGradient('backdrop')}</defs>
  <rect width="100" height="100" rx="${radius}" fill="url(#backdrop)"/>
  ${mark}
</svg>`;

function androidPath(d, paint, opacity = 1, strokeWidth) {
  const attr = strokeWidth ? 'strokeColor' : 'fillColor';
  const style = strokeWidth ? ` android:strokeWidth="${strokeWidth}" android:strokeLineCap="round"` : '';
  const path = `<path android:pathData="${d}"${style}`;
  if (paint.startsWith('#')) return `${path} android:${attr}="${paint}" android:fillAlpha="${opacity}" />`;
  const [[x, y, z, endY], stops] = gradients[paint];
  const position = endY === undefined
    ? `android:type="radial" android:centerX="${x}" android:centerY="${y}" android:gradientRadius="${z}"`
    : `android:startX="${x}" android:startY="${y}" android:endX="${z}" android:endY="${endY}"`;
  const colors = stops.map(([offset, color, alpha = 1]) => {
    const hex = Math.round(alpha * 255).toString(16).padStart(2, '0');
    return `<item android:offset="${offset}" android:color="#${hex}${color}" />`;
  });
  return `${path}>
    <aapt:attr name="android:${attr}">
        <gradient ${position}>
            ${colors.join('\n            ')}
        </gradient>
    </aapt:attr>
</path>`;
}

const indent = content => content.replaceAll('\n', '\n    ');
export function group(content, x, y, scale = 1) {
  return `<group android:translateX="${x}" android:translateY="${y}" android:scaleX="${scale}" android:scaleY="${scale}">
    ${indent(content)}
</group>`;
}

export const androidBackground = androidPath(square, 'backdrop');
export const androidMark = [
  androidPath(aerial, '#FF9866', 1, 5.6),
  group(`<clip-path android:pathData="${screen}" />\n` +
    group(landscape.map(layer => androidPath(...layer)).join('\n'), 12, 16, .76), 0, 0),
  androidPath(screen, 'rim', 1, .42),
].join('\n');

// Themed launchers use one alpha mask. Leave a gap between the sun and ridge.
export const monochrome = [
  androidPath(aerial + screen, '#FFFFFF', 1, 5.6),
  androidPath('M41 51a9 9 0 1 1 18 0a9 9 0 1 1 -18 0Z', '#FFFFFF'),
  androidPath('M16 55L32 60L47 68L61 65L84 54V66Q84 79 71 79H29Q16 79 16 66Z', '#FFFFFF'),
].join('\n');
