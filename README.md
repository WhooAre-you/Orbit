# Orbit

A personal Android app that brings daily apps and custom tools together in one place, instead of everything being scattered around. The long-term goal is for it to become the phone's launcher, but the current work is the dashboard itself, step by step, with every version tested on the phone before building on top of it.

> This file is the project's main reference and is updated with every change or new decision. The detailed plan is in [PLAN.md](PLAN.md).

## Basics

- **Platform:** Android, native Kotlin (not Rust/Tauri — the WebView costs RAM, and real launcher features need Kotlin anyway).
- **Target device:** a mid-range Android phone with limited free storage — lightness is a hard requirement, not a luxury.
- **Size target:** first version under 10 MB, aiming for 3–6 MB. No bundled FFmpeg (tens of MB); trim/compress uses Android's built-in media APIs.
- **Performance target:** no background service, no periodic updates, app icons loaded only as shown and cached small, heavy tools loaded on demand and closed after use. Idle battery use close to zero.
- **Look:** true black (AMOLED screen, pixels off, saves battery) with purple, short smooth animations.

## Screens

- **Home:** search on top, a "nearest thing" card, daily apps, my tools.
- **Tools:** the built-in tools, each as its own page.
- **Study:** study items in order, each opening its files.
- **All:** every app on the phone with live search — the part that could later become the launcher's base.

App shortcuts open the app itself normally, without jumping into a specific page or chat.

## Built-in tools

Custom small programs live as tools inside Orbit instead of separately installed apps, to save space. Each tool is a separate module with its own code and data, registered in a tools list; adding a tool means writing its page and registering it, and removing one does not break the rest.

- **Scheduled automation tool** — the first tool: a small existing utility ported in as a module, running once a day with WorkManager. Its page shows the last run and its result, a "run now" button, and a notification if its sign-in expires instead of failing silently.
- **Expenses** — light money/expense tracking, with a home card showing today's/month's spending.
- **PDF tools** — merge, split, compress, images to PDF, PDF to images. Not a viewer; viewing stays with File Viewer.
- **Trim & compress** — trim and compress video and audio to save space, using Android's built-in APIs.
- **My files** — cloud drive and course materials in one place.
- **Screen recording / screenshot** — a later phase (annoying permissions).

## Chat and the bridge

- **Assistant bridge:** Orbit itself gets a cloud message mailbox, and the assistant checks it through a lightweight watcher that wakes it when a new message arrives, so it can reply or send a defined signal/command to the app (add an expense, update the nearest-thing card, run a scheduled tool). Linking is by code, not by signing in with the assistant's account, and the password never enters the app. Commands are a limited, signed list — not open control of the phone.
- **Other models:** the option to add an API key for one or more models (such as Gemini), stored encrypted on the phone.
- **Other assistants:** connecting other assistants, if they have an API or a way to link.
- **Chats:** a separate chat per participant, or one group chat containing them all, with @mentions or "everyone replies".

## Build order

1. Dashboard shell: the four screens, app shortcuts, "All" search, study screen. Tested on the phone.
2. The bridge and chat.
3. The scheduled automation tool first, then the rest of the tools one by one.
4. Launcher mode (optional, if it ends up opened daily) — last of all.

## Working rules

- Every update or new decision is recorded here and in PLAN.md, and code is pushed to GitHub as work progresses.
- Every version is tested on the real phone, and APK size and usage are reviewed before continuing on top of it.
- No keys, passwords, or personal data in the code or the repo, ever — the repo may be shown to other AI tools or used in a portfolio.
