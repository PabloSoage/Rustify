// The web page, ready to publish: site/ with the screenshots it shows and what every release holds.
//   node tools/site/build.mjs [out]        (asks GitHub through gh, signed in or with GH_TOKEN)
import { execFileSync } from 'node:child_process';
import { cp, mkdir, readFile, rm, writeFile } from 'node:fs/promises';

const out = process.argv[2] ?? 'build/site';

// What the page is given is only what it uses, and only if it looks like it: anything else stops the build.
const like = (shape, value) => {
  if (typeof value !== 'string' || !shape.test(value)) throw new Error(`Not expected from GitHub: ${JSON.stringify(value)}`);
  return value;
};
const count = (value) => {
  if (!Number.isSafeInteger(value) || value < 0) throw new Error(`Not a count: ${JSON.stringify(value)}`);
  return value;
};
const answer = execFileSync('gh', ['api', '--paginate', '--slurp', 'repos/PabloSoage/Rustify/releases?per_page=100'], { encoding: 'utf8', maxBuffer: 1 << 28 });
const releases = JSON.parse(answer).flat().filter((r) => !r.draft).map((r) => ({
  tag: like(/^[\w.+-]{1,60}$/, r.tag_name),
  date: like(/^\d{4}-\d{2}-\d{2}T/, r.published_at).slice(0, 10),
  files: r.assets.map((a) => ({ name: like(/^[\w.+-]{1,200}$/, a.name), size: count(a.size), count: count(a.download_count) })),
}));

await rm(out, { recursive: true, force: true });
await mkdir(out, { recursive: true });
await cp('site', out, { recursive: true });
const page = await readFile('site/index.html', 'utf8');
for (const [, shot] of page.matchAll(/src="shots\/([\w/-]+)\.webp"/g)) {
  await cp(`assets/screenshots/${shot}.webp`, `${out}/shots/${shot}.webp`);
}
await writeFile(`${out}/releases.json`, JSON.stringify(releases));
console.log(`${releases.length} releases, in ${out}`);
