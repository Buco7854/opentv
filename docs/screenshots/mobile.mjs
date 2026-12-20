import assert from 'node:assert/strict';
import { chromium } from 'playwright';

const browser = await chromium.launch({ executablePath: process.env.PW_EXECUTABLE || undefined });
try {
  for (const width of [320, 360, 384, 412]) {
    const page = await browser.newPage({
      baseURL: process.env.OPENTV_SCREENSHOT_URL || 'http://127.0.0.1:5173',
      viewport: { width, height: 648 }, hasTouch: true, isMobile: true, locale: 'fr-FR',
    });
    page.setDefaultTimeout(5000);
    await page.addInitScript(() => {
      localStorage.setItem('opentv.accessToken', 'docs-token');
      localStorage.setItem('language', 'fr');
      localStorage.setItem('activePlaylist', '1');
    });

    async function open(path, selector) {
      await page.goto(path);
      await page.locator(selector).first().waitFor();
      await page.evaluate(() => document.fonts.ready);
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth) <= width,
        path + ' overflows at ' + width);
    }

    await open('/', '.live-tile');
    await page.locator('.home-feature').waitFor();
    assert.ok(!await page.locator('.feature-search').isVisible(), 'Search covers the featured artwork');
    await page.evaluate(() => window.scrollTo({ top: document.documentElement.scrollHeight, behavior: 'instant' }));
    const last = await page.locator('.library-source').last().boundingBox();
    const add = await page.locator('.library-add').boundingBox();
    const dock = await page.locator('.dock').boundingBox();
    assert.ok(add.y - last.y - last.height >= 12, 'Add needs space after the last source');
    assert.ok(dock.y - add.y - add.height >= 12, 'Dock covers Add');

    const buttons = page.locator('.dock .dock-btn');
    for (const index of [1, 2, 3, 0]) {
      await buttons.nth(index).tap();
      await buttons.nth(index).and(page.locator('[aria-current="page"]')).waitFor();
      assert.equal(await page.locator('.dock .active').count(), 1);
      const issues = await buttons.evaluateAll(items => items.filter(button => {
        const label = button.querySelector('.dock-label');
        return getComputedStyle(button).backgroundColor !== 'rgba(0, 0, 0, 0)'
          || button.clientHeight < 44 || label.scrollWidth > button.clientWidth + 1;
      }).map(button => button.textContent));
      assert.deepEqual(issues, [], 'Highlighted or cramped buttons after tap at ' + width + ': ' + issues);
    }

    await page.locator('.dock .library-menu').tap();
    await page.locator('.dock .library-menu[aria-expanded="true"]').waitFor();
    assert.equal(await page.locator('.dock .active').count(), 1);
    const menu = page.locator('.quick-menu');
    await menu.waitFor();
    assert.ok(await menu.evaluate(el => el.scrollHeight <= el.clientHeight + 1), 'More scrolls at ' + width);
    assert.equal(await menu.locator('.playlist-option').count(), 0);
    await page.keyboard.press('Escape');
    await page.locator('.dock .library-menu[aria-expanded="false"]').waitFor();
    await buttons.first().and(page.locator('[aria-current="page"]')).waitFor();

    await page.locator('.dock .library-menu').tap();
    await menu.getByRole('button', { name: 'Administration' }).tap();
    await page.locator('.admin-navigation').waitFor();
    assert.equal(await menu.count(), 0);
    await page.locator('.admin-create').tap();
    await page.locator('.admin-create-dialog').waitFor();
    assert.ok(await page.locator('.admin-form').first().evaluate(el => el.scrollHeight <= el.clientHeight + 1),
      'Nested admin scroll at ' + width);
    await page.keyboard.press('Escape');
    await page.locator('.library-switcher').tap();
    await page.locator('.playlist-option .icon-btn').first().tap();
    await page.getByRole('menu').waitFor();
    await page.keyboard.press('Escape');
    await page.locator('.playlist-add-action').tap();
    await page.locator('.playlist-form-dialog').waitFor();
    assert.equal(await page.getByRole('dialog').count(), 1);
    for (const path of ['/settings', '/admin']) {
      await open(path, '.workspace-navigation');
      assert.ok(await page.locator('.workspace-navigation').evaluate(el => el.scrollWidth <= el.clientWidth),
        'Hidden section labels at ' + path + ' on ' + width);
    }

    await open('/browse/1?t=1', '.category-grid');
    assert.equal(await page.locator('.browse-context-toolbar').count(), 0, 'Category total repeated under tabs');
    await open('/movie/content-movie-1001', '.action-row .dl-slot');
    const play = await page.locator('.action-row .btn:not(.tonal)').first().boundingBox();
    const download = await page.locator('.action-row .dl-slot').first().boundingBox();
    assert.ok(Math.abs(play.y - download.y) < 4, 'Download wrapped below Play');
    await open('/sessions', '.session-card');
    const chooser = await page.locator('.library-switcher').boundingBox();
    assert.ok(chooser.x + chooser.width <= width, 'Playlist chooser is offscreen');
    console.log('ok mobile', width);
    await page.close();
  }
} finally {
  await browser.close();
}
