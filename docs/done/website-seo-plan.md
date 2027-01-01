# Website SEO - Plan
Status: done · Date: 2026-12-11

## Goal
Get https://schneaggchat.lerchenflo.eu/ indexed by Google. Search Console (Domain property `lerchenflo.eu`,
read 2026-12-11): 0 pages indexed; `/` is "Gecrawlt – zurzeit nicht indexiert" (crawled 07.12.2026, fetch OK,
indexing allowed, canonical correct, no referring page, no referring sitemap). Sitemap submitted 01.12.2026
shows "Konnte nicht abgerufen werden", never read; the live test on 11.12.2026 fetches it fine, so the
status is stale. Google only knows `/`: faq, privacy and donations were never discovered.
History of every indexing attempt: `docs/website-indexing-log.md` (add a line per new attempt).

## Scope / non-goals
- In scope: shared server-rendered header/footer, Impressum page, sitemap (missing URLs + lastmod),
  comparison table recheck, Search Console actions after deploy.
- Non-goals: hufly.lerchenflo.eu (separate project), schneaggchatv3.lerchenflo.eu (disabled, no DNS;
  Google drops it), HTTPS (Nginx already forces it: 301 + HSTS preload), JSON-LD and store links
  (already in place), the auth result pages in `templates/auth/` (no header/footer today).
- Off-page signals (done by hand by the user, no code): GitHub "About → Website" of both repos,
  Play Store / App Store website and marketing URL, Instagram bio link.

## Decisions
| # | Question | Decision | Why | Date |
|---|---|---|---|---|
| 1 | Impressum | Yes: new `/impressum.html`, linked in the footer under "Rechtliches" | MedienG §25 Offenlegung, also needed even for a small private site | 2026-12-11 |
| 2 | Impressum content | Media owner's name and place of residence (town only, values in `.env`), contact schneaggchat@gmail.com, purpose of the site | Legal minimum for small sites; same name/email as in the privacy policy | 2026-12-11 |
| 3 | "Stand: September 2026" | Recheck the competitor facts in the table on the web, fix what changed, set "Dezember 2026" | Outdated date; facts may have changed | 2026-12-11 |
| 4 | Header/footer without JS | One Thymeleaf fragment; the 5 static pages + Impressum become templates with routes in `WebsiteController` | One copy, server-rendered, crawlers see all internal links | 2026-12-11 |
| 5 | Sitemap lastmod | Real date per page, updated by hand when a page's content changes; rule in CLAUDE.md | Google ignores lastmod when it is inaccurate | 2026-12-11 |
| 6 | Missing sitemap URLs | Add `/stats.html` and `/impressum.html` | Already allowed in robots.txt / new page | 2026-12-11 |
| 7 | Vori `compare_note` | Update the date in `strings-de-at.xml` too (only that line) | Vori visitors would keep the old date | 2026-12-11 |
| 8 | Sitemap resubmit | Done before deploy, 11.12.2026 via Safari | Live test fetches it; old status was stale | 2026-12-11 |
| 9 | Impressum name + place | From `.env` (`IMPRESSUM_NAME`, `IMPRESSUM_RESIDENCE`) via compose and `application.properties`, not in the repo | User request | 2026-12-11 |
| 10 | lastmod on DB pages | None for faq, donations, stats | Content comes from the database, a hand-kept date would be wrong | 2026-12-11 |
| 11 | End check | Start the site locally for the user to look at, plus the Docker API test | User request | 2026-12-11 |
| 12 | Privacy policy name | From `.env` too: sentence split into `privacy_s1_text_before`/`_after` (de, en, de-at) with the server-rendered name between | User wants no name in the repo, but named directly in the policy | 2026-12-11 |
| 13 | Privacy policy date | "Zuletzt aktualisiert" 11.12.2026 | The controller sentence changed | 2026-12-11 |
| 14 | Server place in privacy policy | `privacy_s4_text` split like s1, full place "town, country" from `.env` (`IMPRESSUM_RESIDENCE`, user wants both in one value), sentence rephrased to end with the place, postcode dropped | Same town as the Impressum | 2026-12-11 |
| 15 | Comparison table recheck | No web recheck; user says only WhatsApp changed: polls with custom options. WhatsApp cell "Eigene Optionen, sonst nur einfache Umfragen" (en/Vori too), date "Dezember 2026" | User knows the competitors; saves the research | 2026-12-11 |

## Reuse
- `website/WebsiteController.kt:11` - already renders faq/stats/donations; gets the new page routes.
- `templates/faq.html`, `stats.html`, `donations.html` - already Thymeleaf; switch to the fragment.
- `static/js/header_footer.js:2-52` - header/footer markup moves from here into the fragment (data-i18n
  keys unchanged). The JS keeps the i18n loader, language bar, mobile toggle and version line.
- `static/privacypolicy.html` - layout (`.privacy-policy`, `.policy-section`) reused for the Impressum.
- `core/security/UnauthenticatedEntryPoint.kt:36` - `/index.html` keeps its 301 to `/`.
- Duplicate removed: header nav and footer exist today as JS strings used by 8 pages; afterwards one
  fragment `templates/fragments/layout.html` (`header`, `footer`), reusable by every later page.

## Design
- `templates/fragments/layout.html`: `th:fragment="header"` and `th:fragment="footer"`, same markup and
  data-i18n keys as today's JS strings; footer gains "Impressum" (`nav_impressum`).
- Pages replace `<div id="header-container">` / `<div id="footer-container">` with
  `th:replace="~{fragments/layout :: header}"` / `footer`.
- Moved pages keep their URLs: `/`, `/privacypolicy.html`, `/delete_account.html`, `/reset_password.html`,
  `/reset_password_form.html`, new `/impressum.html`; plain `@GetMapping` returning the template name.
- During the move, `header_footer.js` injects only where the old containers still exist; the inject
  code is removed once no page uses them (step 3).
- Impressum text: German inline + `strings-en.xml`; de-at falls back to German (CLAUDE.md rule).

## Compatibility + migration
- No API or app change; all URLs stay the same (reset-password mail links with `?token=` keep working,
  the token is read by JS). No data migration.
- Thymeleaf parses the moved pages: none contains `[[` or `[(` (checked), add `xmlns:th`.

## Security + privacy
- New public route `/impressum.html` (static content, no data): `permitAll` in `SecurityConfig`, robots
  `Allow`. CSP unchanged (no inline script). The Impressum publishes name + town + email (user decision).

## Steps
1. [x] Fragment + existing templates (`7ff3954`) - `templates/fragments/layout.html` (new), `js/header_footer.js` (inject
   only if container exists), `templates/faq.html`, `stats.html`, `donations.html` - check: Docker API
   test, pages look as before, language switch + mobile menu work - rollback: revert files.
2. [x] Move start page + privacy (`7d7b757`) - `templates/index.html`, `templates/privacypolicy.html` (moved from
   static), `WebsiteController.kt` (`/`, `/privacypolicy.html`), `UnauthenticatedEntryPoint.kt` (doc example
   `/impressum.html` -> `/missing.html`) - check: compile, API test, `/index.html` 301.
3. [x] Move account pages (`9dd2f11`) - `templates/delete_account.html`, `reset_password.html`, `reset_password_form.html`,
   `WebsiteController.kt`, `js/header_footer.js` (remove inject code) - check: API test, reset/delete flow.
4. [x] Impressum page (`24c3738`) - `templates/impressum.html`, `WebsiteController.kt`, `SecurityConfig.kt`,
   `robots.txt`, `scripts/docker-test/api_test.py` (page list at :402 + a `call()` per page route for coverage) - check: API test.
5. [x] Footer link + texts + sitemap - `fragments/layout.html`, `strings-de.xml`, `strings-en.xml`,
   `sitemap.xml` (stats, impressum, lastmod), `CLAUDE.md` (lastmod rule) - check: XML valid, footer link.
5b. [x] Impressum values from `.env` - `templates/impressum.html` (`th:text`), `WebsiteController.kt` (`@Value`),
   `application.properties`; then `docker-compose.yml`, `server_docker/docker-compose.yml`, `.env.example`, `.env`
   (two reviews, max 5 files each).
5c. [x] Privacy policy name from `.env` - `templates/privacypolicy.html`, `WebsiteController.kt`, `strings-de.xml`,
   `strings-en.xml`, `strings-de-at.xml` (only own lines; the user's uncommitted line stays out of the commit).
6. [x] Comparison table - no web recheck (decision 15): only the WhatsApp poll cell and the date, `templates/index.html`,
   `strings-de.xml`, `strings-en.xml`, `strings-de-at.xml` (`compare_polls_whatsapp`, `compare_note`); lastmod of `/`
   already 2026-12-11 - check: user reviews the changed cells.
7. [x] After deploy (no code, with the user's OK): sitemap already resubmitted 11.12.2026; indexing for `/`
   requested 11.12.2026 ("Indexierung wurde beantragt"). Follow-up checks of the sitemap and pages report are in
   `docs/website-indexing-log.md` ("Open / next checks").

## Done criteria + verification
- At the end (user asked 2026-12-11): Docker `scripts/docker-test/run.sh api` green and every page renders
  with header, footer, language switch and mobile menu.
- View-source of every page shows header and footer links without JS.
- Search Console: sitemap status "Erfolgreich" with 6 discovered pages; later pages move to "Indexiert".

## Open points
