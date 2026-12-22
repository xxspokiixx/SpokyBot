import test from 'node:test';
import assert from 'node:assert/strict';
import { isNoonPacific, shouldProcessRelease } from './upstream-android-watch.mjs';

test('noon Pacific guard respects PST and PDT', () => {
  assert.equal(isNoonPacific(new Date('2026-12-22T20:00:00Z')), true);
  assert.equal(isNoonPacific(new Date('2026-12-22T19:00:00Z')), false);
  assert.equal(isNoonPacific(new Date('2026-07-22T19:00:00Z')), true);
  assert.equal(isNoonPacific(new Date('2026-07-22T20:00:00Z')), false);
});

test('two-phase state only processes uncompleted tags', () => {
  assert.equal(shouldProcessRelease('v1', null), true);
  assert.equal(shouldProcessRelease('v1', {}), true);
  assert.equal(shouldProcessRelease('v1', { lastCompletedTag: 'v1' }), false);
  assert.equal(shouldProcessRelease('v2', { lastCompletedTag: 'v1' }), true);
  assert.equal(shouldProcessRelease('', null), false);
});
