#!/usr/bin/env node
// Keep this entry point for release hooks. All platforms use the same verifier.
const { spawnSync } = require('node:child_process');
const path = require('node:path');
const script = path.join(__dirname, 'verify_release_apk.py');
const args = [script, ...process.argv.slice(2)];
const windows = process.platform === 'win32';
const result = spawnSync(windows ? 'py' : 'python3', windows ? ['-3', ...args] : args,
  { stdio: 'inherit', shell: false });
if (result.error) console.error(result.error.message);
process.exitCode = result.status ?? 1;
