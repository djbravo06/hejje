# Design plan

Agreed changes from the design review (December 2026). Every change keeps existing features: they move, merge or get easier to reach.

## Status

| # | Change | Guideline | Status |
|---|---|---|---|
| 1 | Trip page in one standard order (summary, notes, timeline, speed, elevation, driving style, engine, route); method notes behind an ⓘ per section | Rams; Nielsen #8; Material 3 layout | Done |
| 2 | Linked charts: one marker shared by speed, elevation and braking charts and the map | Shneiderman; Tufte | Done |
| 3 | Cruising speed: the 5 km/h band with the most moving time (10 km/h and up), shown as "≈ N km/h" next to Average and Top | Nielsen #2 | Done |
| 4 | Braking in indigo (#3F3A9E light; a separate dark-mode pair), acceleration in orange | WCAG 1.4.1, 1.4.11 | Done |
| 5 | Small orange text uses the text orange (#B8430A light, #FF9257 dark); warnings get their own colour | WCAG 1.4.3; Material 3 colour roles | Done |
| 6 | Tap targets of at least 48 dp: calendar days, chips, the timeline "Name" link | WCAG 2.5.8; Android app quality; Fitts | Done (calendar cells 22 dp + 3 dp gap; buttons use Material 48 dp targets) |
| 7 | Labelled "Start drive" and a full-width "Stop drive" | Norman; Fitts; Android for Cars | Done |
| 8 | Plain words: parked place name , "4.2× the straight line" instead of circuity, one name for the part/stretch feature | Nielsen #2 | Done |
| 9 | Insights: every section follows the chosen period; calendar key | Nielsen #4 | Done |
| 10 | Settings in six groups (Recording, Car and OBD adapter, Display and map, Notifications, Backup and data, Recording health) plus About | Material 3 lists; Hick | Done (Recording health sits in Recording; Places and privacy is its own group) |
| 11 | Trip menu in four groups (Edit, Look closer, Share, Delete); onboarding in four steps with permissions asked in context | Hick; Android permissions | Done (notifications are asked with background running, not at the very start) |

To confirm: "Drive saved · Resume" after Stop (needs resume logic), and a collapsing header on Trips (likely unnecessary with the compact card).

## Home and drive card (done)

Concept 2, "Calm, big number": idle card with this week's distance, time on the road, parked place and Start drive; dark drive card with one speed figure (72 sp), distance and time, one context line (engine warning, adapter state or next stop) and Stop drive. With the adapter: the car's speed, a rev bar and fuel use now; coolant (105 °C), battery (under 12.5 V with the engine running) and the check engine light show only when wrong.

## Insights and Segments (done)

Insights: one period control (Week, Month, Year, All, with earlier/later), then Overview, Highlights, When you drive (calendar with key, night and rush-hour share), How you drive (idle, cruising, hard events per 100 km, time by speed and RPM), Where you drive (places, tags, roads vs straight line) and Segments. Bars, days, places and tags open their trips.

Segments: "Measure a stretch" and "Stats for part of this trip" are one feature. Created from a trip (Select a segment) or Insights (New segment); one page with This drive and All drives; saved segments are listed in Insights and kept in backups.

## Trip PDF (done)

A4 report (ISO 216, 48 pt margins) in the trip page's order: title, route map, headline figures, timeline, speed, elevation, driving style, engine, route. Hidden places stay hidden.

## Ask (Insights)

- One field at the top of Insights, "Ask about your drives". Example and recent questions show as chips only while the field is in use (Rams: nothing extra on screen otherwise).
- Rules, not AI: dates, places and the kind of question are read from the words; every figure comes from the stored trips. When unsure it says so and offers questions to tap (Nielsen #9, no silent guesses).
- One answer card: a headline figure, a few facts (rows that open a trip are 48 dp, WCAG 2.5.8), optional bars or map, and buttons to open the segment or list the drives.
- Roads and places it doesn't know are looked up on OpenStreetMap by name, only with "Look up place names" on; a road becomes a segment of the part the drives used.
