import { expect, test, type Page } from '@playwright/test';
import { mockApi } from './mockApi';

test.skip(({ hasTouch }) => !hasTouch, 'phones only');
test.skip(!!process.env.E2E_LIVE, 'taps depend on where the mocked trains are');

async function open(page: Page) {
  await mockApi(page);
  await page.goto('/?view=2d');
  await expect(page.getByTestId('train-count')).not.toHaveText(/^0 trains/, { timeout: 45_000 });
}

/** Screen position of a coordinate in the initial view (shared/mapStyle.ts, zoom 11). */
function onScreen(page: Page, lon: number, lat: number) {
  const { width, height } = page.viewportSize()!;
  const world = 512 * 2 ** 11;
  const x = (l: number) => (l / 360) * world;
  const y = (l: number) => (-Math.log(Math.tan(Math.PI / 4 + (l * Math.PI) / 360)) / (2 * Math.PI)) * world;
  return { x: width / 2 + x(lon) - x(-73.94), y: height / 2 + y(lat) - y(40.73) };
}

test('a tap just beside a station opens its board', async ({ page }) => {
  await open(page);
  const p = onScreen(page, -73.9761, 40.7513); // Grand Central
  await expect(async () => {
    await page.touchscreen.tap(p.x - 8, p.y - 7);
    await expect(page.getByTestId('station-panel')).toBeVisible({ timeout: 2_000 });
  }).toPass({ timeout: 20_000 });
});

test('the sheet shrinks and grows, and its close button stays in reach', async ({ page }) => {
  await open(page);
  await page.evaluate(() => window.dispatchEvent(new CustomEvent('tracknyc:select-station', { detail: 'subway:L08' })));
  const panel = page.getByTestId('station-panel');
  await expect(page.getByTestId('departures')).toBeVisible();
  const full = (await panel.boundingBox())!.height;
  await panel.getByRole('button', { name: 'Shrink panel' }).tap();
  await expect.poll(async () => (await panel.boundingBox())!.height).toBeLessThan(full / 2);
  await panel.getByRole('button', { name: 'Expand panel' }).tap();
  await expect.poll(async () => (await panel.boundingBox())!.height).toBe(full);
  await panel.locator('.panel-body').evaluate((el) => el.scrollTo(0, el.scrollHeight));
  await panel.getByRole('button', { name: 'Close' }).tap();
  await expect(panel).toBeHidden();
});

test('the filters pull up from the bottom and leave the map in view', async ({ page }) => {
  await open(page);
  const sheet = page.getByTestId('filters');
  const { height: screen } = page.viewportSize()!;
  const height = async () => (await sheet.boundingBox())!.height;
  const cdp = await page.context().newCDPSession(page);
  /** A finger drag on the sheet's header, `dy` pixels (negative is upwards). */
  const pull = async (dy: number) => {
    const box = (await sheet.locator('.filters-head').boundingBox())!;
    const x = box.x + box.width / 2;
    const y = box.y + 10;
    await cdp.send('Input.dispatchTouchEvent', { type: 'touchStart', touchPoints: [{ x, y }] });
    for (let i = 1; i <= 6; i++) {
      await cdp.send('Input.dispatchTouchEvent', { type: 'touchMove', touchPoints: [{ x, y: y + (dy * i) / 6 }] });
    }
    await cdp.send('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
  };

  await pull(-120); // up from the closed bar
  await expect.poll(height).toBeCloseTo(screen * 0.45, -1);
  await expect(page.getByTestId('filter-route-subway:L')).toBeInViewport();
  await pull(-200);
  await expect.poll(height).toBeCloseTo(screen - 92, -1); // settled, not mid-animation
  await pull(150); // a short pull down stops half way
  await expect.poll(height).toBeCloseTo(screen * 0.45, -1);
  await pull(150);
  await expect(page.getByTestId('view-3d')).toBeHidden();
});

for (const [name, size] of Object.entries({ portrait: { width: 320, height: 568 }, landscape: { width: 844, height: 390 } })) {
  test(`${name}: nothing overflows and filters are finger-sized`, async ({ page }) => {
    await page.setViewportSize(size);
    await open(page);
    await expect(page.getByTestId('view-3d')).toBeHidden(); // filters start folded away
    await page.getByRole('button', { name: 'Filters' }).tap();
    await expect(page.getByTestId('view-3d')).toBeVisible();
    const heights = await page.getByTestId('filters').locator('button:not(.filters-grab), label')
      .evaluateAll((els) => els.map((el) => el.getBoundingClientRect().height));
    expect(Math.min(...heights)).toBeGreaterThanOrEqual(40);
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(size.width);
  });
}
