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
