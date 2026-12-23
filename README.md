# FitGirl Archive (Kotlin Multiplatform Desktop)

A small Compose Multiplatform desktop app for browsing/searching the public FitGirl Repacks catalogue and sending a repack's magnet link to TorBox via its API. Intended for personal offline archiving of games you own.

Runs on **Windows, macOS, and Linux** (Kotlin/JVM desktop target with shared KMP common code). JDK 21+ is required to build; the Gradle wrapper is included.

## Run

```bash
# macOS / Linux
./gradlew run

# Windows
gradlew.bat run
```

Build a native app for your OS:

```bash
./gradlew package              # current OS installer
./gradlew packageDmg           # macOS DMG
./gradlew createDistributable  # portable app folder (Windows: zip it and run FitGirlArchive.exe)
./gradlew packageDeb           # Linux DEB
```
Windows releases ship as **FitGirlArchive-windows-portable.zip** — unzip and run `FitGirlArchive\FitGirlArchive.exe` (bundled JRE, no install or admin rights needed).

Verify live scraping (pagination, search, cover images, magnet extraction, TorBox error handling):

```bash
./gradlew smokeTest
```

## TorBox API key

Paste your key into the **TorBox API key** field in the top bar. It is stored locally in `~/.fitgirl-archive/api-key.txt` (or set the `TORBOX_API_KEY` environment variable, which takes precedence). Treat the key like a password — it grants full access to your TorBox account.

## How it works

1. **Horizontal provider tabs & vertical workspace tabs** — the header switches between **FitGirl**, **IGGGames**, **PCGamesTorrents**, **Dodi Repacks** and **Torrent Search**. Opened games and the JD monitor live in a vertical tab strip on the right side; **left-click a poster** for a quick-view modal, **middle-click a poster** (or *Open in new tab*) to open a dedicated tab. Tabs have ✕ close buttons; JD monitor is pinned.
2. **Home / search** — `FitGirlScraper.fetchPage(page, query)` handles both WordPress-grid (FitGirl, Dodi) and UIkit-article (IGGGames, PCGamesTorrents) listings with `?s=` search and `/page/N/` pagination, showing vertical 3:4 posters, titles, categories and dates. The first 5 pages load on launch (page 1 immediately, pages 2–5 in parallel), and further pages load as you scroll (with a *Load more* fallback). Poster aspect ratio comes from `assets/sample_poster.jpg` (375×500 → 0.75), a real FitGirl cover.
   - **Magnet availability & auto-matching:** FitGirl posts expose plain magnet links. IGGGames, PCGamesTorrents and Dodi Repacks hide theirs behind JS link generators or external redirects. When you open a game from those providers, the app **normalizes the title** (`TitleNormalizer` strips "Free Download", "[DODI Repack]", version/tag noise) and **automatically queries Jackett/Prowlarr** (`matchTorrentsForCurrent`), ranking results by word overlap. Matched results appear in the game view with cached badges, *Add to TorBox*, file checkboxes and *Send selected to JDownloader* — no copy/paste needed. There's also a **Find torrents** button to re-run the match.
3. **Game detail** — opens the post, parses metadata (genres, company, languages, original/repack size), screenshots and all magnet links (deduplicated by info hash; the primary 1337x magnet is used first).
4. **Cached status** — `TorBoxClient.checkCached(hash)` calls `GET /v1/api/torrents/checkcached?hash=...&format=object`. A green **Cached on TorBox** badge appears if available, otherwise **Not cached**. The optional **Check cache on cards** checkbox resolves hashes for the visible page so badges appear in the grid too.
5. **Add to TorBox** — `TorBoxClient.addMagnet(...)` calls `POST /v1/api/torrents/createtorrent` with `multipart/form-data` (`magnet`, `name`, `add_only_if_cached`). The result shows the TorBox torrent ID or an API error. Enable **Only add if cached** to skip uncached torrents.
6. **Select files → JDownloader** — after adding (or when cached), file names/sizes are loaded from TorBox (`checkcached?list_files=true` or `mylist?id=...`). Check/uncheck the files you want and click **Send selected to JDownloader**. `JDownloaderClient.addLinks(...)` calls JD2's local API `/linkgrabberv2/addLinks` with one `requestdl?token=...&torrent_id=...&file_id=...&redirect=true&append_name=true` permalink per checked file, with the game title as package name. *These permalinks contain your TorBox API key — don't share them; resetting the key revokes them.*
7. **JD download monitor** — pinned right-side tab polls `/downloadsV2/queryPackages` and `/downloadsV2/queryLinks` every 2.5 s, showing per-package and per-file progress, speed, ETA, status and destination folder.
   - **Folder handling:** leave *JD download folder* blank to use JD2's own default. If you set a path, the app checks/creates the folder locally before sending, normalizes Windows paths, and sets `overwritePackagizerRules: true` so JD2 actually uses it instead of failing with *folder not found*. Links are sent in batches of 15, and JD's structured API error responses are surfaced verbatim.
8. **Silent install (Windows only)** — choose the downloaded `setup.exe`, an install folder, and installer type (Inno Setup `/VERYSILENT /SUPPRESSMSGBOXES /NORESTART /SP- /DIR=... /LOG=...` or NSIS `/S /D=...`). The exact command is previewed before clicking **Run silent install**; output is logged to `~/.fitgirl-archive/<name>-install.log`. Most (not all) FitGirl repacks use Inno Setup — custom `[Code]` prompts or selective components can still block, so test new repacks first.
9. **Poster matching** — `PosterMatcher` normalizes a title, checks previously scraped covers, then queries Steam's public store search (`/api/storesearch/`) and picks a vertical `library_600x900_2x.jpg` portrait when available. Used for Torznab results and catalogue cards missing a cover; cached in memory for the session.

## Torrent Search (Jackett / Prowlarr)

TorBox has **no public torrent search API** (`/v1/api/downloads/search` only searches your own account). The **Torrent Search** tab therefore queries a local indexer proxy:

1. Install **Jackett** (`http://127.0.0.1:9117`, Windows installer) or **Prowlarr** (`http://127.0.0.1:9696`, Windows installer) and add your public indexers in its web UI.
2. In the app's *Torrent Search* tab pick the backend, set the URL and indexer API key, and click **Test**.
   - **Jackett** queries `/api/v2.0/indexers/all/results?apikey=...&query=...` (Jackett's JSON API, `all` aggregate indexer), reading `MagnetUri`, `Link`, `Size`, `Seeders`, `Peers`, `Tracker`. *Test* also lists configured indexers from `/api/v2.0/indexers`; a diagnostic line under the status shows the exact endpoint and result count.
   - **Prowlarr** queries `/api/v1/search?query=...` with `X-Api-Key` (JSON).
3. Search by game name → results show title, indexer, size, seeders/leechers and a TorBox **Cached** badge (batch `checkcached` by info hash).
4. **Add to TorBox** sends the magnet through the existing flow, loads the torrent's file list, lets you select files, and **Send selected to JDownloader** hands the chosen `requestdl` permalinks to JD2.

Verify both parsers offline with `./gradlew torznabSmokeTest` (and `./gradlew jdSmokeTest` for the JD client).
- **Jackett result parsing:** reads `<torznab:attr name="magneturl">` / `infohash` / `size` / `seeders` / `peers`, not just `<link>` (which is often Jackett's `/dl/...` proxy URL). If an indexer supplies only a `.torrent` link, the app downloads those bytes and uploads the torrent file to TorBox via multipart `file`.
- **Diagnostics:** *Test* reports the enabled indexer names (Jackett `/api/v2.0/Indexers`) so you can confirm at least one public indexer is configured and green.

## OTA updates

On startup (and via *Check updates* in the header), the app queries `https://api.github.com/repos/savrum/fitboy/releases/latest`, compares `tag_name` to `APP_VERSION`, and offers a one-click **Download & install** for the matching OS asset:
- **Windows portable:** downloads `FitGirlArchive-windows-portable.zip`, extracts it to `.update-new`, then runs a small `apply-update.cmd` that waits for the current app to exit, copies the new files over the app folder, and relaunches `FitGirlArchive.exe`.
- **macOS:** downloads `FitGirlArchive-macos.dmg` and opens it (drag to Applications, then restart).
- Updates are stored in `%USERPROFILE%\.fitgirl-archive\updates` (or `~/.fitgirl-archive/updates`).


## JDownloader 2 setup (Windows / macOS / Linux)

JD2 is controlled externally, not embedded. In JD2: **Settings → Advanced Settings → search `RemoteAPI` → enable `Deprecated API` → restart JD2** (default `http://127.0.0.1:3128`, loopback-only and unauthenticated). Set the URL in the app's *JDownloader* tab and click **Test**.

You do **not** need to enter your TorBox key into JD2's TorBox plugin — the app hands JD file-specific TorBox CDN permalinks. If you also want JD's TorBox plugin, add `torbox.app` under *Add Premium Account* in JD2 (one-time manual setup).

## Structure

```
src/commonMain/kotlin/archive/
  Models.kt            # data classes + TorBox response envelopes
  Platform.kt          # expect declarations (HTTP client, API key storage, clipboard, browser)
  FitGirlScraper.kt    # Ktor + KSoup HTML parsing (listing, search, detail, magnets)
  TorBoxClient.kt      # TorBox v1 checkcached, createtorrent, file lists, requestdl permalinks
  TorznabClient.kt     # Jackett Torznab XML + Prowlarr JSON search client
  PosterMatcher.kt     # Title-normalized Steam / cached-cover portrait matching
  JDownloaderClient.kt # JD2 local Deprecated API: addLinks, queryPackages, queryLinks
  ArchiveViewModel.kt  # UI state, coroutines, cache map, JD polling
  App.kt               # Compose Multiplatform UI (catalogue, detail, JD monitor)
src/desktopMain/kotlin/archive/
  Platform.kt          # OkHttp engine, local file settings, AWT clipboard/browser
  Main.kt              # desktop entry point + Coil image loader
src/desktopMain/kotlin/archive/
  SmokeTest.kt         # live parser / API smoke check
```

