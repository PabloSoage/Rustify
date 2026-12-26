// The web page, ready to publish: site/ with the screenshots it shows and what every release holds.
//   node tools/site/build.mjs [out]        (GITHUB_TOKEN raises GitHub's hourly limit)
import { cp, mkdir, rm, writeFile } from 'node:fs/promises';

const out = process.argv[2] ?? 'build/site';
const headers = { 'User-Agent': 'rustify-site', ...(process.env.GITHUB_TOKEN && { Authorization: `Bearer ${process.env.GITHUB_TOKEN}` }) };

const releases = [];
for (let page = 1; ; page++) {
  const answer = await fetch(`https://api.github.com/repos/PabloSoage/Rustify/releases?per_page=100&page=${page}`, { headers });
  if (!answer.ok) throw new Error(`GitHub answered ${answer.status}`);
  const some = await answer.json();
  releases.push(...some);
  if (some.length < 100) break;
}

await rm(out, { recursive: true, force: true });
await mkdir(out, { recursive: true });
await cp('site', out, { recursive: true });
for (const shot of ['audio-lab', 'dj', 'travel-route', 'backends', 'platforms/ios-dj', 'platforms/ios-settings', 'platforms/macos-local-music', 'platforms/web-search']) {
  await cp(`assets/screenshots/${shot}.webp`, `${out}/shots/${shot}.webp`);
}
await writeFile(`${out}/releases.json`, JSON.stringify(releases.filter((r) => !r.draft).map((r) => ({
  tag: r.tag_name,
  date: r.published_at.slice(0, 10),
  files: r.assets.map((a) => ({ name: a.name, size: a.size, count: a.download_count })),
}))));
console.log(`${releases.length} releases, in ${out}`);
