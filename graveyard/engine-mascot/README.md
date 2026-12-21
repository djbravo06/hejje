# Here lies the engine 🪦

**2 December 2026 – 21 December 2026**
*Hejje's little engine. Fired one cylinder at a time, and never pretended.*

![The engine, in all his moods](portraits.png)

He lived on the Android Auto screen, and later in a small box in the corner of the map. He
turned his crank at your real RPM, puffed when you pressed the pedal, shivered when cold,
sweated when hot, dozed at long red lights and woke the moment you set off. With no adapter
he still ran along with your GPS speed. He knew 19 moods: accelerating, bored, calm, caught,
check-engine, coasting, cold, cranking, starting, cruising, hot, idling, lugging, no adapter,
off, revving, settling, struggling and *whoa* (hard braking). He had a fixed rule: never show a
mood the readings didn't support.

He was retired in 1.35.0. Google's car app rules don't allow animated pictures on a car
screen while driving, and Hejje wanted to be a proper navigation app.

## What's here

| Folder | What |
|---|---|
| [`code/`](code) | `EngineMotion` (crank, pistons and firing order for 1–6 cylinders), `EngineMood` (moods from the readings) and `EngineArt` (the drawing) |
| [`tests/`](tests) | His tests: moods, stress and fuzz tests, and the gallery that drew his portraits |
| [`portraits/`](portraits) | Each mood, by day and by night |

This folder isn't part of the app build. To bring him back, move `code/` to
`app/src/main/java/com/canis/hejje/auto/` and `tests/` to
`app/src/test/java/com/canis/hejje/auto/`. The last version that showed him is
[v1.34.0](https://github.com/usr-canis/hejje/releases/tag/v1.34.0).

## He still keeps watch

From 1.36.0 the engine rests at the very end of each trip page and of Insights, met only
after scrolling past everything else, and only for drives the OBD adapter saw. He sleeps
there, faded and still, and opens his eyes when you reach him, to the mood he had most on
that drive. He never moves.

His words are a few calm observations, with no "I" or "you" in them, only from what the
adapter read: time cruising or waiting, labouring (only when the car reports load), how a
cold start went, a warning light or heat. Where nothing could be seen, they say so. Tap his mood graph to see a
moment and where it happened. His mood rules came back into the app as
`app/src/main/java/com/canis/hejje/engine/`; his portraits as `engine_*.png`. Settings ›
Display › The engine lets him rest unseen.

*Rest in peace, little one. You idled well.* 🛞
