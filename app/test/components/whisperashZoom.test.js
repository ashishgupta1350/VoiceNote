const test = require("node:test");
const assert = require("node:assert/strict");

const load = () => import("../../src/utils/whisperashZoom.ts");

test("text size steps through the levels and stops at both ends", async () => {
  const { stepZoom, ZOOM_LEVELS } = await load();
  assert.equal(stepZoom(1, 1), 1.1);
  assert.equal(stepZoom(1.1, 1), 1.25);
  assert.equal(stepZoom(1, -1), 0.9);
  assert.equal(stepZoom(1.5, 0), 1);
  assert.equal(stepZoom(ZOOM_LEVELS.at(-1), 1), ZOOM_LEVELS.at(-1));
  assert.equal(stepZoom(ZOOM_LEVELS[0], -1), ZOOM_LEVELS[0]);
});

test("a saved size that isn't a level snaps to the nearest one, and junk means 100%", async () => {
  const { normalizeZoom } = await load();
  assert.equal(normalizeZoom("1.25"), 1.25);
  assert.equal(normalizeZoom(1.3), 1.25);
  assert.equal(normalizeZoom(9), 1.75);
  for (const junk of [null, undefined, "", "abc", 0, -2, Number.NaN, {}]) assert.equal(normalizeZoom(junk), 1);
});

test("Ctrl + plus / minus / 0 are the shortcuts; other keys and Alt combinations are not", async () => {
  const { zoomShortcut } = await load();
  const key = (k, mods = {}) => ({ key: k, ctrlKey: false, metaKey: false, altKey: false, ...mods });
  assert.equal(zoomShortcut(key("=", { ctrlKey: true })), 1);
  assert.equal(zoomShortcut(key("+", { ctrlKey: true })), 1);
  assert.equal(zoomShortcut(key("-", { ctrlKey: true })), -1);
  assert.equal(zoomShortcut(key("0", { metaKey: true })), 0);
  assert.equal(zoomShortcut(key("=")), null);
  assert.equal(zoomShortcut(key("-", { ctrlKey: true, altKey: true })), null);
  assert.equal(zoomShortcut(key("k", { ctrlKey: true })), null);
});

test("labels read as percentages", async () => {
  const { zoomLabel } = await load();
  assert.equal(zoomLabel(1), "100%");
  assert.equal(zoomLabel(1.25), "125%");
  assert.equal(zoomLabel(0.9), "90%");
});
