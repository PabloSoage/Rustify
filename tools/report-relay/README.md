# Report relay

Lets someone without a GitHub account send a problem report from the app. Until `RELAY` is set, the app offers to share the report or to open it on GitHub.

1. Create a private repository for the reports and put its name in `wrangler.toml`.
2. Create a fine-grained GitHub token for that repository alone, with only *Issues: read and write*.
3. In this folder: `npx wrangler deploy` (with `--domain reports.example.org` for a domain of your own on Cloudflare), then `npx wrangler secret put GITHUB_TOKEN`.
4. Put the Worker's address in `RELAY` (`sharedUi/src/commonMain/kotlin/com/varuna/rustify/util/ProblemReport.kt`).

Anyone can post to it, so it limits how many reports an address sends and shows them as plain text.
