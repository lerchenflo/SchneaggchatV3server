# Website indexing - log

Every attempt to get https://schneaggchat.lerchenflo.eu/ into Google, with the result. Add a dated line for
every new attempt and every Search Console reading, so the next try starts from what is already known.
Current work: `docs/done/website-seo-plan.md`.

## Setup
- Site: `schneaggchat.lerchenflo.eu` (this server; Nginx forces HTTPS: 301 + HSTS preload; direct IP, no
  Cloudflare). Old host `schneaggchatv3.lerchenflo.eu` is disabled (no DNS). `lerchenflo.eu` itself has no
  DNS record, `www.lerchenflo.eu` shows "Site Temporarily Down" (not this project).
- Search Console: Domain property `lerchenflo.eu` (also holds `hufly.lerchenflo.eu`, a separate project with
  the same "crawled, not indexed" problem).
- Reading Search Console from Claude: Safari with "Allow JavaScript from Apple Events" on; `osascript`
  `do JavaScript "document.body.innerText" in tab N of window 1`. Address the tab by index: a tab made with
  `make new tab` does not become the current tab. Reports: `.../search-console/index?resource_id=sc-domain%3Alerchenflo.eu`
  (pages), `.../search-console/sitemaps?...` (sitemaps); URL inspection works through the search bar input,
  a hand-built `/inspect?...&id=<url>` link gives 404.

## Timeline
| Date | What | Result |
|---|---|---|
| 2026-08-20 | Google crawled the old host `schneaggchatv3.lerchenflo.eu/` | crawled, not indexed |
| 2026-11-07 | `0aab756` sitemap.xml + new host `schneaggchat.lerchenflo.eu` | - |
| 2026-11-07 | Search Console validation of "Gecrawlt – zurzeit nicht indexiert" | failed (Fehlgeschlagen 07.11.26) |
| 2026-11-08 | `d6b670b` FAQ and donations rendered on the server (content in the HTML) | - |
| 2026-11-09 | `928eb06` robots.txt allowlist, admin panel off the public site, 404 for missing pages, noindex on reset/delete pages | - |
| 2026-11-18 | `7a92d95` page titles "Schneaggchat" instead of "Schneaggchat V3", hero text | - |
| 2026-11-22 | `46a0bb6` robots.txt allows `/sitemap.xml`; `09605e4` start page title + schema.org WebSite/SoftwareApplication JSON-LD | - |
| 2026-12-01 | Sitemap submitted in Search Console | "Konnte nicht abgerufen werden", never read |
| 2026-12-07 | Google crawled `/` (smartphone bot) | fetch OK, crawl + indexing allowed, canonical = `/`, still "Gecrawlt – zurzeit nicht indexiert" |
| 2026-12-11 | Checked an outside SEO list (Gemini): HTTPS, mixed content, robots, sitemap, CSR, JSON-LD, store links | all already fine, see "Ruled out" |
| 2026-12-11 | Search Console reading (details below); live test of `/sitemap.xml` | live test: "URL ist für Google verfügbar", so the old "couldn't fetch" status was stale |
| 2026-12-11 | Sitemap resubmitted in Search Console (via Safari) | "Sitemap wurde eingereicht"; status pending |
| 2026-12-11 | `305e34a`..`f03c7f4` (beta, not deployed yet): header/footer as server-rendered Thymeleaf fragment on all 9 pages (links visible without JS); Impressum `/impressum.html` (name and place from `.env`: `IMPRESSUM_NAME`, `IMPRESSUM_RESIDENCE`); sitemap with stats + impressum and `lastmod` | local stack: every page 200 with header/footer, `/index.html` 301; Docker API test PASS (0 problems) |
| 2026-12-11 | `dd9783e` comparison table: WhatsApp polls with custom options, "Stand: Dezember 2026" | - |
| 2026-12-11 | Deployed beta (`dd9783e`) | all 9 pages 200 with header/footer, `/index.html` 301; Impressum and privacy name/place were empty at first: the server's `docker-compose.yml` lacked the `IMPRESSUM_*` lines under `environment:` (`.env` alone is not enough); filled after adding them |
| 2026-12-11 | URL inspection of `/`, then "Indexierung beantragen" (via Safari) | before: "Gecrawlt – zurzeit nicht indexiert"; after: "Indexierung wurde beantragt" (priority crawl queue) |
| 2026-12-11 | Sitemaps report reading after the deploy | still "Konnte nicht abgerufen werden", type "Unbekannt", submitted 11.12.2026, 0 pages found (not read yet) |
| 2026-12-12 | `ee05249` (beta, not deployed yet): start page texts rewritten without slogans; headline "Die Chat-App aus Vorarlberg", title "Schneaggchat - Chat-App aus Vorarlberg für Android, iOS und Desktop", description and JSON-LD description to match; `lastmod` of `/` 2026-12-12 | - |

## Search Console on 2026-12-11
- 0 indexed, 11 not indexed (whole Domain property, last update 07.12.26).
- schneaggchat: `/` "Gecrawlt – zurzeit nicht indexiert"; `/?from=AppAgg.com&utm_...` "Duplikat – vom Nutzer
  nicht als kanonisch festgelegt" (fine: canonical points to `/`; shows that AppAgg.com links to the site).
- Google knows no other schneaggchat page: no referring page, no referring sitemap. faq/privacy/donations were
  never discovered (header/footer links were only added by JS, the sitemap was never read).
- hufly: 4 pages crawled-not-indexed, `/auth/*` 4xx, `/users/me` 401, `/cdn-cgi/l/email-protection` 404.

## Ruled out (checked 2026-12-11)
- HTTPS: `http://` 301 to `https://`, HSTS preload; no `http://` asset in any page (the outside list was wrong).
- robots.txt: allows `/`, the pages and `/sitemap.xml`; no `X-Robots-Tag`; no `noindex` on public pages.
- Googlebot user agent gets 200 for `/`, `/robots.txt`, `/sitemap.xml` (valid XML, `application/xml`).
- Content is in the HTML (not a JS-only page); JSON-LD present; store links are real `<a href>`.

## Open / next checks
- A few days after 2026-12-11: sitemap status should be "Erfolgreich" with the discovered pages.
- About a week after 2026-12-11: pages report, is `/` indexed after the indexing request? If not, request it again only after a content change (repeating changes nothing).
- Off-page links (by hand, not code): GitHub "About → Website" of both repos, store website/marketing URLs,
  Instagram bio. Google currently knows no page linking to the site.
- If `/` is still "crawled, not indexed" weeks after the sitemap is read and links exist: the remaining cause is
  Google's quality/importance judgment for a new site; more external links and more distinct content pages help.
