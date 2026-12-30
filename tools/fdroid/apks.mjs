// The APKs of the F-Droid repository, taken from the releases and put beside the index that names them.
//   node tools/fdroid/apks.mjs <folder of the built page> <folder to keep them in>        (asks through gh)
// What does not have the size and the SHA-256 the index says stops the build.
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { copyFile, mkdir, readFile, readdir, rm } from 'node:fs/promises';

const [page, kept] = process.argv.slice(2);
const repo = `${page}/fdroid/repo`;
const index = JSON.parse(await readFile(`${repo}/index-v2.json`, 'utf8'));
const files = Object.values(index.packages).flatMap((p) => Object.values(p.versions)).map((v) => v.file);
const good = async (path, file) => {
  const bytes = await readFile(path).catch(() => null);
  return bytes?.length === file.size && createHash('sha256').update(bytes).digest('hex') === file.sha256;
};

await mkdir(kept, { recursive: true });
for (const file of files) {
  const named = /^\/(Rustify-(\d+\.\d+\.\d+-beta)-android-[\w-]+\.apk)$/.exec(file.name);
  if (!named) throw new Error(`Not one of ours: ${JSON.stringify(file.name)}`);
  const [, name, version] = named;
  if (!(await good(`${kept}/${name}`, file))) {
    execFileSync('gh', ['release', 'download', `v${version}`, '--repo', 'PabloSoage/Rustify', '--clobber', '-D', kept, '-p', name], { stdio: 'inherit' });
    if (!(await good(`${kept}/${name}`, file))) throw new Error(`${name} is not the one in the index`);
  }
  await copyFile(`${kept}/${name}`, `${repo}/${name}`);
}
const names = new Set(files.map((f) => f.name.slice(1)));
for (const old of await readdir(kept)) if (!names.has(old)) await rm(`${kept}/${old}`);
console.log(`${files.length} APKs`);
