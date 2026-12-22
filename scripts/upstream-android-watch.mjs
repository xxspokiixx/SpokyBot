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

export function shouldProcessRelease(tag, state) {
  return Boolean(tag) && state?.lastCompletedTag !== tag;
}

async function readState() {
  try {
    return JSON.parse(await readFile(STATE_PATH, 'utf8'));
  } catch {
    return {};
  }
}

async function output(values) {
  const lines = Object.entries(values).map(([key, value]) => `${key}=${value ?? ''}`);
  if (process.env.GITHUB_OUTPUT) {
    await appendFile(process.env.GITHUB_OUTPUT, `${lines.join('\n')}\n`);
  } else {
    console.log(lines.join('\n'));
  }
}

async function main() {
  const [command, ...args] = process.argv.slice(2);

  if (command === 'guard') {
    const shouldRun = isNoonPacific();
    await output({ should_run: String(shouldRun) });
    return;
  }

  if (command === 'check') {
    const response = await fetch(RELEASES_URL, {
      headers: { Accept: 'application/vnd.github+json', 'User-Agent': 'SpokyBot-upstream-watch' },
    });
    if (!response.ok) throw new Error(`GitHub releases API returned ${response.status}`);
    const [release] = await response.json();
    const tag = release?.tag_name;
    if (typeof tag !== 'string' || /[\r\n]/.test(tag)) {
      throw new Error('Unexpected upstream release tag');
    }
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
    const tag = args[args.indexOf('--tag') + 1];
    if (!tag || args.indexOf('--tag') < 0) throw new Error('record requires --tag <tag>');
    const state = { lastCompletedTag: tag, completedAt: new Date().toISOString() };
    await writeFile(STATE_PATH, `${JSON.stringify(state, null, 2)}\n`);
    return;
  }

  throw new Error(`Unknown command: ${command}`);
}

if (resolve(process.argv[1] ?? '') === fileURLToPath(import.meta.url)) {
  await main();
}
