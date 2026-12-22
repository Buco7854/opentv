const assert = require('node:assert/strict');
const test = require('node:test');

test('Cheerio can query and extract text from HTML', () => {
  const cheerio = require('cheerio');
  const $ = cheerio.load('<main><ul><li>one</li><li>two</li></ul></main>');
  assert.equal($('main').find('li').text(), 'onetwo');
});

test('HTML parser can extract RSS items', () => {
  const { parseFeed } = require('htmlparser2');
  const feed = parseFeed('<rss version="2.0"><channel><title>Feed</title><item><title>Item</title></item></channel></rss>');
  assert.equal(feed.items[0].title, 'Item');
});

test('Webpack error formatter can render a stack trace', () => {
  const PrettyError = require('pretty-error');
  assert.match(new PrettyError().render(new Error('example error')), /example error/);
});

test('SVG optimizer can match CSS selectors', () => {
  const { optimize } = require('svgo');
  const result = optimize('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><style>.shape{fill:red}</style><rect class="shape" width="10" height="10"/></svg>');
  assert.match(result.data, /(?:fill="red"|style="fill:red")/);
});
