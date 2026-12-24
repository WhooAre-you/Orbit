# Orbit Plan (Dashboard / Launcher)

Planning date: 2026-12-23

## The idea
A personal phone app that brings the apps and tools used every day into one place. It starts as a dashboard and may later become a real launcher.

## Device and limits
- A mid-range Android phone with limited free storage.
- First-version size cap: under 10 MB, target 3–6 MB.
- Light on battery and RAM: no background service, no periodic updates, icons only as shown.
- True-black dark theme (AMOLED) with white/silver monochrome accents, short animations at 90 Hz. Accent color is defined once in `res/values/colors.xml`; the launcher icon is a vector adaptive icon (white planet, silver tilted ring, white dot).

## Decisions made
- Look and tools first; the AI box later.
- Native Kotlin, not Rust/Tauri (the WebView eats RAM, and native widgets need Kotlin anyway).
- No FFmpeg inside the app; video trim/compress uses Android's built-in, hardware-accelerated media APIs.
- Recent Android versions only, since it is a personal app.
- Approved look direction: search on top, a "nearest thing" card, 8 daily apps, 4 tools, bottom navigation (Home / Tools / Study / All). The "wow" element is still to be added.
- App name: Orbit .
- Built with an AI coding assistant; trial APKs are produced for on-device testing.
- First real tool: a scheduled automation tool (see below).

## Daily apps
Configurable shortcuts to the user's most-used apps.
Shortcuts open the app itself normally, without jumping into a specific page or chat .

## Tools
- PDF tools: in-app viewer with highlights, delete/add page, images to PDF, merge PDFs (v0.2.0). Word/PowerPoint open in an external viewer — no native Android office renderer, no heavy library bundled.
- Video/audio trim and compress, mainly to save space.
- My files: cloud drive and course materials.
- Screen recording and screenshot: a later phase.
- AI box: a later phase. Asking a personal AI assistant directly from the app is not available through an official API; the alternatives are opening the assistant's chat with the text ready, or another AI inside the app.
- Bridge idea: instead of the app calling the assistant, the app itself gets an API/message mailbox, and the assistant checks it for a message or task, then replies or sends a signal/command to the app. This needs a cloud intermediary (mailbox) because the phone is not directly reachable, and only limited, signed commands — not open control. The wake-up should feel like a notification rather than periodic checking by the assistant: the closest available mechanism is a lightweight watcher (hook) that looks at the mailbox every short interval and wakes the assistant only when a new message arrives; there is no public push address the app can call the assistant on directly.
- Build the assistant bridge, plus the option to add APIs for other models (one or more) and connect other other assistants if they have a way to link, with separate chats per assistant or one group chat containing them all.

## His own programs as tools inside the dashboard
Not separately installed apps — tools inside the same app: each tool's code is separate in its own module, linked to the shell, and tapping it opens its page as if it were its own app. Shared libraries are counted once, saving space.
- Scheduled automation tool: an existing small utility (about 1–10 MB) ported in as a module. It runs by itself once every 24 hours and finishes, and it is the only automatic thing — so scheduling is once daily with WorkManager, with no always-on service.
- Expenses/money tracking: a light project he is working on, placed on the home page or in tools.

## Phases
1. Dashboard shell: the four screens, app shortcuts, "All" search, study screen. Done (v0.1.0).
   v0.2.0 added: schedule with categories + ★ priority on Home, Home edit mode and groups/filters, reorderable/hideable home sections, appearance colors, study folders via SAF with in-app PDF/image/video, PDF highlight/edit/merge tools. Everything dynamic, nothing static; all data local.
2. The bridge and chat.
3. The scheduled automation tool as the first real tool, then the rest of the tools one by one.
4. Optional launcher mode: becomes the home screen, with widgets if needed.
5. Extras: screen recording, "wow" touches.

## Prototype
An interactive prototype is ready (2026-12-23), named Dashboard Prototype: the four screens and the four tools (scheduled tool, expenses, PDF, trim/compress) as interactive pages with trial data that resets, in the same look as the conceptual image.

## v0.5.6 note undo burst fix (2026-12-24)
- Typing undo snapshot is taken when a burst starts; a burst ends only after a >4s pause since the last change. Previously the 4s window ran from the burst start, so slow continuous typing split into partial undos.

## v0.4.9 calculator fits any screen height (2026-12-23)
- Scale, not scroll: keypad rows are weighted to the height remaining after display/history; short screens shrink history lines first, then spacing/text. Scrolling is a last resort only below ~520dp. Same rule for other overflow rows: scrolling is a fallback, not the solution.

## v0.4.6-v0.4.8 open notes, first screen, overflow (2026-12-23)
- General ease-of-use hub, not a study app. First screen: two big Open file / New note buttons, Recent files/notes (one tap resumes last place), then tools; same screen on first use, no onboarding; empty screens keep one clear action.
- Notes: open page, title and free text directly on the page (no functionless empty card), optional flat blocks; drawing removed from the note editor in v0.4.8 (no pen/eraser/canvas), Undo kept for text/blocks. PDF Draw group unchanged.
- PDF: page-note button returns to the same page/place; Edit PDF / Draw groups; annotations saved in-app and beside the original when writable; fit-width/fit-page; resume last page. Multi-PDF merge verified: two 21-page PDFs merged to a 42-page PDF. v0.5.5: merge copies pages with bundled pdf-lib (hidden WebView, chunked SAF stream bridge) so text stays selectable/searchable; raster merge is a disclosed fallback only, after asking, streaming page-by-page.
- Math: stacked fractions and real matrix brackets/aligned columns; calculator compact, vertically scrollable, result visible, trimmed decimals.
- Overflow: horizontal rows scroll with fading edge, scrollbar, end padding and a clear trailing chevron affordance that hides at the end. Verified at 720x1280 (home, note toolbar, calculator) and restored to 1080x2340 @420dpi.

## v0.4.4-v0.4.5 scientific calculator + system solver + full-screen fix (2026-12-23)
- Scientific calculator stays (not removed): digits/basic ops, parentheses, percent, sign, roots, x^y/x², nth root, log/ln, sin/cos/tan + inverse via INV, factorial, 1/x, pi/e, memory, DEG/RAD toggle, recent history above the keypad, ANS. Insert-result lives in the block calculator dialog.
- Matrix + unknowns beside it: det/inverse/multiply/add stay; new system block (insertable in any note block) and tool card. Two inputs: [A|b] coefficient grid, or typed equations (2x1 + 3x2 = 7) parsed into the grid. Unknowns x1..xn renamable. Exact-fraction Gaussian elimination with row-operation steps; unique / infinite (free variables named) / no solution.
- Full-screen: viewport becomes the whole screen, immersive flags hide status/nav bars, page re-fits edge-to-edge and re-renders; tap restores chrome.
- Review fixes: duplicate parentheses row removed, history moved into the empty space above the keypad, chip rows scroll horizontally (no clipped/vertical labels), note editor bottom padding so the last solution line scrolls fully into view.

## v0.4.2 calculator + code tools, v0.4.3 free blocks (2026-12-23)

- Standalone calculator: digits, + − × ÷, %, ±, parentheses, memory (MC/MR/M+/M−), big result, live preview; matrix calculator inside it (A/B grids, exact fractions).
- Code tools from Tools, local files: HTML editor (monospace, syntax colours, live WebView preview below) and C++ editor (monospace, colours, save files, no compiler — size). Python/Java later.
- PDF search: text extraction prefetches in the background when a PDF opens, last query is saved and re-runs on open, so the first search returns immediately.
- Notes correction: the fixed question+steps template is cancelled. A note is a list of user-added blocks (question / step / note, any order, none imposed); + under the note opens a type picker; each block has a type chip on top (tap changes type), free text with no forced numbering, insert buttons (matrix / calculator / converter) on every block including the first, drag handle to reorder, delete/duplicate/copy/convert with undo. One editor for the PDF sheet and the standalone Notes tool; old notes migrate to blocks.

## v0.4.1 toolbar + dialog polish (2026-12-23)

- PDF toolbar: Notes moved up second and accent-filled, Hide is icon-only at the edge, all labels single-line.
- All dialogs use the dark Orbit dialog theme (card surface, white text), matching the schedule dialog.
- PDF search status says Searching… / No results / no-text-layer instead of dots; stream decoding is lazy (only content and ToUnicode streams inflate) so search starts faster.

## v0.4.0 solution sheet / Notes (2026-12-23)

- One editor component, two entries: inside the PDF (draggable sheet, half screen up to 85%, page visible above, stored per document+page, notes and highlights remapped on page delete/add with undo) and a standalone Notes tool (titled list, optional subject link, stored per note id).
- Surface: question blocks with editable titles, numbered steps, Enter starts a new step, +step/+question, long-press menu (delete/duplicate/copy/convert to matrix or text) with an undo bar for delete and convert.
- Matrix steps: 2x2 by default, rows/columns adjustable to 5x5, fractions and negatives accepted.
- Converter: binary/octal/decimal/hex plus 8/16-bit two's complement, pinnable as a step.
- Calculator: determinant, inverse, transpose, scalar multiply, add, subtract, multiply with exact fraction results added as a new step with an operation label; impossible operations explain why.
- No finger drawing in v1. No libraries, fully offline, local JSON storage.

## v0.4.0 file navigation + PDF search (2026-12-23)

- Viewer close: ✕ button on top and start-edge swipe return to the file list with scroll position preserved; system back closes the viewer first.
- Folder browsing: breadcrumb (Subject / Subfolder / ...) with tap-to-jump, Back to subject from any depth, system back pops exactly one level.
- In-document PDF search: lightweight built-in text extractor (objects, FlateDecode, ToUnicode CMaps, Pages-tree order, text positions); results list page numbers, tap jumps to the page with the term highlighted; scanned files with no text layer get a clear message.
- Reading chrome: toolbar Hide button and full-screen mode (top bar, toolbar and system bars hidden, page fills the screen); tap the page to bring chrome back.

## v0.4.0 language choice (2026-12-23)

- Tools > Language toggles English (default) / Arabic, persisted; switching recreates the activity.
- All fixed UI strings translated (Home, Tools, Study, All, schedule, dialogs, PDF toolbar, update prompts); user data (app/file/group/category/subject names, schedule titles) is never translated, only the two default category names.
- Arabic uses RTL layout direction, relative padding/margins, flipped back/chevron glyphs, no letter-spacing (it breaks Arabic joining), Arabic date/time formats with Western digits, and bidi-isolated embedded Latin names.

## v0.3.4 dialog language (2026-12-23)

- Dialogs and date/time pickers use the dark card language: surface, hairline border, white text.
- Schedule dialog: filled rounded title field, small Date/Time labels above the buttons, monochrome icons throughout (including PDF Images).

## v0.3.3 hero polish (2026-12-23)

- Hero card: stronger hairline, top-down gradient with a 4% lift at the top, separated from the background without gloss.
- Countdown appears once, in the orbit ring; the text line keeps date and time only. Arc dot is a filled white 4dp circle.
- Add/edit schedule dialog: title first (single line, keyboard on it), date and time as side-by-side buttons, category chips ending in "+ New", Save disabled until the title is non-empty, default time is the next quarter hour; edit mode adds a red Delete button and a priority row when the category is not starred. Schedule chips get a small info icon for the long-press hint.
- PDF visible-region render uses one uniform scale, centered, so it cannot stretch.
- Scrollable screens keep bottom padding so the last item can rise fully above the navigation bar plus 16dp.

## v0.3.2 monochrome pass (2026-12-23)

- Category colors are monochrome shades derived from the user's accent (white/silver default); the fixed colored palette is gone, so nothing is green unless the user picks it in Appearance.
- Orbit ring larger (88dp) with big number + single-word unit; dot sits on the arc. Hero category label is star-only; open-subject button is accent-filled.
- Tool icons monochrome glyphs; All-apps header no longer reserves empty space; app rows have no chevron (they launch external apps). Scrollable screens keep bottom padding beyond the nav height.

## v0.3.1 schedule polish (2026-12-23)

- Bottom navigation hidden while an overlay screen (schedule, files, viewers) is open, so no tab looks selected there.
- Schedule empty state: accent-hairline card, one line, centered accent "Add schedule" button; the add-item card only appears when items exist.
- "+ Category" chip is outline-only, lighter than real categories; the long-press hint shows on first visit only.

## v0.3.0 UI overhaul (2026-12-23)
- File cards show real thumbnails (PDF first page ~200px, image, video frame; loaded off-thread, memory + disk cache in filesDir keyed by URI + modified + size) with colored type badges and a centered type icon for office files/folders; hairline border around thumbnails.
- PDF viewer rebuilt: page fitted inside the viewer frame (width and height) and centered, cannot drift out of frame; preview rendered at 2x screen width, then only the visible region re-rendered at screen resolution after zoom/pan settles (150ms debounce, capped bitmaps, constant memory); pinch about the fingers, double-tap zoom, pan clamped, swipe to turn pages, page pill, one 56dp monochrome toolbar (Mark / Undo / New / Delete / Images / Merge / More), hint shown once. Highlights stay as in-app annotations and are burned in only on export; the original file is untouched. All PdfRenderer use is serialized under one lock (renderer is not thread-safe).
- Home/schedule look closer to the prototype: nearest-thing hero card with category-tinted gradient and hairline, category chip, tabular countdown + absolute time updating in place once a minute, and an orbit ring (Canvas, 3dp) whose arc/dot track elapsed time with number + word in the center. The starred category's nearest item always takes the card. An "Open subject files" button inside the card opens the linked study subject (link set in the schedule editor), or the schedule list when unlinked. Empty state has an accent hairline and an Add schedule button. Timeline schedule cards with date blocks, gradient surfaces, icon chips, section hierarchy, icon+label bottom nav, bottom padding clearing the nav. All tints derive from the user's chosen background/accent; default stays white/silver on true black (tokens: surface #0B0B0C, hairline #1F1F22, text #F2F2F3/#9A9AA0, radius 18/12, no shadows).
- Robustness fixes: update checker reads the installed version from PackageManager (no hand-written version constant) and downloads to a version-named file; persistable URI permission also taken for picked PDFs/images; highlights keyed by document id; onDestroy cleanup and tab restore after process death.

## Still open
- The "wow" element.
- Whether there are other small programs to include from the start.
- Group-chat context: whether each participant sees the others' messages or only the user's question.

## Updates, signing, CI
- In-app update check against GitHub Releases: on every app open, throttled to at most once per 30 minutes (no background service), plus a manual check in Tools. A newer release downloads automatically in-app with progress, then prompts to install (Android requires the user's install confirmation outside Play); a postponed download is reused, not re-downloaded. (v0.2.1) Android requires a full APK install outside Play (delta updates are Play-only); the APK is small, so the full download is a few MB. Content/config can update remotely without an APK later. The checker uses the public API with no token, so release assets must be publicly downloadable.
- One fixed release signing key for every build, including trial APKs, so updates install over previous versions. Keystore/passwords stay outside the repo; CI reads them from repository secrets and fails clearly if they are absent rather than signing with a different key.
- GitHub Actions builds on push/tag/manual: unsigned compile check, signed APK artifact, and a GitHub Release with the APK attached on version tags.

## Repo and documentation
- Code lives on GitHub in the Orbit repo, pushed as work progresses.
- README.md is the main reference: the basics, the long-term goal (launcher last), and the current dashboard work. It is updated with every change or decision.
- Every version is reviewed on the phone (APK size, battery, RAM) and adjusted step by step.

## v0.5.7 share / unified search / resume / selection-solve (2026-12-24)
- Share to Orbit: ACTION_SEND / SEND_MULTIPLE for any type; text/link/file(s) become a new note opened immediately. Shared files are copied into app storage (served by a non-exported provider) so attachments survive grant expiry; tapping an attachment opens PDF/image/video in Orbit, other files externally. Tapping a PDF in a file manager (ACTION_VIEW) still opens the reader directly.
- Unified search: notes (title/body/blocks/attachment names), linked folders recursively by file name, text inside PDFs (background scan, tap opens exact page with term marked), text files, recent files and note attachments, plus schedule/subjects/apps.
- Resume exact place: PDF page + zoom + page-centre, video position, image zoom, all per file.
- Selection Solve: numeric selection opens the calculator prefilled with the extracted expression (result shown, back returns to the PDF); equations with unknowns open the system solver.
