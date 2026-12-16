const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const src = fs.readFileSync(path.resolve(__dirname, '../publish_to_telegram.js'), 'utf8');

// No real configuration, external calls, or files are used by the script under test.
function simulate(fault, only) {
  const calls = [];
  const proc = { env: { TELEGRAM_BOT_TOKEN: fault === 'token' ? '' : 'fixture',
    TELEGRAM_CHAT_ID: 'fixture', TELEGRAM_ONLY: only }, exitCode: 0 };
  const modules = { path, fs: {
    existsSync: x => x.endsWith('.apk') && fault !== 'apk',
    readFileSync: () => 'versionName = "99.0.0"', statSync: () => ({ size: 20 }),
    mkdirSync() {}, writeFileSync() {}, unlinkSync() {}
  }, child_process: {
    spawnSync(bin, args) {
      const method = args.find(a => a.startsWith('https://api.telegram.org/')).split('/').pop();
      if (method !== 'getMe') calls.push(method);
      return {status: fault === 'timeout' ? 28 : 0, stdout: JSON.stringify({
        ok: fault !== method, result: { message_id: fault === 'missingId' ? undefined : 101 }
      })};
    }
  }};
  vm.runInNewContext(src, {
    __dirname, require(name) { assert.ok(Object.hasOwn(modules, name)); return modules[name]; },
    process: proc, console: { log() {}, error() {}, warn() {} }
  }, { timeout: 3000 });
  return [proc.exitCode, calls];
}

test('release requires two confirmed message IDs', () => {
  assert.deepEqual(simulate(), [0, ['sendMessage', 'sendDocument']]);
  for (const fault of ['token', 'apk', 'timeout', 'sendMessage', 'sendDocument', 'missingId']) {
    assert.equal(simulate(fault)[0], 1, fault);
  }
});

test('a manual retry does not resend the delivered part', () => {
  assert.deepEqual(simulate(null, 'apk'), [0, ['sendDocument']]);
  assert.deepEqual(simulate(null, 'announcement'), [0, ['sendMessage']]);
  assert.equal(simulate(null, 'unexpected')[0], 1);
});
