import test from 'node:test';
import assert from 'node:assert/strict';
import { mkdtemp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { main, isNoonPacific, shouldProcessRelease, validateTag } from './upstream-android-watch.mjs';

const SCRIPT = fileURLToPath(new URL('./upstream-android-watch.mjs', import.meta.url));
const originalCwd = process.cwd();
let tempDir;
let originalFetch;
let originalOutput;
let originalToken;

test.beforeEach(async () => {
  tempDir = await mkdtemp(join(tmpdir(), 'omb-watch-'));
  process.chdir(tempDir);
  await mkdir('.github');
  originalFetch = globalThis.fetch;
  originalOutput = process.env.GITHUB_OUTPUT;
  originalToken = process.env.GITHUB_TOKEN;
  process.env.GITHUB_OUTPUT = join(tempDir, 'github_output');
  delete process.env.GITHUB_TOKEN;
});

test.afterEach(async () => {
  globalThis.fetch = originalFetch;
  if (originalOutput === undefined) delete process.env.GITHUB_OUTPUT;
  else process.env.GITHUB_OUTPUT = originalOutput;
  if (originalToken === undefined) delete process.env.GITHUB_TOKEN;
  else process.env.GITHUB_TOKEN = originalToken;
  process.chdir(originalCwd);
  await rm(tempDir, { recursive: true, force: true });
});

async function run(...args) {
  process.argv = [process.execPath, SCRIPT, ...args];
  await main();
  let raw = '';
  try {
    raw = await readFile(process.env.GITHUB_OUTPUT, 'utf8');
  } catch (error) {
    if (error.code !== 'ENOENT') throw error;
  }
  return Object.fromEntries(
    raw.trim().split('\n').filter(Boolean).map((line) => {
      const i = line.indexOf('=');
      return [line.slice(0, i), line.slice(i + 1)];
    }),
  );
}

function stubRelease(release, status = 200) {
  let calls = 0;
  globalThis.fetch = async () => {
    calls++;
    return { ok: status < 400, status, json: async () => [release] };
  };
  return () => calls;
}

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

test('validateTag rejects non-strings, empties and CRLF', () => {
  assert.equal(validateTag('v0.1.213'), 'v0.1.213');
  assert.throws(() => validateTag(''));
  assert.throws(() => validateTag('v1\nnew_release=true'));
  assert.throws(() => validateTag(undefined));
});

test('guard writes should_run to GITHUB_OUTPUT', async () => {
  const out = await run('guard');
  assert.equal(out.should_run, String(isNoonPacific(new Date())));
});

test('check emits new release outputs and record persists the tag', async () => {
  stubRelease({ tag_name: 'v2', html_url: 'https://example.test/releases/tag/v2' });
  const out = await run('check');
  assert.deepEqual(out, {
    new_release: 'true',
    tag: 'v2',
    prev: '',
    url: 'https://example.test/releases/tag/v2',
  });

  await run('record', '--tag', 'v2');
  const state = JSON.parse(await readFile('.github/upstream-android-watch-state.json', 'utf8'));
  assert.equal(state.lastCompletedTag, 'v2');
});

test('check suppresses an already completed tag', async () => {
  await run('record', '--tag', 'v2');
  stubRelease({ tag_name: 'v2', html_url: 'https://example.test/releases/tag/v2' });
  const out = await run('check');
  assert.equal(out.new_release, 'false');
  assert.equal(out.tag, '');
});

test('check retries transient API failures and stops on permanent ones', async () => {
  let calls = 0;
  globalThis.fetch = async () => {
    calls++;
    return calls === 1
      ? { ok: false, status: 503 }
      : { ok: true, status: 200, json: async () => [{ tag_name: 'v3', html_url: 'https://example.test/v3' }] };
  };
  assert.equal((await run('check')).tag, 'v3');
  assert.equal(calls, 2);

  const permanentCalls = stubRelease({ tag_name: 'v3' }, 404);
  await assert.rejects(() => run('check'), /404/);
  assert.equal(permanentCalls(), 1);
});

test('check fails closed on corrupt state and malformed upstream tags', async () => {
  await mkdir('.github', { recursive: true });
  await writeFile('.github/upstream-android-watch-state.json', '{corrupt', 'utf8');
  stubRelease({ tag_name: 'v2', html_url: 'https://example.test/v2' });
  await assert.rejects(() => run('check'), /JSON|Unexpected token/);

  for (const body of ['null', '[]', '"v1"']) {
    await writeFile('.github/upstream-android-watch-state.json', body, 'utf8');
    stubRelease({ tag_name: 'v2', html_url: 'https://example.test/v2' });
    await assert.rejects(() => run('check'), /Invalid watch state/);
  }

  await rm('.github/upstream-android-watch-state.json');
  stubRelease({ tag_name: 'v2\r\nnew_release=true', html_url: 'https://example.test/v2' });
  await assert.rejects(() => run('check'), /Unexpected upstream release tag/);
});

test('record validates --tag before writing state', async () => {
  await assert.rejects(() => run('record'), /requires --tag/);
  await assert.rejects(() => run('record', '--tag', 'bad\ntag'), /Unexpected upstream release tag/);
  await assert.rejects(() => readFile('.github/upstream-android-watch-state.json', 'utf8'));
});

test('check exhausts retries and rejects empty release arrays', async () => {
  const exhausted = stubRelease({ tag_name: 'v3' }, 503);
  await assert.rejects(() => run('check'), /503/);
  assert.equal(exhausted(), 3);

  globalThis.fetch = async () => ({ ok: true, status: 200, json: async () => [] });
  await assert.rejects(() => run('check'), /Unexpected upstream release tag/);
});

test('check retries TimeoutError and sends Authorization when GITHUB_TOKEN is set', async () => {
  process.env.GITHUB_TOKEN = 'test-token';
  let calls = 0;
  globalThis.fetch = async (_url, options) => {
    assert.equal(options.headers.Authorization, 'Bearer test-token');
    calls++;
    if (calls === 1) {
      const error = new Error('timed out');
      error.name = 'TimeoutError';
      throw error;
    }
    return { ok: true, status: 200, json: async () => [{ tag_name: 'v4', html_url: 'https://example.test/v4' }] };
  };
  assert.equal((await run('check')).tag, 'v4');
  assert.equal(calls, 2);
});
