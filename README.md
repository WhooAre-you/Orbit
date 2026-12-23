# Orbit

A personal Android app that brings daily apps and custom tools together in one place, instead of everything being scattered around. The long-term goal is for it to become the phone's launcher, but the current work is the dashboard itself, step by step, with every version tested on the phone before building on top of it.

> This file is the project's main reference and is updated with every change or new decision. The detailed plan is in [PLAN.md](PLAN.md).

## Basics

- **Platform:** Android, native Kotlin (not Rust/Tauri — the WebView costs RAM, and real launcher features need Kotlin anyway).
- **Target device:** a mid-range Android phone with limited free storage — lightness is a hard requirement, not a luxury.
- **Size target:** first version under 10 MB, aiming for 3–6 MB. No bundled FFmpeg (tens of MB); trim/compress uses Android's built-in media APIs.
- **Performance target:** no background service, no periodic updates, app icons loaded only as shown and cached small, heavy tools loaded on demand and closed after use. Idle battery use close to zero.
- **Look:** true black (AMOLED screen, pixels off, saves battery) with white/silver monochrome accents, short smooth animations. The launcher icon is a vector adaptive icon (white planet, silver tilted orbit ring, white satellite dot on true black), and the accent color lives in one place: `res/values/colors.xml`.

## Screens

- **Home:** search on top, a "nearest thing" card, group filter chips, daily apps, my tools. Sections can be reordered or hidden (Tools > Home layout); apps are added, removed and reordered right on Home via Edit mode or long-press — nothing is fixed.
- **Tools:** the built-in tools, each as its own page, plus Appearance (background/accent colors, presets or custom hex) and Home layout.
- **Study:** subjects linked to folders on the phone (Storage Access Framework, no storage permission). PDF, images and video open inside Orbit; Word/PowerPoint open in an external viewer (Android has no built-in office renderer, and no heavy office library is bundled).
- **All:** every app on the phone with live search and group filters — the part that could later become the launcher's base. Long-press pins to Home or adds to a group.
- **Schedule:** user-created categories (e.g. exams, other) with filters; one category can be marked ★ priority so its nearest item always shows first on Home and is never displaced by other items. Items are fully editable (title, date, time, category), stored locally.

App shortcuts open the app itself normally, without jumping into a specific page or chat.

## Built-in tools

Custom small programs live as tools inside Orbit instead of separately installed apps, to save space. Each tool is a separate module with its own code and data, registered in a tools list; adding a tool means writing its page and registering it, and removing one does not break the rest.

- **Scheduled automation tool** — the first tool: a small existing utility ported in as a module, running once a day with WorkManager. Its page shows the last run and its result, a "run now" button, and a notification if its sign-in expires instead of failing silently.
- **Expenses** — light money/expense tracking, with a home card showing today's/month's spending.
- **PDF tools** — in-app viewer (PdfRenderer, fit-to-width, sharp re-render on zoom, pinch/double-tap zoom, swipe paging) with highlight drawing saved per file+page, delete page, add blank/image page, save a copy with highlights drawn in, images to PDF, and merge PDFs. Edits always save as a new file chosen by the user; originals are never overwritten. Merging/editing re-renders pages as images, so text is no longer selectable in the output.
- **Trim & compress** — trim and compress video and audio to save space, using Android's built-in APIs.
- **My files** — cloud drive and course materials in one place.
- **Screen recording / screenshot** — a later phase (annoying permissions).

## Chat and the bridge

- **Assistant bridge:** Orbit itself gets a cloud message mailbox, and the assistant checks it through a lightweight watcher that wakes it when a new message arrives, so it can reply or send a defined signal/command to the app (add an expense, update the nearest-thing card, run a scheduled tool). Linking is by code, not by signing in with the assistant's account, and the password never enters the app. Commands are a limited, signed list — not open control of the phone.
- **Other models:** the option to add an API key for one or more models (such as Gemini), stored encrypted on the phone.
- **Other assistants:** connecting other assistants, if they have an API or a way to link.
- **Chats:** a separate chat per participant, or one group chat containing them all, with @mentions or "everyone replies".

## Status

v0.5.2 (video: first-frame poster, explicit unsupported-codec/damaged message with Open in external player, no blank rectangle; note typing undo per burst). v0.5.1 (search directly under Open file/New note; Recent deduped, URL-decoded, untitled empty notes removed; Nearest card fully above nav; video own always-visible play/pause + seek + time controls, restart after completion). v0.5.0 (calculator buttons never below ~44dp: history/spacing shrink first, scroll only below ~700dp; Home Open file/New note above search, Study renamed Files, Study files renamed My files, empty home sections hidden). v0.4.9 (calculator scales to screen height instead of scrolling: keypad rows share the height left after display/history, short screens shrink history then spacing/text, scroll only below ~520dp; whole keypad incl. 0/00 visible without scrolling). v0.4.8 (notes have no drawing canvas/pen and no empty card - title and free text directly on the page, optional blocks, Undo for text/blocks; PDF Draw group unchanged; horizontal rows show a clear trailing chevron scroll affordance; multi-PDF merge verified at 42 pages from two 21-page files; checked at 720x1280). v0.4.7 (overflow fixes: note/PDF-note toolbars visibly scroll horizontally with fading edge, scrollbar and end padding so last item comes fully into view; calculator compacted and vertically scrollable with result visible first and Matrix/System as a scrollable chip row; first screen: two big Open file / New note buttons, Recent files/notes (one tap resumes last page/place), then Calculator/Matrix/System/Converter/Schedule tools; same screen on first use, no onboarding; empty screens keep one clear exit/action button). v0.4.6 (general ease-of-use hub, not a study app: first-use Open PDF / Start note entry, share text/link/image/PDF into Orbit as a note or the reader, resume last page per file, unified search over apps/notes/schedule/folders, photo notes, PDF selection -> Solve into system/calculator, MCQ training from a text/JSON file one question at a time with correction and score, real matrix rendering with square brackets/aligned columns/stacked fractions plus copy solution and save-steps-as-block, calculator bottom-row inset fix and 6-decimal trimmed results, toned-down chrome so content is brightest; open-page notes: title, free writing and a drawing canvas with pen/eraser/undo in a bottom toolbar, flat blocks as optional inserts, no auto block; PDF bottom bar grouped into Edit PDF (text, highlight, selection, page ops, save annotated copy) and Draw (pen, marker, eraser), annotations saved in-app and in a JSON file beside the original when the folder grant allows, fit-width/fit-page toggle; fractions rendered stacked - numerator over bar over denominator - in system steps, matrix cells, labels and calculator history/result). v0.4.5 (full scientific calculator kept beside the matrix tools: trig + inverse, log/ln, roots, powers, factorial, 1/x, pi/e, memory, DEG/RAD + INV, recent history above the keypad, ANS; system-of-equations solver as a block and a tool card: named unknowns x1..xn renamable, coefficient grid [A|b] or typed equations parsed into the grid, Gaussian elimination to reduced form with exact fractions and row-operation steps, unique / infinite with free variables / no solution; full-screen reading now grows the page edge-to-edge with immersive system bars; chip rows scroll horizontally instead of clipping):
v0.4.3 (notes as free blocks — question/step/note in any order, type chip, insert matrix/calculator/converter in any block, drag reorder, undo; calculator + HTML/C++ code tools from v0.4.2; PDF search prefetches text and re-runs the saved query on open):
v0.4.1 (toolbar: Notes prominent second, Hide icon-only at edge, single-line labels; dark dialogs app-wide; search status text; lazy PDF stream decoding):
v0.4.0: solution sheet / Notes (one editor, two entries: draggable half-screen sheet over the PDF page stored per document+page, and a standalone Notes tool with titled notes and optional subject link; question blocks with numbered steps, Enter for a new step, long-press delete/duplicate/copy/convert with undo bar, matrix steps 2x2 up to 5x5 with fractions and negatives, number-base converter with two's complement pinned as a step, matrix calculator - determinant/inverse/transpose/scalar/add/subtract/multiply with exact fractions, impossible operations explained; notes and highlights remap when pages are deleted/added; no finger drawing yet), file navigation (viewer ✕ close button and start-edge swipe back to the file list with scroll preserved, folder breadcrumb with tap-to-jump levels, Back to subject from any depth, system back closes the viewer first then pops one folder level), in-document PDF search (own lightweight text extractor with ToUnicode support; results with page numbers, tap jumps to the page with the term marked; clear message when a file has no text layer), toolbar hide + full-screen reading (tap page to restore chrome). In-app language choice (Tools > Language: English default or Arabic, persisted; full UI translation across Home/Tools/Study/All/schedule/dialogs/PDF toolbar/update prompts, RTL layout in Arabic, Arabic dates with Western digits, user data never translated). v0.3.4: dark card-language dialogs (surface, hairline, white text; pickers too), filled rounded title field, Date/Time labels, monochrome icons. v0.3.3: hero card separation (stronger hairline, top-down gradient with a 4% lift at the top), countdown shown once by the orbit ring (date/time only in the text line), filled white 4dp dot on the arc, and scroll bottom padding so the last item can rise fully above the navigation bar; add/edit schedule dialog with single-line title, side-by-side date/time buttons, category chips ending in "+ New", Save disabled until a title is typed, next-quarter-hour default, red Delete and priority row in edit mode; PDF region render uses one uniform scale, centered. v0.3.2: monochrome restored everywhere (category shades derived from the accent, white/silver by default; no colored category palette), larger orbit ring with a single-word unit, star-only category label, accent-filled open-subject button, monochrome tool icons, All-apps header gap removed and chevrons dropped from app rows. v0.3.1: schedule-screen polish — bottom navigation hidden inside overlay screens, a real empty state (one line plus a centered accent add button), outline-only "+ Category" chip, and the long-press hint shown once. v0.3.0: UI overhaul — file cards with real thumbnails (PDF first page, image, video frame; colored type badges for office files/folders), a rebuilt PDF viewer (page fitted inside the frame and centered, sharp rendering at 2x screen width plus visible-region re-render after zoom, pinch about the fingers, double-tap zoom, pan clamped to page bounds, swipe to turn pages, one compact monochrome bottom toolbar), and a richer Home/schedule look (nearest-thing hero card with category-tinted gradient, an orbit ring showing time left with a dot on the arc, live per-minute countdown, and an open-subject-files button linked from the schedule editor; timeline schedule cards with date blocks, gradient surfaces, icon chips, section hierarchy) that still follows the user's background/accent choices. v0.2.1: update check on every app open (throttled to once per 30 minutes) with automatic in-app download and progress, then an install prompt. v0.2.0: editable schedule with categories and a ★ priority category on Home, Home edit mode (add/remove/reorder apps in place), user groups with filter chips on Home and All, reorderable/hideable home sections, appearance colors (presets + custom hex, default white/silver on true black), study subjects linked to phone folders with in-app PDF/image/video viewing, and PDF tools (highlight, delete/add page, images to PDF, merge). Plain Android Views + Kotlin stdlib only (no AndroidX/Compose), minSdk 29, APK under 1 MB, permissions unchanged (INTERNET + REQUEST_INSTALL_PACKAGES for OTA only).

## Updates

Orbit checks GitHub Releases for a newer version on every app open (throttled to at most once per 30 minutes, no background service) and from Tools > Check for updates. When a newer release exists it downloads automatically in-app with progress shown, then prompts to install — Android still requires the user's install confirmation outside Google Play, and there are no delta updates there, so an update is a full APK download and install; the APK is small, so that is only a few MB. A downloaded update that was postponed is reused instead of downloading again. The installer only accepts packages signed with the same key as the installed app. Note: the checker uses the public GitHub API with no token, so release assets must be publicly downloadable for it to work.

## Signing and CI

Every build, including trial APKs, is signed with one fixed release key so updates install over previous versions without uninstalling. The keystore and passwords live outside this repo and are provided to CI as repository secrets (`ORBIT_KEYSTORE_BASE64`, `ORBIT_KEYSTORE_PASSWORD`, `ORBIT_KEY_ALIAS`, `ORBIT_KEY_PASSWORD`); local builds read the same values from the environment (`ORBIT_KEYSTORE_PATH` plus the password/alias variables). GitHub Actions (`.github/workflows/build.yml`) runs an unsigned compile check on every push, builds the signed APK as an artifact, and attaches it to a GitHub Release on version tags (`v*`). If the signing secrets are missing, the signed job fails clearly instead of falling back to a different key.

## Building

Requires JDK 17 and the Android SDK (platform 35, build-tools 35).

```sh
gradle :app:assembleRelease  # Gradle 8.9
```

With the signing environment variables set, the output APK is signed with the fixed release key.

## Build order

1. Dashboard shell: the four screens, app shortcuts, "All" search, study screen. Tested on the phone.
2. The bridge and chat.
3. The scheduled automation tool first, then the rest of the tools one by one.
4. Launcher mode (optional, if it ends up opened daily) — last of all.

## Working rules

- Every update or new decision is recorded here and in PLAN.md, and code is pushed to GitHub as work progresses.
- Every version is tested on the real phone, and APK size and usage are reviewed before continuing on top of it.
- No keys, passwords, or personal data in the code or the repo, ever — the repo may be shown to other AI tools or used in a portfolio.
