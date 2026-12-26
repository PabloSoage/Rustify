// Takes the problem reports of people without a GitHub account and opens an issue for each, in a private
// repository. A Cloudflare Worker, because the token that can write there must not be in the app. See README.md.

const LONGEST = 60_000;
const headers = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Access-Control-Allow-Headers": "Content-Type",
};
const answer = (status, text) => new Response(text, { status, headers });

export default {
  async fetch(request, env) {
    if (request.method === "OPTIONS") return answer(204, null);
    if (request.method !== "POST") return answer(405, "POST only");
    if (Number(request.headers.get("Content-Length") ?? 0) > LONGEST * 4) return answer(413, "Too long");
    // The address is only a key to count by; it is not kept nor passed on.
    const { success } = await env.LIMIT.limit({ key: request.headers.get("CF-Connecting-IP") ?? "" });
    if (!success) return answer(429, "Too many reports, try later");

    let told;
    try {
      told = await request.json();
    } catch {
      return answer(400, "Not JSON");
    }
    const report = typeof told?.report === "string" ? told.report.trim().slice(0, LONGEST) : "";
    const contact = typeof told?.contact === "string" ? told.contact.trim().slice(0, 200) : "";
    if (!report) return answer(400, "Empty report");

    // Indented, it is shown as it was written: no links, images or mentions of anybody.
    const quoted = `${contact ? `Contact: ${contact}\n\n` : ""}${report}`.split(/\r?\n/).map((l) => `    ${l}`).join("\n");
    const made = await fetch(`https://api.github.com/repos/${env.REPOSITORY}/issues`, {
      method: "POST",
      headers: {
        Authorization: `Bearer ${env.GITHUB_TOKEN}`,
        Accept: "application/vnd.github+json",
        "User-Agent": "report-relay",
      },
      body: JSON.stringify({ title: `Report: ${report.split("\n")[0].replaceAll("@", "").slice(0, 80)}`, body: quoted }),
    });
    return made.ok ? answer(201, "Thank you") : answer(502, "Could not be passed on");
  },
};
