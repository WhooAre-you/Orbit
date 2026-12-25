# Orbit progress — 2026-12-23 afternoon (v0.4.5, code 14, 176,976 bytes)

APK: ~/workspace/your_files/orbit/Orbit-v0.4.5.apk, same fixed signing key
(SHA-256 75bd67c7...831774). Not pushed/published — parent publishes.
README/PLAN updated in English, no personal data.

## Built this cycle
- Language: Tools > Language English/Arabic persisted, full UI translation,
  RTL, verified both ways on emulator.
- File navigation: viewer X + edge swipe, breadcrumb tap-to-jump,
  Back to subject, system back one level. Verified.
- PDF search: own extractor (ToUnicode, CTM-correct coords), prefetch on
  open, saved query re-runs on first open, dark dialog, Searching status,
  56 results for "stack", tap jumps to page 2 with exact yellow mark.
  Verified (55-search-first.png, 56-search-jump.png).
- Full-screen: page grows edge-to-edge, immersive bars hidden, tap
  restores. Verified (53-fullscreen-page.png).
- Notes: flat free blocks (question/step/note labels only, any order,
  nothing collapsed/fixed), + Add block type picker, type chip tap to
  change, insert matrix/calculator/converter/system in any block,
  drag reorder, delete/duplicate/copy/convert with undo. PDF sheet
  half-screen over page verified (57-pdf-notes-sheet.png).
- Calculator: full scientific (trig+INV inverse, log/ln, roots, powers,
  factorial, 1/x, pi/e, memory, DEG/RAD, history above keypad, ANS).
  sin(30)=0.5 verified. Matrix det/inverse/transpose/scalar/add/sub/mul
  exact fractions beside it.
- System solver: block + tool card, [A|b] grid or typed equations,
  renamable x1..xn, exact-fraction elimination steps (R2 = R2 - 2R1),
  unique/infinite-free/no-solution. Verified (x1=34/3, x2=4/3, x3=-20/3).
  Sheet checked: scanned PDF, Ax=b, augmented matrix, REF/RREF covered.
- Code tools: HTML editor + live preview, C++ editor, local files,
  syntax colours, no compiler.
- Review fixes: duplicate parentheses row removed, history in empty
  space, chip rows scroll horizontally, editor bottom padding,
  single-line toolbar labels, Notes prominent second.

## Tour 1-10 (tried vs not)
1 Home: hero/groups/edit tried; layout screens seen. Not: group filter
  tap, edit add/remove. Weak: RTL title/ring, edit arrow clipped.
2 Home search: tried. Weak: back exited app once.
3 Schedule: add/edit/delete/filter tried. Not: category create/star,
  past section, pickers.
4 Study: add/link/open/nested/breadcrumb/back verified. Not:
  rename/remove, Refresh.
5 Viewers: PDF + image + X verified. Not: video, edge-swipe gesture.
6 PDF: open/toolbar/search/fullscreen/notes verified. Not:
  Mark/Undo/New/Delete/Pics/Merge taps.
7 Notes: list/editor/picker/question/matrix/system/solve verified.
  Not: converter/calculator insert, drag, delete/undo taps.
8 Tools: Appearance/layout/language/HTML verified. Not: C++ shot,
  update tap. HTML preview blank under TCG + WebView crash (guard in).
9 All: list/filter tried. Not: pin/unpin, groups.
10 Update check: not tapped (build newer than published).

## Launcher screenshot explained
Real crash at 13:35-13:36 emulator time: sandboxed WebView renderer
died (SIGTRAP under TCG), app.orbit died to launcher (logcat).
onRenderProcessGone guard added. Later app-died lines are reinstalls.

## Unverified
Real-phone speed/preview/pinch, C++ screenshot, update tap, remaining
tour taps. Long tours run overnight.

## v0.4.6 (2026-12-23)
- Notes: Samsung-style open page (title, free writing, drawing canvas,
  bottom toolbar Pen/Eraser/Undo/Add block/Matrix/Calculator/System/
  Converter), no auto block, flat blocks optional inserts. Photo notes.
- PDF: Note button opens that page's note sheet, close returns to same
  page/place; grouped Edit PDF (text/highlight/selection/solve
  selection/page ops/save annotated copy/clear) and Draw
  (pen/marker/eraser); annotations in-app + JSON beside original when
  folder grant allows (existing read-only grants may need re-adding);
  fit-width/fit-page; resume last page per file.
- Math: stacked fractions everywhere (system steps, matrix cells,
  labels, calculator history/result); real MatrixView square brackets,
  aligned columns, separator before b; copy solution; save steps as
  Solution block. Calculator: bottom inset padding (0/00 visible),
  max 6 decimals, trailing zeros trimmed (sin30 = 0.5).
- General ease: first-use Open PDF / Start note, share-to-Orbit
  (text/link -> note, image -> photo note, PDF -> reader), unified
  search, MCQ training file (text Q:/A)/Answer: or JSON).
- Verified on emulator (TCG, no /dev/kvm): calc history v0.4.5,
  notes canvas, PDF grouped bar, page-2 note -> system block -> solve
  -> save steps -> close returns page 2, resume page 2 on reopen,
  training 2/2, calculator 0/00 + sin30=0.5.
- Emulator speed: install -r 7.7s, cold launch TotalTime 7.7-10.7s at
  1080x2340@420; wm size 480x800@160 install 13.4s launch 9.5s - no
  gain, TCG CPU-bound; animation scales set 0; screencap exec-out.
  swiftshader_indirect gave black frames earlier; default GPU works.
- Not verified: share intent from another app, selection-solve text
  extraction on a real equation page, sibling annotations write with
  writable folder, photo note display, real-phone speed/RAM/pinch.

## v0.4.7 (2026-12-23)
- Overflow: shared hScroll (fading edge, visible scrollbar, end padding)
  for note toolbar, PDF page-note toolbar (same editor), insert rows,
  groups/categories/breadcrumbs/tool rows; chips single-line.
- Calculator compacted (36sp result, 3 history lines, tighter keys,
  Matrix/System as scrollable chip row), vertically scrollable,
  starts at top with result visible; bottom padding 32dp.
- First screen exact: top two big Open file / New note buttons,
  Recent 3-5 files+notes (recent_files tracked in openPdf, resume
  page shown, one tap reopens at last page; notes reopen), then
  Calculator/Matrix/System/Converter/Schedule chip row, then search
  and existing sections. No welcome/onboarding; first use same.
- Empty screens: Recent empty -> Open file button; search no-results
  -> Home button; notes/schedule/study empties already have their
  New/Add button; file folders keep back/breadcrumb.

## v0.4.8
- Removed drawing from notes (no canvas/pen/eraser in note or PDF page-note); writing, blocks and tools remain. PDF Draw group unchanged.

## Checkpoint 2026-12-23 evening
- v0.4.7 built (205,648 B, code 16) and emulator-verified: Home Open file/New note + Recent + tools, calculator result/history/System fully visible, note toolbar scrolls to Converter, PDF page-note toolbar scrolls to Converter.
- Untried tests done on v0.4.7: group create+filter, video frame+controls, highlight (Mark), New blank page (21->22 pp), Delete page (21->20 pp), Pics images-to-PDF (1 p), converter 25=11001, drawing undo, C++ new file main.cpp, update-check tap (offline emulator, no toast captured).
- v0.4.8 code: note drawing canvas/pen/eraser removed, Undo kept for text/blocks (snapshot stack), PDF Draw unchanged. Not yet built/screenshotted.
- Remaining: merge multi-page verify, low-resolution screenshots, build/install/screenshot v0.4.8 note without draw + block undo.

## v0.4.8 finished (2026-12-23 evening)
- Merge verified: merged.pdf stable at 7,454,593 bytes; pdfinfo Pages: 42 (two 21-page PDFs), A4.
- Horizontal rows: clear trailing chevron pill affordance (hides at end) in addition to fading edge/scrollbar/end padding.
- Note page: no drawing canvas/pen/eraser, no functionless empty card; title + free text directly on page, optional blocks, Undo for text/blocks. PDF Draw unchanged.
- Built Orbit-v0.4.8.apk (205,648 bytes, code 17, same signing cert), installed on emulator.
- Low-res 720x1280 @280dpi screenshots: 116-home-lowres, 117-note-lowres (toolbar + chevron, no draw), 118-note-block, 119-note-block-undo (block removed by Undo), 120-calc-lowres (result/history visible, keypad scrolls).
- Display restored to 1080x2340 @420dpi. Not published (parent publishes).
- Note: first launch after install ANR'd under TCG and was killed; relaunch worked normally.

## v0.5.0 (2026-12-23 evening)
- Calculator: buttons never below ~44dp (50dp rows incl. margins);
  space from history first (3/2/1/0 lines by height), then spacing/
  text (empty mem/expr rows gone, Matrix/System row hidden <760dp);
  scroll only below ~700dp, starting at top. Verified full keypad
  incl. 0/00 at 1080x2340@420 (125) and 720x1280@280 (129).
- Home: big Open file / New note above search; Study renamed Files
  (nav + title), Study files renamed My files; empty Recent /
  Nearest / Groups / Apps sections hidden. TEST group exists in
  emulator data, so Groups section correctly shows there.
- Video: old test.mp4 is itself solid white (verified frame
  255,255,255) - white rectangle was correct rendering. New color
  testsrc video: thumbnail color, logcat goldfish h264 decoder
  rendered to EOS, but VideoView surface is black in screencap on
  this emulator (130/131); controls not captured. Not WebView.
  Needs real-phone check for visible playback/controls.
- Tour actual-use screenshots (v0.4.7, features unchanged):
  group 88, Mark/highlight 98, New page 99-101, Delete 102-103,
  Pics 104-108, Merge 109-115 (42pp verified), undo 77 + 119,
  update check 84-85 (offline emulator, no result toast).
- Built Orbit-v0.5.0.apk 205,648 B code 19 same signing cert.
  Not published (parent publishes). Display restored 1080x2340@420.

## Checkpoint 2026-12-23 evening (fresh actual use, v0.5.0)
- Calculator: fixed, not stubborn. Normal 125, low-res 720x1280 shot 129 full keypad incl 0/00, buttons ~44dp min, history closed first.
- Group: tapped Test group fresh; shot 133 Test selected, Daily Apps section hidden (empty group) — filter + hide-empty both shown.
- Undo: new note, Add block > Step (134), Undo removed block (135).
- Merge: Merge PDFs > picker (136), 2 selected questions+questions2 (137), save merged.pdf (138), back to Tools (139). Earlier merged.pdf verified 42 pages.
- Update: Check for updates tapped on v0.5.0 (140/141); no dialog/toast captured in screencap (toast killed in logcat, network validated, installed 0.5.0 newer than published 0.4.8 so up-to-date path). End-to-end download still needs real phone / published newer release.
- Noted: Tools > Coming later still shows Expenses placeholder and duplicate My files card ("Cloud drive and course materials") — removal not yet decided/done.
- Merge honesty: fresh save flow completed in UI, but merged.pdf timestamp/size on emulator still showed the earlier verified file at check time (same inputs/size expected; write may still have been running under TCG). 42-page verification is from the earlier merge.

## v0.5.1 Home + video controls (2026-12-23 evening)
- Home: search directly under Open file / New note. Recent deduped by decoded name, URL-decoded (%20 gone), untitled empty notes removed. Shot 142: Recent = questions.pdf, Linear Algebra (once), Note 1; Nearest card fully above bottom nav.
- Video: own always-visible controls (play/pause, seek bar, time). Restart-from-beginning after completion fixed. Proof shots 146 (0:17/1:00, pause icon = playing) and 147 (0:43/1:00, progress moved). Picture surface still black in emulator screencap: codec decodes and position advances, but emulator capture cannot show the frame; visible picture still needs real-phone check. Not WebView.
- Fresh merge did write merged (1).pdf (seen in folder listing), correcting earlier timestamp doubt.
- Group/merge/undo/update fresh actual-use shots from checkpoint: 133, 137-139, 134-135, 140.
- Built Orbit-v0.5.1.apk 209,744 B code 20 same signing cert. Not published.

## v0.5.2 video error + proofs (2026-12-23 evening)
- Video: poster from first frame; on codec/container error or prepared-but-never-plays watchdog, explicit message + Open in external player, stage hidden (no blank rectangle). Broken-file proof shot 148. Color video playing proof 146/147 (progress/time, picture black in emulator screencap only).
- Merge proof: merged (1).pdf opened in Orbit 1/42 (150), last page 42/42 (152).
- Undo proof: write HelloUndo (155), Undo removed last typing burst (156, Hello remains); typing-undo snapshot added (was blocks-only), burst gap 4s. Add Step block (157), delete block (158), Undo restored block (159).
- Update proof: v0.5.0 Check for updates tapped (160/161), no toast captured. Latest published is now v0.5.1, so v0.4.8 check should find v0.5.1.
- Built Orbit-v0.5.2.apk 209,744 B code 21 same signing cert. Not published by builder.
- Update v0.4.8 -> newer: UNVERIFIED (skipped per parent 2026-12-23 22:23 EET). Emulator system_server crash-looped after downgrade install; latest published release is v0.5.1 (checked releases/latest redirect), so a v0.4.8 check should find v0.5.1, but download/install prompt was not captured. Needs real-phone OTA verification.

## v0.5.3/v0.5.4 update inline + merge disclosure (2026-12-23 night)
- Update check result now written inline in Tools row subtitle (Orbit x · Up to date / vX available / Update check failed), persisted in prefs, survives leaving screen; toast kept too. Checking… shown while running.
- Merge: no PDF/JS library bundled (native Kotlin, zero deps), so merge is raster. Disclosure on Merge card subtitle + confirm dialog before picking (both entry points), Arabic strings added. Originals unchanged.
- Merge memory: refactored to page-by-page streaming - one source renderer open at a time, one 2x page bitmap alive at a time recycled per page (~8 MB A4), PdfDocument compressed store grows with output. 42-page merge previously verified.
- Smallest text-preserving options checked 2026-12-23: pdf-lib JS min 525,099 B raw (~180 KB compressed in APK, needs WebView/JS bridge + file bytes in memory); PdfBox-Android 2.0.27.0 AAR 3,254,019 B plus BouncyCastle deps (multi-MB, R8 would shrink). Neither added - decision pending.
- Built Orbit-v0.5.4.apk 213,840 B code 23 same signing cert. Emulator system_server crash-looping after downgrade+wipe, install/screenshots pending emulator recovery.

## v0.5.5 pdf-lib merge (2026-12-23 night)
- pdf-lib 1.17.1 min asset bundled (525,099 B raw, APK 213,840 -> 422,875 B,
  code 24, same signing cert). Merge runs in hidden WebView, chunked
  base64 bridge over SAF streams (one input open at a time, output
  written in chunks; pdf-lib holds parsed docs in WebView memory).
  Pages copied, text/links/vectors preserved, result searchable.
- Raster merge only as disclosed fallback: if pdf-lib errors/times out,
  dialog explains and asks before merging as images; raster path
  streams page-by-page. Merge card/dialog now say text stays searchable.
- Offline proof: same pdf-lib merge in Node on two 21-page files ->
  42 pages, pdftotext finds "stack" 112 times in merged output.
- Code pushed: commit e5df022. Not published (parent publishes).
- Emulator: system_server crash-looping under host memory pressure
  (available ~150 MB), install/screenshots pending emulator recovery.

## Emulator clean AVD + merged sample (2026-12-24)
- test-artifacts/merged-sample.pdf uploaded for verification (commit 3af0d2e;
  ASCIIHex-wrapped streams because connector is UTF-8 only; 42 pages,
  pdftotext "stack" x112), verified by reviewer, then deleted
  (commit 1ecfeb2). Local copy removed too.
- Emulator: new clean AVD `orbit-clean` (720x1280@280, 1536MB, TCG
  -accel off, -wipe-data, cold boot) BOOTED: sys.boot_completed=1,
  package service found, v0.5.5 installed in ~11s and launched
  (175-clean-home-v055.png). Old `orbit` AVD crash-loop was the AVD,
  not irreparable hardware. System UI/process ANR dialogs appeared
  under TCG; Wait cleared them.
- Update row proof on v0.5.5: 179-update-row-v055.png shows
  "Orbit 0.5.5 · Update check failed" written inline in the row
  (emulator network fails; result persistence proven, up-to-date not).
- Fresh note undo attempt on clean AVD did not remove typed text
  (181/183); earlier undo proofs 168-172 (v0.5.4) and group filter
  167 stand. Fresh undo/group on v0.5.5 unverified.

## v0.5.6 undo investigation (2026-12-24)
- Fresh failure was writing, not block: exact tap on v0.5.5 removed only
  last char (HelloUnd -> HelloUn, 184), second Undo cleared rest (185).
  Earlier taps missed while keyboard shifted toolbar. Block add Undo
  (188->189) and block delete Undo restore (192->193) both work.
- Root cause: typing burst window ran 4s from burst start, splitting slow
  continuous typing into partial undos. Fixed: burst ends only after >4s
  pause since last change. v0.5.6 code 25, 422,875 B, same signing cert.
- Verified v0.5.6: continuous text (200) cleared by one Undo (201);
  chunks separated by >4s adb pauses remain separate bursts (196-198).
- Update row verified inline: "Orbit 0.5.6 · Update check failed" (205).
  Network call unverified: emulator DNS fails / host unreachable via NAT
  (host egress is proxied, emulator has no proxy); one wifi/data re-enable
  tried, still unknown host api.github.com.
- Group filter fresh: created Test group with Calendar from All; All
  filtered to Calendar only (214), Home Test selected showing Calendar
  only (216).

## v0.5.7-v0.5.11 share/search/resume/solve (2026-12-24)
- Share: SEND/SEND_MULTIPLE any type -> new note opened immediately;
  text/link title+body (221), PDF file attachment card with clean
  name (224). Shared files copied to app storage, served by
  non-exported SharedFileProvider; attachment opens in Orbit/external.
- Unified search: notes + files together (237); PDF text hit
  "zebraorbit" Page 2 (227), tap opens page 2/2 with term marked
  (228). Home search opens results on keyboard Search action only
  (first-keystroke opening fixed in v0.5.10).
- Resume: reopening from Recent returned to page 2/2 (230).
  Zoom/centre, video position, image zoom persisted in code;
  zoom-resume not visually verified (emulator double-tap timing).
- Selection solve: selected "Total: 12 * 8 = ?" (232/233), Solve
  opened calculator prefilled 12*8 = 96 (236).
- v0.5.11 code 30, 435,163 B, same signing cert. Emulator needed
  wipe + swiftshader + verifier disabled to boot/install under TCG.

## v0.5.12 PDF top bar + search names (2026-12-24)
- Top bar: back, title, page, search, ⋯ menu (prev/next, fit width/page, full screen, close). Screenshot 242.
- Search: Shared file placeholder replaced by real name from URI; duplicate hits removed. Screenshot 247 (orbit-test.pdf, Shared_file).
- v0.5.12 code 31, 435,163 B, same signing cert.

## v0.5.13 search icon + shared name (2026-12-24)
- PDF top-bar search is a drawn magnifier vector (ic_search), not the ⌕ glyph.
- Sanitized placeholder Shared_file/shared-file now displays as "Shared file"; real names preserved, copy prefix stripped.
- v0.5.13 code 32, 435,235 B, same signing cert.

## v0.5.14 copy selection (2026-12-24)
- After a selection drag, Copy/Solve bar appears in reader; Copy extracts text (line breaks kept) to clipboard, toast Copied; also Edit PDF > Copy selection. Solve reuses same extraction.
- v0.5.14 code 33, 435,235 B, same signing cert.

## v0.5.15-v0.5.17 chip/go-to-page/zoom-with-tool (2026-12-24)
- v0.5.15 code 34, 435,235 B: chip padding/margins tightened so
  Calculator fits whole in note toolbar; fading edge narrowed;
  chevron gutter reserved so chevron never sits over a chip word.
  Note toolbar screenshot 255 (Calculator whole). Revised gutter
  on home tools row not yet screenshot-proved.
- v0.5.16 code 35, 439,331 B: go to page - tap page label or
  ⋯ > Go to page, numeric input prefilled with current page,
  out-of-range clamps to first/last, single-page toast.
  Proof on 40-page dummy still owed (emulator crash-loop).
- v0.5.17 code 36, 439,331 B: pinch zoom + two-finger pan while
  a PDF tool is active; scaler always receives events, second
  finger cancels in-progress stroke, one finger draws/selects,
  selection mapping accounts for zoom/pan. Proof owed.
- Solve recapture on current version (Total 12*8, Solve = 96,
  new top bar visible) still owed: emulator system_server
  crash-loop under host memory pressure blocked it repeatedly.
- All same signing cert. Test files dummy generated text only.

- v0.5.18: word-level selection handles on PDF text runs; dragging either handle expands/shrinks by whole words and Copy/Solve text updates live (label under reader). Dummy-text proof: screenshot 259 (zoomed, Total line selected, both handles, 1/40).

## v0.5.19 continuous scrolling (2026-12-24)
- Pages flow vertically: neighbour pages rendered at screen width
  and drawn above/below with a gap; vertical drag and fling cross
  page boundaries with residual offset (no jump), page label and
  resume follow. Horizontal swipe paging off in this mode;
  ⋯ > Continuous scroll toggles back to page-by-page swipe.
  Activating a tool snaps to the current page; zoom folds the
  scroll offset into pan. Annotations/texts/search mark draw on
  neighbour pages too.
- Handles proof: 259 (zoomed, Total line, both handles, 1/40),
  260 after dragging handles (selection expanded to the line
  above plus Total line, label updated).

## v0.5.20 backup export/import (2026-12-24)
- Tools > Backup: Export backup writes one zip via SAF create-document:
  orbit-backup.json (format/version/exportedAt/appVersion + every
  preference typed s/i/l/b/f/ss: notes, highlights, resume places,
  schedule, groups, appearance, language) + files/ (shared attachments,
  code files; thumbs cache excluded). Suggested name
  orbit-backup-YYYYMMDD-HHMM.zip.
- Import backup picks a zip, confirms replacement, copies to cache and
  validates format + every file path (zip-slip) before touching current
  data, then replaces files (thumbs kept) and all preferences (commit).
  External SAF folder grants cannot travel; entries restore, folder may
  need re-picking once on a new device.
- Arabic strings added. v0.5.20 code 39, 451,619 B, same signing cert.

## v0.5.21 missing external files / relink (2026-12-24)
- Export lists external recent PDFs in externalFiles, never copies them.
- Import marks unreadable ones backup_missing; Recent shows
  "not in backup" and Tools > Backup lists each with Choose file.
- Relink remaps hl/txt/resume/place/imgzoom/vidpos/pdfnotes keys and
  recent/notes URI references to the picked file, then opens it.
- Proof (emulator, dummy data only): exported zip (orbit-backup.json +
  files/shared/...; external dummy PDF listed, not copied), pulled and
  inspected it, pm clear + reinstall same APK, imported. Recent showed
  notes returned and "dummy-orbit.pdf · Page 37 · not in backup"
  (264). Relink dialog (265) -> Choose file -> opened at 37/40 (266),
  highlight on page 1 restored (267), note body restored (268).

## v0.5.22 interactive MCQ training (2026-12-24)
- Tools > Training opens a question file (text/JSON, or PDF best-effort
  from its text layer; also PDF reader overflow > Training, and VIEW
  intent for text/JSON). Format: Q: / A)-D) / /* B / E: explanation
  (Answer:/Explanation: and JSON also accepted).
- One question per screen, Correct/Wrong feedback with green/red,
  explanation hidden behind Explain, duplicates removed, final score.
- "This answer is correct" flags a question (persisted by question
  hash); flagged questions are excluded from the score denominator.

## v0.5.23 MCQ marker forms + read count (2026-12-24)
- Answer marker accepted as `* B`, `Answer: B`, and legacy `/* B`
  (also inline in PDF text lines); explanation `E:`/`Explain:`/
  `Explanation:` hidden behind Explain as before.
- Parser counts Q: blocks; unreadable blocks (missing options or
  answer) show "Read X of Y questions" (Arabic: قريت X من Y سؤال)
  on the training screen, and Read 0 of Y as a toast if none parse.
  Valid duplicates removed on purpose do not count as unread.
- Converted question files rewritten from `/* X` to `* X`.
- v0.5.23 code 42, 459,811 B, same signing cert.

## v0.5.24 reader night mode (2026-12-24)
- ⋯ > Night mode toggles page inversion at draw time only
  (ColorMatrixColorFilter on the bitmap paint; neighbours and the
  zoom region use the same paint, so continuous + zoom just work).
  File/bitmaps untouched, toggle instant.
- Stored per file (night_<file key>, remapped on backup relink),
  restored when the same file reopens.
- Annotations draw after the bitmap in their own colours:
  highlight/search/selection yellow stronger at night, selection
  edge/handles and pen strokes switch to white, added text brighter.

## v0.5.25 page thumbnails (2026-12-24)
- Reader bottom bar: Pages (grid) button opens a sheet over the
  page, 3 columns of thumbnails with the page number under each,
  current page framed in accent, tap closes the sheet and jumps
  straight to that page; sheet scrolls to the current row on open.
- Lazy: only cells within the visible viewport (plus half a screen
  buffer) render, on a single background thread under pdfLock;
  small LRU cache (30 small bitmaps), evicted cells cleared before
  recycle; generation token cancels pending renders on close and
  cached bitmaps are recycled.
- Night mode choice: thumbnails inverted with the same ColorMatrix
  as the page, so the sheet matches the reader on dark.
- Proof (emulator, generated dummy 10-page PDF only): sheet open
  1/10 with page 1 framed (283), tap page 7 -> reader at 7/10
  with Dummy page 7 on top (284).
- v0.5.25 code 44, 463,907 B, same signing cert.

## v0.5.26 thumbnail close fix (2026-12-24)
- closeSheet clears every thumbnail ImageView
  (setImageDrawable(null)) before recycling cached bitmaps.
- Bottom bar checked in screenshot 284 (283 sheet covers it):
  Note / Edit PDF / Draw / Pages / arrow all whole, not crowded
  or clipped; spacing unchanged.

## v0.5.27 page rotation (2026-12-24)
- ⋯ > Rotate 90° cycles 0/90/180/270, stored per file
  (rot_<file key>, remapped on backup relink), restored on reopen.
- Draw-time canvas rotation around the page centre: bitmap,
  search mark, highlights, drawings, word selection and added
  text all draw in unrotated normalized page space inside the
  rotated canvas, so they rotate with the page in place. Touch
  mapping inverse-rotates, so strokes/selection made while
  rotated store in the same unrotated space; selection handles
  map forward for hit-testing; resume centre converts too.
- Display width/height swap at 90/270: fit-width/fit-page,
  continuous neighbours and thumbnails (rendered with a
  rotation matrix, still lazy) follow the rotated shape.
  Night mode unchanged (same paint filter). Zoom-region
  re-render is skipped while rotated; the 2x full-page bitmap
  carries zoom. Rotating resets zoom/pan/scroll to fit.
- Night thumbnails proof first (v0.5.26, dummy 10-page PDF):
  sheet open at night, thumbnails inverted black with white
  text like the page, page 7 framed (285). Choice: inverted.

## v0.5.28 MCQ parser expansion + load diagnostics (2026-12-24)
- Questions: Q:/Question:/Arabic marker, Q1./Q1)/Q 1./Q1:, numbered
  1./1)/1- and glued 1.What. Numbered safety: sequential numbering
  (restart at 1 allowed after a complete question) and at least two
  choice lines before the next numbered/Q line.
- Choices A-E any case in order: A) (A) A. A: a) (a) a.
- Keys: *B, * B, /* B, Answer:a, Ans-a, Ans:a, Correct:a,
  (a) alone, Answer: <exact choice text>. Explanation E:/Explain:/
  Explanation: unchanged. JSON unchanged.
- Real converted files unchanged: 157 / 172 / 133 parsed.
- loadMcq failure is a dialog, not toasts: file type, PDF text-layer
  chars (<20 = images, no text), markers seen, questions parsed,
  first unparseable line (120 chars), reason, Copy details + OK.
- Dummy proof: numbered+old file opens 1/3 (287); wrong-layout text
  dialog (288); image-only PDF dialog (289).

## v0.5.29 MCQ no-key mode + compilation layout (2026-12-24)
- Questions with choices but no answer key open a normal session:
  tap marks the choice (changeable), Next continues, no
  correct/wrong and no score; banner "الملف مفيهوش مفتاح إجابات".
  A file with questions is never rejected for a missing key.
- Compilation layout: numbered-dash question + source tag
  (Final/Mid/Summer/Practical Exam + year, Book/Sheet/Quiz,
  Data Structures Final) stripped, also tag alone on next line.
  Choices may start ○/•/◦, two or four on one line, any letter
  order (A,C,B,D from columns) sorted to A,B,C,D for display.
- Preamble before the first numbered question and section
  headings (Multiple Choice / True-False / Essay, Choose...,
  Exercises — book..., Question (n):...) are excluded.
  Numbered question with no choices = essay: skipped, counted,
  reported in session ("N questions with choices, M essay skipped").
- End screen always (Finish early too): answered count; with a key,
  score + wrong list (source number, yours, correct). No-key export:
  share-sheet txt "Orbit answers - <source> - <yyyy-MM-dd HHmm>.txt",
  header source/date/solved/no-key line, then per question in source
  order: number + stem (100 chars max, ellipsis), answer letter+text
  or "— (not answered)". Parser keeps source question numbers
  (Q: files get sequential numbers).

## v0.5.30 no-key condition fix (2026-12-25)
- noKey is now questions.none { answer >= 0 }, so a mixed file
  (some keyed, some not) scores normally with no banner.
- The export header no-key line is written only if (noKey).

## v0.5.31 no-key banner visibility (2026-12-25)
- The no-key banner is now a warning chip: thin accent border,
  tinted card background, bold main-colour text with ⚠, instead of
  dim hint text that was hard to read on black.
- Count check: the current Data Structure compilation on disk is
  the updated 194-question file (101 MCQ + 45 True/False + 48
  essay, 23 pages), so 146 with choices + 48 essay is correct for
  that file, not a wrapped-line miscount. The older 181-question
  copy (92 + 41 + 48) gives 133 + 48.

## v0.5.32 export section headings + essay note (2026-12-25)
- The MCQ parser keeps the section heading it saw (Multiple Choice
  Questions / True / False) on each question. Answers export prints
  that heading before the first question of each section, so when
  source numbering restarts at 1 per section the repeated numbers
  stay unambiguous when compared line by line with a key.
- Export ends with "Essay questions: N, not part of this export",
  so a choices-only export does not look incomplete.

## v0.5.33 MCQ session persistence (2026-12-25)
- Training progress (current question, answers, flagged, finished)
  is saved per file content in preferences on every change.
- Reopening the same file offers Continue / Start over with the
  saved question and answered count; Tools shows a Continue
  training card for the last unfinished file, reopening it
  directly (persistable read grant taken when the file is picked).
- Previous/Next navigation revisits answered questions and answers can be changed; picked MCQ files are copied into an in-app MCQ library listed in Tools, each file keeping separate progress.

## v0.5.34 unified Library (2026-12-25)
- One library list (Home card with count + Tools) replacing the
  MCQ library section: the existing mcq_library array expanded in
  place, no second array - each item gains kind drill/pdf,
  lastOpened, progress {solved,total}. Drill files stay copied in
  filesDir/mcq; PDFs not copied, URI + persistable grant only.
  Old name+path items still read; already-opened PDFs fold in.
- Row: name, type, relative last opened (today/yesterday/N days),
  solved progress x of y. Row tap opens (PDF at last page/rotation/
  night/highlights); Solve chip opens Training on the same file.
- Progress mcq_progress_<key>: last question, updated time, per
  answered question index + short hash of question text + choice;
  written every tap. Hash mismatch drops only that answer.
  v0.5.33 content-keyed sessions migrate on first open.
- Continue x/y / Start over sheet on open; Start over clears only
  that file. Training takes persistable read permission.

## v0.5.35 Library Open button + Start over cleanup (2026-12-25)
- Every Library row shows a visible Open chip beside Solve (same
  action as the row tap: PDF at last place, drill into Training).
- Start over also deletes the legacy v0.5.33 mcq_session_<hash>
  for that file, so the Continue sheet cannot come back from the
  old session before a question is answered.
- Start over clears that file's flagged questions: the in-session
  set and their keys in the mcq_flagged preference set.
