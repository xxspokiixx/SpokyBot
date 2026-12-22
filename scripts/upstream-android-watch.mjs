import { readFile, writeFile, appendFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { resolve } from 'node:path';

export const STATE_PATH = '.github/upstream-android-watch-state.json';
const RELEASES_URL = 'https://api.github.com/repos/milind-soni/OpenMausBot/releases?per_page=1';

export function isNoonPacific(date = new Date()) {
  const hour = new Intl.DateTimeFormat('en-US', {
    timeZone: 'America/Los_Angeles',
    hour: '2-digit',
    hourCycle: 'h23',
  }).format(date);
  return hour === '12';
}

export function validateTag(tag) {
  if (typeof tag !== 'string' || !tag || /[\r\n]/.test(tag)) {
    throw new Error('Unexpected upstream release tag');
  }
  return tag;
}

export function shouldProcessRelease(tag, state) {
  return Boolean(tag) && state?.lastCompletedTag !== tag;
}

async function readState() {
  let raw;
  try {
    raw = await readFile(STATE_PATH, 'utf8');
  } catch (error) {
    if (error.code === 'ENOENT') return {};
    throw error;
  }
  const state = JSON.parse(raw);
  if (state === null || typeof state !== 'object' || Array.isArray(state)) {
    throw new Error('Invalid watch state');
  }
  if (state.lastCompletedTag !== undefined) validateTag(state.lastCompletedTag);
  return state;
}

async function fetchLatestRelease() {
  const headers = { Accept: 'application/vnd.github+json', 'User-Agent': 'SpokyBot-upstream-watch' };
  if (process.env.GITHUB_TOKEN) headers.Authorization = `Bearer ${process.env.GITHUB_TOKEN}`;
  let lastError;
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      const response = await fetch(RELEASES_URL, { headers, signal: AbortSignal.timeout(10_000) });
      if (!response.ok) {
        lastError = new Error(`GitHub releases API returned ${response.status}`);
        if (![403, 429, 500, 502, 503, 504].includes(response.status)) throw lastError;
      } else {
        const payload = await response.json();
        if (!Array.isArray(payload)) throw new Error('Unexpected releases API payload');
        return payload[0];
      }
    } catch (error) {
      if (error.name === 'TimeoutError' || error instanceof TypeError) lastError = error;
      else throw error;
    }
    if (attempt < 2) await new Promise((done) => setTimeout(done, 1000 * (attempt + 1)));
  }
  throw lastError;
}

async function output(values) {
  const lines = Object.entries(values).map(
    ([key, value]) => `${key}=${String(value ?? '').replace(/[\r\n]/g, '')}`,
  );
  if (process.env.GITHUB_OUTPUT) {
    await appendFile(process.env.GITHUB_OUTPUT, `${lines.join('\n')}\n`);
  } else {
    console.log(lines.join('\n'));
  }
}

export async function main() {
  const [command, ...args] = process.argv.slice(2);

  if (command === 'guard') {
    const shouldRun = isNoonPacific();
    await output({ should_run: String(shouldRun) });
    return;
  }

  if (command === 'check') {
    const release = await fetchLatestRelease();
    const tag = validateTag(release?.tag_name);
    const state = await readState();
    const isNew = shouldProcessRelease(tag, state);
    await output({
      new_release: String(isNew),
      tag: isNew ? tag : '',
      prev: isNew ? (state.lastCompletedTag ?? '') : '',
      url: isNew ? (release.html_url ?? '') : '',
    });
    return;
  }

  if (command === 'record') {
    const tagIndex = args.indexOf('--tag');
    if (tagIndex < 0) throw new Error('record requires --tag <tag>');
    const tag = validateTag(args[tagIndex + 1]);
    const state = { lastCompletedTag: tag, completedAt: new Date().toISOString() };
    await writeFile(STATE_PATH, `${JSON.stringify(state, null, 2)}\n`);
    return;
  }

  throw new Error(`Unknown command: ${command}`);
}

if (resolve(process.argv[1] ?? '') === fileURLToPath(import.meta.url)) {
  await main();
}
