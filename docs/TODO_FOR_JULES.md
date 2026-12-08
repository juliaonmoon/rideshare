# Things only Jules can do (running list)

Kept up to date by Claude. Newest status is at the top of each section. Nothing in this file is a secret: never paste passwords, tokens or keys into it.

## 1. Run these SQL files (Supabase SQL editor)

Open https://supabase.com/dashboard/project/iivhfapvkseeomxtsrxf/sql/new, paste the file, click Run. Each file is safe to run twice. Run them in number order.

| File | What it turns on | Status |
|---|---|---|
| `supabase/migrations/020_detour_limits.sql` | Detour limits in minutes and km | Done |
| `supabase/migrations/021_profile_cards_reports.sql` | Photos, car details, Report a problem | Done |
| `supabase/migrations/022_no_show_needs_arrival.sql` | Marking a missed pickup only after arrival (replaced by 033) | Done |
| `supabase/migrations/023_meet_spot_auto_end_rider_alerts.sql` | Meeting spot, trip ends on arrival, rider phone alerts | Please confirm you ran it. Claude cannot see the database from here. If the Set meeting spot button is missing on an accepted ride, it was not run. |
| `supabase/migrations/024_messages_ratings_admin.sql` | Messages, ratings, admin reports screen, blocking | Done (Jules ran it on 2026-10-30) |
| `supabase/migrations/025_booking_integrity.sql` | Safer payouts, safe accepting, whole-trip cancel with refunds, locked bookings, report function (the fixed 5-minute wait was removed in 033) | **To run** |
| `supabase/migrations/026_driver_route_token.sql` | Lets the phone rebuild the Google Maps route after you accept a rider while driving | **To run** |
| `supabase/migrations/027_server_quotes.sql` | The server works out each rider's extra minutes and price (live traffic when switched on, saved drive times otherwise); riders together never pay more than the trip costs | Done (ran 2026-10-31) |
| `supabase/migrations/028_fix_live_route.sql` | Fixes two mistakes in the live-traffic lookup | Done (ran 2026-10-31; live traffic tested and working) |
| `supabase/migrations/029_blocking_and_profile_rules.sql` | Blocking an account cancels its future bookings and hides its offers; "never match me with this person"; the database requires a photo and car plate | **To run** |
| `supabase/migrations/030_track_whole_trip.sql` | The drive is tracked for the whole trip (not only with a rider); needs the new phone app too | Done (ran 2026-10-31) |
| `supabase/migrations/031_route_distance_like_google.sql` | The distance of a finished trip is the Google Maps road distance for the route that was driven | **To run** |
| `supabase/migrations/032_saved_route_distance.sql` | The trip distance uses, in order: the phone's tracking, the route Google gave when the seat was accepted, a new Google lookup, the map estimate | **To run** |
| `supabase/migrations/033_pickup_time_no_waiting.sql` | No waiting for riders; saves each rider's pickup time when a seat is accepted; "Rider isn't here" works on arrival but never before that time; free cancel if the driver is 15+ minutes past it | **To run** |
| `supabase/migrations/034_leave_by.sql` | "Leave by" time on every seat request of an Offer-a-ride-now trip (from the driver's phone position), moving check, pickup time of live trips, phone data for the leave-by reminders (needs 033) | **To run** |
| `supabase/migrations/035_rider_late_alert.sql` | The rider's phone gets a "driver is running late" alert one minute after the pickup time (needs 033) | **To run** |
| `supabase/migrations/036_request_fits.sql` | The app asks the database whether a seat request is inside the driver's detour limits, so requests outside the limits are not shown (same check as the phone alert) | **To run** |
| `supabase/migrations/037_hide_unreachable.sql` | A request that can no longer be reached in the rider's ready time ("too late to reach them") is not shown and not announced (needs 034 and 036) | **To run** |
| `supabase/migrations/038_hide_expired_requests.sql` | A request whose rider has stopped looking (it ran out or was switched off) is not announced on the driver's phone (needs 037) | **To run** |
| `supabase/migrations/039_test_rider_near_driver.sql` | Test mode riders wait just ahead of where the driver really is, so test requests show once the driver has left (needs 016) | **To run** |
| `supabase/migrations/040_leave_now_is_start.sql` | Leave now is the start: once a live offer is moving, accepted riders are marked on the way automatically, so arrival and Picked up alerts work without a Start trip tap (needs 038) | **To run** |
| `supabase/migrations/041_fast_test_mode.sql` | Test mode asks for a seat about every 45 seconds, appearing 5 seconds later (was 2 minutes and 20 seconds); test accounts only (needs 040) | **To run** |
| `supabase/migrations/042_flexible_trip_window.sql` | Trips can have a time window ("leave any time between 8 AM and 2 PM"); the first accepted rider sets the leave time (needs 034, 037, 041) | **To run** |
| `supabase/migrations/043_test_requests_for_flexible_trip.sql` | Test data: up to 4 made-up riders ask for a seat on your open trip with a time window (needs 042) | **To run** |
| `supabase/migrations/044_time_window_fixes.sql` | Fixes from the code review: a booked trip's time window can no longer be changed; safer reopen when a rider cancels (needs 042) | **To run** |
| `supabase/migrations/045_exact_places_for_booked_driver.sql` | Riders' exact pickup / drop-off addresses, shown only to the driver of an accepted ride until the drop-off (needs 026, 042) | **To run** |
| `supabase/migrations/046_regular_rides_and_auto_accept.sql` | Per-trip auto-accept that fills the car, regular (repeating) rides that book themselves, end a regular booking, blocking cancels coming rides (needs 027, 029, 042) | **To run** |
| `supabase/migrations/047_repeat_until.sql` | "Repeat until" last day for repeating trips and requests (needs 046) | **To run** |
| `supabase/migrations/048_repeat_patterns_and_skip_day.sql` | Every N weeks, monthly (e.g. the last Thursday), end after N times, skip any single day of a repeating trip (needs 046, 047) | **To run** |
| `supabase/migrations/049_repeating_trip_with_time_window.sql` | A repeating trip can have a time window; the first rider each day sets that day's leave time (needs 042, 046, 048) | **To run** |
| `supabase/migrations/050_start_fresh.sql` | "Start fresh" in Settings: cancel everything coming up in one step, keep history (needs 025, 044) | **To run** |
| `supabase/migrations/051_start_date_must_match.sql` | A repeating trip or request only runs on its repeat days; the start date counts only if it is one of them (needs 048) | **To run** |
| `supabase/migrations/052_test_requests_for_recurring_trips.sql` | Test data: made-up riders ask for a seat on your repeating trips, each on a different date (needs 046, 048 and the sample data) | **To run** |
| `supabase/migrations/053_edit_rules_requests_and_cancel_notices.sql` | A trip with a confirmed rider on any date cannot be changed; waiting requests are re-checked when a trip changes; notices when a confirmed ride is cancelled (needs 044, 048, 049) | **To run** |
| `supabase/migrations/054_change_one_date_of_a_repeating_trip.sql` | Change just ONE date of a repeating trip (like a calendar app's "this occurrence only"); put it back (needs 048, 049, 053) | **To run** |
| `supabase/migrations/055_no_double_booking.sql` | A driver cannot have two trips that overlap on the same day (new trip, edit, change one date); the second one is refused (needs 048, 049) | Done |
| `supabase/migrations/056_more_places_canada_and_usa.sql` | More places (rest of BC, Washington, Oregon) so searches like Bellevue Square are accepted | Not needed (the app does not use it) |
| `supabase/migrations/057_double_booking_past_midnight.sql` | The double-booking rule also catches trips that run past midnight (needs 055) | **To run** |
| `supabase/migrations/058_reliability_rides_done.sql` | Shows how many rides each person has completed next to their name ("12 rides done" or "New member") (needs 004) | **To run** |
| `supabase/migrations/059_cancel_free_until_detour.sql` | New cancel rule: free until the driver's detour starts, then the driver keeps half; driver 5+ min late = free (needs 033 and 020) | **To run** |
| `supabase/migrations/060_driver_late_heads_up.sql` | Heads-up when the driver is predicted late; free cancel while 3+ minutes late (needs 006, 027, 059) | **To run** |
| `supabase/migrations/061_driver_late_after_3_minutes.sql` | "Driver did not arrive": a driver 3+ minutes past the pickup time who has not arrived = rider cancels free (was 5 minutes; needs 060) | **To run** |
| `supabase/migrations/062_rider_no_show_wait.sql` | Rider no-show: driver waits 5 min after Arrived before closing a missed pickup; rider "I'm here" button (wait becomes 10 min and the no-show is flagged disputed) | **To run** |
| `supabase/migrations/063_new_pickup_time.sql` | New pickup time: driver asks for a later time (before Arrived), rider Accept / Keep original / Cancel for free (3+ min later). No answer = no change (needs 062) | **To run** |
| `supabase/migrations/064_driver_on_time.sql` | Driver on-time record: a ride is on time when the driver tapped Arrived within 3 minutes of the agreed pickup time (needs 058) | **To run** |
| `supabase/migrations/065_auto_cancel_no_arrival.sql` | If the driver never taps Arrived, the ride closes itself 30 min after pickup time: rider gets all points back, driver gets a late mark | **To run** |
| `supabase/migrations/078_late_time_takes_effect.sql` | A late driver's new pickup time takes effect right away (rider can OK or cancel for free if 3+ min later); needs 063, 072; new Android app for the phone alert | Done |
| `supabase/migrations/079_cancel_notice_details.sql` | "A rider cancelled" notices now say the pickup time, place and how long before pickup, so two cancels never look the same; needs 053 | **To run** |
| `supabase/migrations/080_driver_cancel_phone_alert.sql` | The phone helper shows "A rider cancelled" while the driver is in Google Maps (stays in the shade, "Update route" button opens the app); needs 053 and 079 | **To run** |
| `supabase/migrations/081_measure_from_live_position.sql` | Once a driver is on the road, new riders are measured from the car's live position, and no new rider is shown or taken without a position under 2 minutes old; needs 042 | **To run** |
| `supabase/migrations/082_im_here_alert_and_unreachable_message.sql` | The driver's phone is told when the rider taps I'm here or shares location; a rider asking a driver who cannot be located is told why; needs 062, 071 and 081 | **To run** |
| `supabase/migrations/083_test_riders_mid_route.sql` | Made-up (sample) riders now wait in the middle of the trip (about 40% along, drop-off about 85%), not at the start; needs 039 | **To run** |
| `supabase/migrations/084_start_trip_sticks.sql` | "Start trip" tapped before a rider is accepted now sticks; needs 081 | **To run** |
| `supabase/migrations/085_old_rider_alerts_clear.sql` | Old "I'm here" / location alerts clear themselves at pickup or when the ride ends; needs 082 | **To run** |
| `supabase/migrations/077_test_riders_follow_rules.sql` | Made-up (sample) test riders only send a request if it fits the trip by the same rules as a real rider (needs 042) | **To run** |
| `supabase/migrations/076_alerts_skip_full_trips.sql` | The phone alert for a seat request is skipped when the trip is already full (needs 048) | **To run** |
| `supabase/migrations/075_supersede_proposal_notices.sql` | A new pickup-time proposal replaces the older unread notices for that ride, and answering clears it (needs 053 and 063) | Ran |
| `supabase/migrations/073_close_when_full.sql` | When a trip has no seat left, its other waiting requests are closed (the app also hides them) | Ran |
| `supabase/migrations/072_rider_location_screen_off.sql` | Rider location sharing keeps working with the screen off on Android (needs 068 and 071; new Android app) | Ran |
| `supabase/migrations/071_rider_location_sharing.sql` | The rider can share their location with the driver for one ride (off by default; from 15 min before pickup until picked up; deleted after) (needs 063) | Ran |
| `supabase/migrations/070_repeat_late_warning.sql` | 3 late cancels or no-shows in 30 days: the driver gets a friendly warning and the team gets a review row in the `driver_reviews` table (no automatic punishment) | **To run** |
| `supabase/migrations/069_first_yes_wins.sql` | When one driver accepts, the rider's other waiting requests for that day close; also lets a rider ask several drivers at once without the double-booking rule blocking it (needs 067) | Ran |
| `supabase/migrations/068_driver_appeared.sql` | A waiting rider gets a notice (and an Android phone alert) when a driver posts a trip that fits (needs 042 and 066; new Android app already on your phone) | Ran |
| `supabase/migrations/067_no_double_booking.sql` | A rider cannot hold two rides within an hour of each other | Ran |
| `supabase/migrations/066_rider_phone_alerts.sql` | Rider phone alerts: the phone gets a heads-up when the driver looks 3+ min late and when a new pickup time is asked (needs 060 and 063; also needs the new Android app, already on your phone) | Ran |

How to copy a file to the clipboard: ask Claude, or open the file on GitHub, click "Copy raw file", then paste it into the SQL editor.

## 2. Test with two real phones (the most important thing)

The app has only been tested with sample riders, a practice database and an emulator. Do this once with a friend (two accounts, two phones, both with the Android app):

1. Driver (phone A): Me tab, add photo and car plate. Home, Driving, **Offer a ride now**, pick From and To.
2. Rider (phone B): Me tab, add photo. Home, Riding, **Request a ride now**, pick Pickup and Drop-off. Pick the driver and tap **Request**.
3. Driver: phone alert arrives (Accept / Decline buttons). Tap **Accept**.
4. Rider: phone alert "Seat confirmed". Tap **Set meeting spot**, move the pin, add a note.
5. Driver: **Start trip**, Google Maps opens. Rider gets "on the way", then "has arrived" when near the pickup.
6. Driver: tap **Picked up** in the notification, later **Dropped off**. The trip ends by itself near the destination.
7. Both: try **Message**, **Rate** (Good / Not good), **Report a problem**, **Share my trip**.
8. Write down anything that felt wrong or confusing and send it to Claude.

## 3. Legal and insurance (not something Claude can decide)

- Ask ICBC (or your insurance broker) how carpooling with cost-sharing affects the driver's own insurance.
- Check BC rules for carrying passengers for money (Passenger Transportation Board). Cost-sharing with no profit is normally fine, but get it confirmed.
- Have a lawyer read the Terms and Privacy pages (`prototype/terms.html`, `prototype/privacy.html`). Claude wrote them as drafts, not legal advice.
- Decide the minimum age (for example 18+) and whether drivers need to confirm they hold a valid licence and insurance.

## 4. Decisions Claude needs from you

1. **Support contact.** What email or phone number should the app show for problems ("Contact support")? Reports currently go to the admin screen in the Me tab only.
2. **Identity checks.** A photo is not an identity check. Options: do nothing for now; a paid identity service (for example Stripe Identity or Persona, roughly US$1.50 to $3 per check); or ask for a licence number only. Tell Claude which.
3. **iPhone.** The phone alerts exist only in the Android app. Options below in section 6.
4. **Remove the "Test version" banner and sample riders** before real launch. Tell Claude "go live mode" and it will do it.

## 5. Supabase settings to check before real users

- **Backups.** The free plan has no daily backups. Before real users, consider the Pro plan (about US$25/month) for daily backups.
- **Sign-in emails.** The built-in email sender is limited to a few emails per hour. For real users set up your own email sender (SMTP) in Supabase: Authentication, Emails, SMTP Settings. Claude can write the steps if you pick a provider.
- **Admin access.** Your account is the admin (it is in the `test_accounts` table). To add another admin, ask Claude for the SQL.

## 6. iPhone options (pick one, or none for now)

| Option | What you need | Result |
|---|---|---|
| A. Web push for the home-screen web app | A one-time key pair (Claude generates it, you store the private part as a Supabase secret) and about a day of Claude work | iPhone users who add RideShare to the home screen (iOS 16.4 or newer) get alerts. Less reliable than Android. |
| B. Native iPhone app | Apple Developer account (US$99 a year), a Mac, and about a week of Claude work | The proper solution, in the App Store. |
| C. Nothing for now | Nothing | iPhone users can use the website but get no phone alerts. |

## 7. Getting the Android app into the Play Store

1. Create a Google Play Console account (US$25 once). Personal accounts created after Nov 2023 must run a closed test with at least 12 testers for 14 days before going public.
2. Claude can build a signed release version, but **you** must create and keep the signing key (a file called a keystore). Ask Claude for the step-by-step; never put the key or its password in the repository.
3. Store listing: name, short and long description, icon (exists), screenshots (Claude can prepare them), privacy policy link (exists at `prototype/privacy.html` on the live site).
4. Fill in the Data safety form in Play Console (Claude will give you the answers).

## 8. Google Cloud (Claude never changes these)

- Set a **billing budget alert** (for example CA$20) in Google Cloud. An alert only emails you; it does NOT stop spending. To actually limit spending, also set daily **quotas** on the Maps APIs (Google Cloud, APIs and services, Quotas). Claude never changes these for you.
- The Maps key is restricted to the website. If a new domain is used, it must be added to the key's allowed websites.
- The app limits itself to 300 road-route lookups per phone per day.

## 9. Small things

- A custom web address (for example rideshare.ca) instead of juliaonmoon.github.io/rideshare. Optional.
- Test accounts: sample riders appear only for the admin account in test mode.

## 10. Second ChatGPT review: what is done and what is still open (plain English)

The full review is in `design-review/CHATGPT_REVIEW_2.md` (kept on your computer only). Its verdict: **not ready for real strangers yet**.

### Already fixed

- The new buttons (Message, Meeting spot, Report, Rate) needed two taps. Now one tap.
- The Request button could book a different request than the one shown. Fixed.
- A driver could be paid for a ride where nobody was picked up. Now the rider gets the held points back, and an open report pauses the payout.
- Two drivers, or two accepts, could take the same seat. Fixed. A request that was withdrawn or switched off can no longer be accepted.
- Cancel my trip now cancels every booked rider and refunds them in one step.
- A trip or request that has a confirmed rider can no longer be deleted, or have its time or route changed.
- Nobody waits for a rider: every trip has max_wait 0 in the database (033). The driver can close a ride as a missed pickup once at the pickup, never before the rider's saved pickup time.
- Reports work for past and cancelled rides too, with a daily limit.
- The meeting spot has to stay within 2 km of the pickup and cannot move once the driver is on the way.
- Signing out switches off the phone helper's access.
- The privacy text now says what we really store.
- After you accept a rider while driving, the notification has an **Update route** button. One tap restarts Google Maps with all remaining stops, including the new rider. (Needs migration 026.)

### Done since (needs migration 029 and the new phone app)

- **Phone app:** "driver has arrived" now needs a fresh, accurate position, the car nearly stopped, for 8 seconds. A trip ends by itself only after 15 seconds of fresh readings at the destination. A tap on Picked up, Dropped off, Accept or Decline without signal is saved and sent when the signal returns (answers expire after 10 minutes). Riders get phone alerts as soon as they ask for a ride (no location permission needed), and "Seat confirmed" is no longer missed after a restart.
- **Blocking:** an administrator block now cancels the person's future bookings (riders are refunded), switches off their offers and requests, and ends their phone helper access. Any user can also choose "Never match me with this person again" (in the Report a problem window); the list is in the Me tab.
- **Photo and plate:** the database now refuses to post a trip without a photo and car plate, or a request without a photo.
- **Live traffic** is working (tested 2026-10-31).

### Backlog (later, your decisions)

- Support contact, identity checks, legal and insurance (sections 3 and 4).
- Real two-phone test (section 2). This is the most important next step.

## 11. Switch on live traffic (one time, optional; the app works without it)

RideShare asks Google for live traffic only when a rider asks for a seat and when a driver accepts. It is capped at 150 lookups a day and 4,000 a month (Google's free allowance is 5,000 a month). When the cap is reached, or Google does not answer, the server uses the saved drive times instead, so the service never stops. The limits are two rows in the table `app_limits` (ask Claude to change them).

Steps (you do them; Claude never changes Google settings and never sees the key):
1. Run migration 027 (section 1). Without the next steps, it already works using the saved drive times.
2. Google Cloud, project rideshare-mvp-487708: APIs and services, Credentials, **Create credentials, API key**. Name it "RideShare server". Under **API restrictions** choose **Restrict key** and tick only **Routes API**. Leave website restrictions empty (the server has no website address). Copy the key.
3. In the same project, APIs and services, **Routes API**, **Quotas and system limits**. Find the daily limit for Compute Routes requests and set it to about 200 a day. This is what really stops spending. A billing budget only sends an email.
4. Supabase SQL editor: run this one line, with your key typed in place of the words (the key goes only into your own browser):
   `select vault.create_secret('PASTE-THE-KEY-HERE', 'google_routes_key');`
   If it says vault does not exist, turn on the extension in Database, Extensions, "supabase_vault", and run it again. If migration 027 printed a notice that the http extension is not available, turn on the extension "http" in Database, Extensions, and run migration 027 again.
5. Check it works: ask for a seat in the app (two test accounts), then run `select day, calls from public.route_usage order by day desc limit 3;` and `select quote_source, detour_min, price_dollars from public.matches order by created_at desc limit 3;`. The first should show lookups counted, and the second should say live.
