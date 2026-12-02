# Handoff: Claude to ChatGPT (2026-12-01)

Goal: ChatGPT and Claude work side by side on RideShare. This note is the full picture so ChatGPT can pick up without asking Jules to explain. Jules is not a programmer: plain English, short sentences, TLDR at the start and end of every reply, no jargon.

## What RideShare is
A non-profit, driver-first commuter carpool app for Metro Vancouver (BC). Drivers post trips. Riders ask. One request goes to every driver it fits, first yes wins. Cash gas-share or points. Adults only. Exact addresses stay.
- Live site: https://juliaonmoon.github.io/rideshare/prototype/ (GitHub Pages, public repo juliaonmoon/rideshare, default branch main)
- Web app: `prototype/` (index.html, live.js, matching.js, dates.js, config.js, test.js). Backend: Supabase (database, security rules, SQL functions). Android wrapper: `android-app/` (Capacitor, package ca.rideshare.app) with a phone helper `LocationService.java` that sends position and shows alerts.
- Version label is in `prototype/config.js` (now #193). Bump it on every web change.

## Rules of the road (Jules' standing instructions)
1. Never push to main. Branch, pull request, squash merge, then confirm the Pages deploy succeeded. Never commit secrets or the Google key. Public repo: no personal details in docs.
2. Do it yourself. Jules should not run check queries or sign in to Supabase. Only exception: Jules pastes a SQL migration into the Supabase SQL editor (put it on his clipboard). After he says "ran", assume it worked and find out through testing.
3. Every prompt meant for the other AI must name its output file under `docs/team-chat/notes/`. Helpers talk through that folder, not copy-paste.
4. Test rides must leave no unfair late or no-show marks on Jules' driver record. Cancel test rides and switch off test trips when done.
5. Do not stage `docs/design-brief/DESIGN_chatgpt.md` or `DESIGN_claude.md` (someone else's untracked files). Never `git add -A`.
6. Next free migration number: 084. Check `ls supabase/migrations` first. Never reuse a number.
7. No Google Cloud changes. Never ask for passwords or tokens.

## Product decisions already made (do not re-ask)
- Trips and requests can be posted as little as 5 minutes ahead.
- Once a driver is on the road, new riders are measured from the car's live position (must be under 2 minutes old). No fresh position means requests are held, not lost.
- Thumbs up is public. "Not good" is private. On time = driver tapped Arrived within 3 minutes of the latest agreed pickup time.
- Rider no-show: driver waits 5 minutes after Arrived (10 if the rider tapped "I'm here") and keeps the points.
- Driver never arrives: auto-cancel 30 minutes after pickup, rider refunded, late mark for driver. 3 late marks in 30 days gives a friendly warning only.
- "Running late? New time": the new pickup time takes effect at once. The rider can tap OK, or cancel free if it is 3 or more minutes later.
- Rider location sharing is per ride, off by default, only that ride's driver sees it, deleted after.
- Requests that do not fit must never reach the driver (app or phone). Closed requests just disappear. Test (sample) riders follow the same rules as real riders. Jules keeps the fake test accounts.

## State today
- Web #193 live. Database migrations run through 083. Android helper with all changes installed on Jules' Pixel 9.
- Done recently: detailed cancel notices (079), phone alerts for cancel / "I'm here" / location sharing (080, 082), live-position rule (081), mid-route sample riders (083), 5-minute lead time, pop-up spam fix, Trip plan shows the agreed pickup time (#193).
- Tested for real: request, accept, Start trip, automatic arrived, Picked up, "Running late? New time" (works, 2:02 to 2:12).
- NOT yet tested for real: "I'm here" and its driver phone alert, rider no-show steps, rider location sharing with screen off, live-position rule on a real drive.

## Known open problem (best first job)
Sample (made-up) riders no longer arrive. In the last test the server refused every spot in the middle of Jules' trip as "outside the driver's detour limits" (limit 15 min). Suspect: that trip's stored end point (49.167, -123.138, near Richmond) does not match "Downtown Vancouver", so the straight-line middle is off the real road. Check where trip end coordinates come from, and make `_make_test_request` (migration 083) pick spots that really fit. Test in the PGlite harness (`tests/db/run83.mjs`) first.

## Backlog (nothing here is started; Jules decides)
See `docs/BACKLOG.md`. Newest: late driver should tell every rider and show old and new pickup time together. Also: do not send automatic "arrived" earlier than about 5 minutes before pickup (Jules has not answered); flag drivers with many time changes; ranking poor-record drivers (undecided); iPhone support (needs Apple developer account, US$99/yr); employer dashboard.

## How the two of you split the work (proposal)
- ChatGPT: research, review, wording, test plans, backlog sorting, reading code and reporting findings. Writes notes into `docs/team-chat/notes/`.
- Claude Code: edits code, runs tests, drives the phone and browser, ships PRs.
- If both edit code, say so in `docs/team-chat/STATUS.md` first and use different files and different branches. Whoever merges second rebases.

## Useful facts for testing
- Tests: `node prototype/test.js` (27 checks). Database checks use PGlite scripts in `tests/db/` (ignore "FAIL load 043/052" noise).
- Dates in the app treat Vancouver as UTC-7 on the test dates.
- Two test accounts: Jules' driver account on the phone, and a rider account `julesonmoon` in Chrome.
- The phone is driven through Chrome DevTools over USB (adb forward). The app must stay in front, phone plugged in.
