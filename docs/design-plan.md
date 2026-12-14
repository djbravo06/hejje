# Design plan

Agreed changes from the design review (December 2026). Every change keeps existing features: they move, merge or get easier to reach.

## Status

| # | Change | Guideline | Status |
|---|---|---|---|
| 1 | Trip page in one standard order (summary, notes, timeline, speed, elevation, driving style, engine, route); method notes behind an ⓘ per section | Rams; Nielsen #8; Material 3 layout | To do (round 1) |
| 2 | Linked charts: one marker shared by speed, elevation and braking charts and the map | Shneiderman; Tufte | To do (round 1) |
| 3 | Cruising speed: the 5 km/h band with the most moving time (10 km/h and up), shown as "≈ N km/h" next to Average and Top | Nielsen #2 | To do (round 1) |
| 4 | Braking in indigo (#3F3A9E light; a separate dark-mode pair), acceleration in orange | WCAG 1.4.1, 1.4.11 | To do (round 1) |
| 5 | Small orange text uses the text orange (#B8430A light, #FF9257 dark); warnings get their own colour | WCAG 1.4.3; Material 3 colour roles | Partly done (home card) |
| 6 | Tap targets of at least 48 dp: calendar days, chips, the timeline "Name" link | WCAG 2.5.8; Android app quality; Fitts | Partly done (home card) |
| 7 | Labelled "Start drive" and a full-width "Stop drive" | Norman; Fitts; Android for Cars | Done |
| 8 | Plain words: parked place name (home card done; Parked car screen still shows coordinates), "4.2× the straight line" instead of circuity, one name for the part/stretch feature | Nielsen #2 | Partly done |
| 9 | Insights: every section follows the chosen period; calendar key | Nielsen #4 | To do (Insights plan) |
| 10 | Settings in six groups (Recording, Car and OBD adapter, Display and map, Notifications, Backup and data, Recording health) plus About | Material 3 lists; Hick | To do |
| 11 | Trip menu in four groups (Edit, Look closer, Share, Delete); onboarding in four steps with permissions asked in context | Hick; Android permissions | To do |

To confirm: "Drive saved · Resume" after Stop (needs resume logic), and a collapsing header on Trips (likely unnecessary with the compact card).

## Home and drive card (done)

Concept 2, "Calm, big number": idle card with this week's distance, time on the road, parked place and Start drive; dark drive card with one speed figure (72 sp), distance and time, one context line (engine warning, adapter state or next stop) and Stop drive. With the adapter: the car's speed, a rev bar and fuel use now; coolant (105 °C), battery (under 12.5 V with the engine running) and the check engine light show only when wrong.

## Next

Insights revamp and merging "Measure a stretch" with "Stats for part of this trip": proposal in review.
