import { expect, test, type Page } from '@playwright/test';
import { health, mockApi, train } from './mockApi';

test.skip(!!process.env.E2E_LIVE, 'needs the mocked trains');

const L = 'subway:048000_L..N01R';
const select = (page: Page, kind: 'train' | 'station', id: string) =>
  page.evaluate(([k, d]) => window.dispatchEvent(new CustomEvent(`tracknyc:select-${k}`, { detail: d })), [kind, id]);

async function open(page: Page, view: '2d' | '3d') {
  await page.goto(`/?view=${view}`);
  await expect(page.getByTestId('train-count')).not.toHaveText(/^0 trains/, { timeout: 45_000 });
}

async function pickView(page: Page, view: '2d' | '3d') {
  const toggle = page.getByRole('button', { name: 'Filters' });
  if (!(await page.getByTestId(`view-${view}`).isVisible())) await toggle.click();
  await page.getByTestId(`view-${view}`).check();
}

test('"Stop following" works during the fly-in', async ({ page }) => {
  await mockApi(page);
  await open(page, '3d');
  await select(page, 'train', L);
  const button = page.getByTestId('follow-toggle');
  await expect(button).toHaveText('Stop following');
  await button.click();
  await expect(button).toHaveText('Ride along');
  await page.waitForTimeout(2000); // longer than the fly-in
  await expect(button).toHaveText('Ride along');
});

test('3D can be retried after the models failed to load', async ({ page }) => {
  await mockApi(page);
  await page.route('**/models/*.glb', (r) => r.abort());
  await open(page, '2d');
  await pickView(page, '3d');
  await expect(page.getByTestId('model-error')).toBeVisible({ timeout: 15_000 });
  await expect(page.getByTestId('view-2d')).toBeChecked();
  await page.unroute('**/models/*.glb');
  const model = page.waitForResponse('**/models/car-head.glb');
  await pickView(page, '3d');
  expect((await model).ok()).toBe(true);
  await page.waitForTimeout(1000);
  await expect(page.getByTestId('view-3d')).toBeChecked();
  await expect(page.getByTestId('model-error')).toBeHidden();
});

test('the line map returns when the selected train finishes its trip', async ({ page }) => {
  await mockApi(page);
  let finished = false;
  await page.route('**/api/stream/trains', (r) => {
    const now = new Date().toISOString();
    const entities = [train('048300_L..S01R', 'L', -73.93, 40.707, 240, 'Morgan Av')];
    if (!finished) entities.push(train('048000_L..N01R', 'L', -73.97, 40.724, 0, '1 Av'));
    return r.fulfill({
      status: 200,
      contentType: 'text/event-stream',
      body: `retry: 500\nevent: snapshot\ndata: ${JSON.stringify({ type: 'snapshot', seq: 1, generatedAt: now, sentAt: now, entities })}\n\n`
        + `event: health\ndata: ${JSON.stringify(health())}\n\n`,
    });
  });
  await open(page, '2d');
  if (!(await page.getByTestId('view-2d').isVisible())) await page.getByRole('button', { name: 'Filters' }).click();
  await page.getByTestId('filter-route-subway:L').click();
  await expect(page.getByTestId('line-panel')).toBeVisible();
  await select(page, 'train', L);
  await expect(page.getByTestId('train-panel')).toBeVisible();
  finished = true;
  await expect(page.getByTestId('line-panel')).toBeVisible({ timeout: 10_000 });

  // Its row on a departure board now says so instead of closing the board.
  await select(page, 'station', 'subway:L08');
  await page.getByTestId('departures').locator('tbody tr').first().click();
  await expect(page.getByTestId('station-panel')).toContainText('not on the map');
});
