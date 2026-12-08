#!/usr/bin/env node
// Build dispatcher for targets.json: --list, core, one target, or all.
import { spawnSync } from 'node:child_process';
import { accessSync, constants, copyFileSync, existsSync, mkdirSync, readFileSync, readdirSync, realpathSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const DIST = path.join(ROOT, 'dist');
const WIN = process.platform === 'win32';
const CORE_JDK = 17;

function fail(message, code = 2) { console.error(`error: ${message}`); process.exit(code); }

function property(key) {
  const text = readFileSync(path.join(ROOT, 'gradle.properties'), 'utf8');
  return text.match(new RegExp(`^${key}\\s*=\\s*(.*)$`, 'm'))?.[1].trim();
}

const MOD_NAME = property('mod_name');
const VERSION = property('version');
let targets;
try { targets = JSON.parse(readFileSync(path.join(ROOT, 'targets.json'), 'utf8')).targets; }
catch (error) { fail(`cannot read targets.json: ${error.message}`); }
if (!targets || typeof targets !== 'object' || Array.isArray(targets)) fail('targets.json has no "targets" object');

function list() {
  console.log('Target\tEnabled\tJDK\tRuntime\tAUI Editor');
  for (const [name, t] of Object.entries(targets)) {
    console.log(`${name}\t${t.enabled ? 'yes' : 'no'}\t${t.jdk}\t${t.runtime}\t${t.auiEditor ? 'yes' : 'no'}`);
  }
}

function javaMajor(home) {
  const bin = path.join(home, 'bin');
  const java = path.join(bin, WIN ? 'java.exe' : 'java');
  if (!existsSync(java) || !existsSync(path.join(bin, WIN ? 'javac.exe' : 'javac'))) return null;
  const r = spawnSync(java, ['-version'], { encoding: 'utf8', timeout: 15_000, windowsHide: true });
  if (r.error || r.status !== 0) return null;
  const m = `${r.stdout}${r.stderr}`.match(/version\s+"(?:1\.)?(\d+)/);
  return m ? Number(m[1]) : null;
}

function scan(parent, jdk, add) {
  let names;
  try { names = readdirSync(parent); } catch { return; }
  const re = new RegExp(`(?:^|[^0-9])(?:1\\.)?${jdk}(?:[^0-9]|$)`);
  for (const name of names) if (re.test(name)) {
    add(path.join(parent, name));
    add(path.join(parent, name, 'Contents', 'Home'));
  }
}

function jdkCandidates(jdk) {
  const found = [];
  const add = (home) => {
    if (!home) return;
    const resolved = path.resolve(home);
    if (!found.includes(resolved)) found.push(resolved);
  };
  for (const key of [`JAVA_HOME_${jdk}`, ...(jdk === 8 ? ['JAVA_HOME_1_8'] : [])]) {
    if (process.env[key]) add(process.env[key]);
  }
  if (process.env.JAVA_HOME) add(process.env.JAVA_HOME);
  if (WIN) {
    const bases = [process.env.ProgramFiles || 'C:\\Program Files', process.env['ProgramFiles(x86)']].filter(Boolean);
    for (const base of bases) scan(path.join(base, 'Java'), jdk, add);
  } else {
    scan('/usr/lib/jvm', jdk, add);
    add('/usr/java/latest');
    add('/opt/java/openjdk');
    if (process.platform === 'darwin') scan('/Library/Java/JavaVirtualMachines', jdk, add);
  }
  for (const entry of (process.env.PATH || '').split(path.delimiter)) {
    const java = path.join(entry, WIN ? 'java.exe' : 'java');
    if (!existsSync(java)) continue;
    try { add(path.dirname(path.dirname(realpathSync(java)))); } catch { /* broken launcher */ }
  }
  return found;
}

function resolveJdk(jdk) {
  if (!Number.isInteger(jdk) || jdk <= 0) fail(`invalid jdk in targets.json: ${jdk}`);
  for (const home of jdkCandidates(jdk)) {
    if (javaMajor(home) !== jdk) continue;
    console.log(`[jdk] ${jdk} -> ${home}`);
    return home;
  }
  fail(`no JDK ${jdk} with javac found`, 3);
}

function runGradle(cwd, tasks, jdkHome, label) {
  const env = { ...process.env, JAVA_HOME: jdkHome };
  const pathKey = Object.keys(process.env).find((key) => key.toUpperCase() === 'PATH') || 'PATH';
  env[pathKey] = `${path.join(jdkHome, 'bin')}${path.delimiter}${env[pathKey] || ''}`;
  let command, args, shown;
  if (WIN) {
    if (!existsSync(path.join(cwd, 'gradlew.bat'))) fail(`missing gradlew.bat in ${cwd}`);
    command = process.env.ComSpec || 'cmd.exe';
    args = ['/d', '/c', '.\\gradlew.bat', ...tasks];
    shown = `.\\gradlew.bat ${tasks.join(' ')}`;
  } else {
    const wrapper = path.join(cwd, 'gradlew');
    if (!existsSync(wrapper)) fail(`missing gradlew in ${cwd}`);
    let ok = true;
    try { accessSync(wrapper, constants.X_OK); } catch { ok = false; }
    if (ok) { command = wrapper; args = tasks; shown = `./gradlew ${tasks.join(' ')}`; }
    else { command = '/bin/sh'; args = [wrapper, ...tasks]; shown = `/bin/sh ./gradlew ${tasks.join(' ')}`; }
  }
  console.log(`[gradle] ${label}: ${shown}`);
  const result = spawnSync(command, args, { cwd, env, stdio: 'inherit' });
  const code = result.error ? 1 : (result.status ?? 1);
  console.log(`[gradle] ${label} exit=${code}`);
  if (result.error) console.error(`[gradle] ${label}: ${result.error.message}`);
  if (code !== 0) process.exit(1);
}

function expectedJar(parts) {
  if (!MOD_NAME || !VERSION) fail('missing mod_name or version in gradle.properties');
  return `${MOD_NAME}-${parts.join('-')}-${VERSION}.jar`;
}

function copyJar(directory, filename) {
  const source = path.join(directory, filename);
  if (!existsSync(source)) fail(`missing main jar: ${path.relative(ROOT, source)}`, 4);
  mkdirSync(DIST, { recursive: true });
  copyFileSync(source, path.join(DIST, filename));
  console.log(`[copied] ${path.relative(ROOT, source)} -> dist/${filename}`);
}

function buildCore() {
  runGradle(ROOT, [':api:jar', ':core:jar'], resolveJdk(CORE_JDK), 'core');
  copyJar(path.join(ROOT, 'api', 'build', 'libs'), expectedJar(['api']));
  copyJar(path.join(ROOT, 'core', 'build', 'libs'), expectedJar(['core']));
}

function buildTarget(name, target) {
  const taskOk = typeof target.task === 'string' && /^[a-z][a-z0-9:_-]*$/i.test(target.task);
  if (typeof target.dir !== 'string' || !taskOk) fail(`invalid matrix entry for ${name}`);
  const cwd = path.resolve(ROOT, target.dir);
  if (!existsSync(cwd) || !statSync(cwd).isDirectory()) fail(`target directory not found: ${target.dir}`);
  runGradle(cwd, [target.task], resolveJdk(target.jdk), name);
  copyJar(path.join(cwd, 'build', 'libs'), expectedJar([name]));
}

function buildAll() {
  const enabled = Object.entries(targets).filter(([, t]) => t.enabled === true);
  if (!enabled.length) fail('no enabled targets');
  buildCore();
  for (const [name, t] of enabled) buildTarget(name, t);
}

const [command, ...rest] = process.argv.slice(2);
if (!command) {
  console.log('Usage: node scripts/build-target.mjs --list | core | <target> | all');
  process.exit(2);
}
if (rest.length) fail(`unexpected arguments: ${rest.join(' ')}`);
if (command === '--list') list();
else if (command === 'core') buildCore();
else if (command === 'all') buildAll();
else {
  if (!Object.prototype.hasOwnProperty.call(targets, command)) fail(`unknown target "${command}"`);
  if (targets[command].enabled !== true) fail(`target "${command}" is disabled`);
  buildTarget(command, targets[command]);
}
