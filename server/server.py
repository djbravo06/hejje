#!/usr/bin/env python3
"""Hejje Homelab Sync Server & Web Dashboard.

A zero-dependency self-hosted server so multiple phones running Hejje Guruthu
(for example your phone and your dad's phone) can connect together, store all
trips, vehicles, places, tags and saved segments on your own hardware, sync or
transfer data between device storage and the homelab, and browse every vehicle
and drive in a built-in web UI.

Storage layout inside HEJJE_DATA_DIR (default: ./data):
  config.json                 Server configuration & bearer token (chmod 600)
  hejje-homelab.db            SQLite index of files, devices, parsed trips and events
  files/meta.json.gz          Vehicles, OBD adapters, tags, places, saved segments
  files/trips/<uuid>.json.gz  One gzipped JSON file per trip

Requires only Python 3.10+ standard library.
"""

from __future__ import annotations

import argparse
import base64
import gzip
import hashlib
import hmac
import io
import json
import math
import os
import re
import secrets
import signal
import sqlite3
import sys
import tarfile
import threading
import time
import uuid as uuid_mod
import xml.etree.ElementTree as ET
from datetime import datetime, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import parse_qs, unquote, urlparse

API_VERSION = 2
MAX_FILE_BYTES = 50 * 1024 * 1024   # 50 MiB per file
MAX_BATCH_BYTES = 64 * 1024 * 1024  # 64 MiB per batch JSON body
MAX_EVENTS = 500
LIVE_TTL_MS = 120_000  # Drop live telemetry cards after 2 min without a ping (keeps cars live at red lights)
TRACKER_GAP_MS = 15 * 60_000  # Close an OwnTracks trip after 15 min idle/gap
GPX_GAP_MS = 90 * 60_000      # Split GPX tracks on gaps > 90 min (matches Hejje Android)
MAX_GPX_BYTES = 20 * 1024 * 1024
META_FILE = "meta.json.gz"
TRIPS_DIR = "trips/"
SAFE_TRIP_RE = re.compile(r"^trips/[A-Za-z0-9][A-Za-z0-9._-]{0,127}\.json\.gz$")
DASHBOARD_FILE = Path(__file__).with_name("dashboard.html")

VEHICLE_KIND_DEFAULTS = {
    "CAR": {"label": "Car", "movingKmh": 10.0},
    "MOTORBIKE": {"label": "Motorbike", "movingKmh": 10.0},
    "SCOOTER": {"label": "Scooter", "movingKmh": 10.0},
    "BICYCLE": {"label": "Bicycle", "movingKmh": 7.0},
}


def blob_sha(data: bytes) -> str:
    """Git blob SHA-1 hash matching Hejje Android's GithubBackup.blobSha."""
    h = hashlib.sha1()
    h.update(f"blob {len(data)}\0".encode("ascii"))
    h.update(data)
    return h.hexdigest()


def is_valid_sync_path(path: str) -> bool:
    """Allow only meta.json.gz or trips/<safe-id>.json.gz (no traversal)."""
    if path == META_FILE:
        return True
    if ".." in path or "\\" in path or path.startswith("/"):
        return False
    return bool(SAFE_TRIP_RE.match(path))


def now_ms() -> int:
    return int(time.time() * 1000)


def finite_or_none(v: Any) -> float | None:
    if isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v):
        return float(v)
    return None


def sanitize_json(obj: Any) -> Any:
    """Replace NaN/Infinity floats with None so browser JSON.parse never fails."""
    if isinstance(obj, float):
        return obj if math.isfinite(obj) else None
    if isinstance(obj, dict):
        return {k: sanitize_json(v) for k, v in obj.items()}
    if isinstance(obj, list):
        return [sanitize_json(x) for x in obj]
    return obj


def thin_indices(length: int, max_points: int) -> list[int]:
    if length <= 0:
        return []
    if length <= max_points:
        return list(range(length))
    if max_points <= 1:
        return [0]
    return [round(i * (length - 1) / (max_points - 1)) for i in range(max_points)]


def _parse_gz_json(raw: bytes) -> dict[str, Any] | None:
    try:
        text = gzip.decompress(raw).decode("utf-8")
        data = json.loads(text)
        return data if isinstance(data, dict) else None
    except Exception:
        return None


def _haversine_m(lat1: float, lon1: float, lat2: float, lon2: float) -> float:
    r = 6_371_000.0
    p1 = math.radians(lat1)
    p2 = math.radians(lat2)
    dp = math.radians(lat2 - lat1)
    dl = math.radians(lon2 - lon1)
    a = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2.0 * r * math.asin(min(1.0, math.sqrt(a)))


def _parse_iso_ms(text: str | None) -> int | None:
    if not text:
        return None
    s = text.strip()
    if not s:
        return None
    if s.endswith("Z"):
        s = s[:-1] + "+00:00"
    try:
        dt = datetime.fromisoformat(s)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=timezone.utc)
        return int(dt.timestamp() * 1000)
    except ValueError:
        return None


def _local_tag(tag: str) -> str:
    return tag.rsplit("}", 1)[-1] if "}" in tag else tag


def parse_gpx_tracks(xml_bytes: bytes, gap_ms: int = GPX_GAP_MS) -> list[list[dict[str, Any]]]:
    """Parse GPX 1.0/1.1 bytes into trip point lists, splitting on gaps > gap_ms."""
    if len(xml_bytes) > MAX_GPX_BYTES:
        raise OverflowError("GPX file too large")
    root = ET.fromstring(xml_bytes)
    segments: list[list[dict[str, Any]]] = []
    for elem in root.iter():
        if _local_tag(elem.tag) != "trkseg":
            continue
        pts: list[dict[str, Any]] = []
        for child in elem:
            if _local_tag(child.tag) != "trkpt":
                continue
            try:
                lat = float(child.attrib["lat"])
                lon = float(child.attrib["lon"])
            except (KeyError, ValueError):
                continue
            if not (math.isfinite(lat) and math.isfinite(lon) and -90 <= lat <= 90 and -180 <= lon <= 180):
                continue
            alt: float | None = None
            t_ms: int | None = None
            speed: float | None = None
            for sub in child:
                name = _local_tag(sub.tag)
                if name == "ele" and sub.text:
                    try:
                        av = float(sub.text.strip())
                        if math.isfinite(av):
                            alt = av
                    except ValueError:
                        pass
                elif name == "time" and sub.text:
                    t_ms = _parse_iso_ms(sub.text)
                elif name == "speed" and sub.text:
                    try:
                        sv = float(sub.text.strip())
                        if math.isfinite(sv) and sv >= 0:
                            speed = sv
                    except ValueError:
                        pass
            pts.append({"t": t_ms, "lat": lat, "lon": lon, "alt": alt, "speed": speed})
        if len(pts) >= 2:
            # Fill missing timestamps sequentially (1s apart) only if whole segment lacks timestamps.
            if all(p["t"] is None for p in pts):
                base_t = now_ms() - len(pts) * 1000
                for idx, p in enumerate(pts):
                    p["t"] = base_t + idx * 1000
            else:
                pts = [p for p in pts if p["t"] is not None]
            if len(pts) >= 2:
                pts.sort(key=lambda p: int(p["t"]))
                segments.append(pts)

    # Fallback: support GPX <rte>/<rtept> if no <trkseg> found
    if not segments:
        rte_pts: list[dict[str, Any]] = []
        for child in root.iter():
            if _local_tag(child.tag) == "rtept":
                try:
                    lat = float(child.attrib["lat"])
                    lon = float(child.attrib["lon"])
                    rte_pts.append({"t": None, "lat": lat, "lon": lon, "alt": None, "speed": None})
                except (KeyError, ValueError):
                    continue
        if len(rte_pts) >= 2:
            base_t = now_ms() - len(rte_pts) * 1000
            for idx, p in enumerate(rte_pts):
                p["t"] = base_t + idx * 1000
            segments.append(rte_pts)

    # Merge/split segments by gap_ms into individual trips
    all_pts = sorted((p for seg in segments for p in seg), key=lambda p: int(p["t"]))
    if not all_pts:
        return []
    trips: list[list[dict[str, Any]]] = []
    cur: list[dict[str, Any]] = [all_pts[0]]
    for p in all_pts[1:]:
        if int(p["t"]) - int(cur[-1]["t"]) > gap_ms:
            if len(cur) >= 2:
                trips.append(cur)
            cur = [p]
        else:
            cur.append(p)
    if len(cur) >= 2:
        trips.append(cur)
    return trips


def build_backup_trip_gz(
    points: list[dict[str, Any]],
    trip_uuid: str | None = None,
    note: str = "",
    tags: list[str] | None = None,
    vehicle_id: int | None = None,
    driver_name: str | None = None,
    driver_device: str | None = None,
    passenger: bool = False,
) -> tuple[str, bytes, int, int, float] | None:
    """Build a Hejje Android-compatible BackupTrip .json.gz from timestamped GPS points.

    Returns (uuid, gzipped_bytes, start_ms, end_ms, distance_m) or None if too short.
    """
    pts = sorted(
        (p for p in points if p.get("t") is not None and math.isfinite(float(p["lat"])) and math.isfinite(float(p["lon"]))),
        key=lambda p: int(p["t"]),
    )
    if len(pts) < 2:
        return None

    start_ms = int(pts[0]["t"])
    end_ms = int(pts[-1]["t"])
    if end_ms <= start_ms:
        return None

    step_ms = 5000
    n_win = max(1, math.ceil((end_ms - start_ms) / step_ms))
    # Cap extremely sparse/long tracks to keep memory bounded
    if n_win > 200_000:
        return None

    p_dist = [0.0] * n_win
    p_moving = [0] * n_win
    p_vmax = [0.0] * n_win
    p_alt = [float("nan")] * n_win
    p_a2 = [0.0] * n_win

    r_lat: list[float] = []
    r_lon: list[float] = []
    r_t: list[int] = []
    r_v: list[float] = []
    total_dist = 0.0
    prev_v = 0.0

    for i, p in enumerate(pts):
        la = float(p["lat"])
        lo = float(p["lon"])
        tm = int(p["t"])
        alt = finite_or_none(p.get("alt"))
        w = max(0, min(n_win - 1, (tm - start_ms) // step_ms))
        if alt is not None:
            p_alt[w] = alt

        v = finite_or_none(p.get("speed"))
        if i > 0:
            prev = pts[i - 1]
            dt_ms = tm - int(prev["t"])
            d_m = _haversine_m(float(prev["lat"]), float(prev["lon"]), la, lo)
            if dt_ms > 0:
                calc_v = d_m / (dt_ms / 1000.0)
                if calc_v <= 70.0:  # Ignore GPS spikes > 252 km/h
                    if v is None:
                        v = calc_v
                    total_dist += d_m
                    p_dist[w] += d_m
                    if v >= 1.4:  # ~5 km/h moving threshold
                        p_moving[w] = min(step_ms, p_moving[w] + min(dt_ms, step_ms))
                    if v > p_vmax[w]:
                        p_vmax[w] = v
                    accel = (v - prev_v) / (dt_ms / 1000.0)
                    p_a2[w] += min(accel * accel, 100.0) * (min(dt_ms, step_ms) / 1000.0)
                    prev_v = v
                else:
                    continue
        if v is None:
            v = 0.0
        r_lat.append(round(la, 6))
        r_lon.append(round(lo, 6))
        r_t.append(max(0, round((tm - start_ms) / 1000)))
        r_v.append(round(max(0.0, v), 2))

    if len(r_lat) < 2:
        return None

    # Thin route line cleanly if huge
    r_idxs = thin_indices(len(r_lat), 2000)
    uid = (trip_uuid or str(uuid_mod.uuid4())).strip()
    backup_trip = {
        "uuid": uid,
        "note": note.strip(),
        "startPlace": None,
        "endPlace": None,
        "tags": [str(t).strip() for t in (tags or []) if str(t).strip()],
        "vehicleId": vehicle_id,
        "passenger": bool(passenger),
        "driverName": driver_name.strip() if (driver_name and driver_name.strip()) else None,
        "driverDevice": driver_device.strip() if (driver_device and driver_device.strip()) else None,
        "segments": [{
            "start": start_ms,
            "end": end_ms,
            "data": {
                "route": {
                    "lat": [r_lat[i] for i in r_idxs],
                    "lon": [r_lon[i] for i in r_idxs],
                    "t": [r_t[i] for i in r_idxs],
                    "v": [r_v[i] for i in r_idxs],
                },
                "profile": {
                    "stepMs": step_ms,
                    "dist": [round(x, 2) for x in p_dist],
                    "moving": p_moving,
                    "vmax": [round(x, 2) for x in p_vmax],
                    "alt": [round(x, 1) if math.isfinite(x) else float("nan") for x in p_alt],
                    "a2": [round(x, 3) for x in p_a2],
                },
                "events": [],
                "baro": False,
            },
        }],
    }
    # Kotlinx HejjeJson has allowSpecialFloatingPointValues = true so NaN in FloatArray is valid!
    raw = gzip.compress(json.dumps(backup_trip, allow_nan=True, separators=(",", ":")).encode("utf-8"))
    return uid, raw, start_ms, end_ms, total_dist


def parse_meta(raw: bytes) -> dict[str, Any]:
    """Parse Hejje's meta.json.gz into vehicles, tags, zones, roadSegments and units."""
    data = _parse_gz_json(raw) or {}
    settings = data.get("settings") if isinstance(data.get("settings"), dict) else {}
    vehicles_raw = settings.get("vehicles")
    vehicles: list[dict[str, Any]] = []
    if isinstance(vehicles_raw, str) and vehicles_raw.strip():
        try:
            parsed_v = json.loads(vehicles_raw)
            if isinstance(parsed_v, list):
                for v in parsed_v:
                    if not isinstance(v, dict):
                        continue
                    kind = str(v.get("kind") or "CAR").upper()
                    if kind not in VEHICLE_KIND_DEFAULTS:
                        kind = "CAR"
                    devices = v.get("devices") if isinstance(v.get("devices"), list) else []
                    vehicles.append({
                        "id": int(v.get("id", 1)),
                        "name": str(v.get("name") or "").strip(),
                        "kind": kind,
                        "archived": bool(v.get("archived", False)),
                        "obd": bool(v.get("obd", True)),
                        "fuelType": v.get("fuelType"),
                        "engineCc": v.get("engineCc"),
                        "cylinders": v.get("cylinders"),
                        "maxRpm": v.get("maxRpm"),
                        "deviceCount": len(devices),
                    })
        except Exception:
            pass
    if not vehicles:
        vehicles.append({"id": 1, "name": "My car", "kind": "CAR", "archived": False, "obd": False, "deviceCount": 0})

    zones = data.get("zones") if isinstance(data.get("zones"), list) else []
    roads = data.get("roadSegments") if isinstance(data.get("roadSegments"), list) else []
    tags = [str(t) for t in (data.get("tags") or []) if isinstance(t, str)]
    miles = str(settings.get("miles", "")).lower() == "true"

    return {
        "vehicles": vehicles,
        "tags": tags,
        "zones": [z for z in zones if isinstance(z, dict)],
        "roadSegments": [r for r in roads if isinstance(r, dict)],
        "miles": miles,
    }


def _compute_trip_data(raw: bytes, include_detail: bool = False) -> dict[str, Any] | None:
    """Compute app-like summary (and optional chart/route detail) from a Hejje BackupTrip .json.gz."""
    data = _parse_gz_json(raw)
    if not data:
        return None

    uuid = str(data.get("uuid") or "")
    segs = [s for s in (data.get("segments") or []) if isinstance(s, dict) and isinstance(s.get("data"), dict)]
    segs.sort(key=lambda s: int(s.get("start") or 0))
    if not segs:
        return None

    start_time = int(segs[0].get("start") or 0)
    end_time = int(segs[-1].get("end") or start_time)
    total_ms = max(0, end_time - start_time)

    distance_m = 0.0
    moving_ms = 0
    idle_ms = 0
    stopped_ms = 0
    max_speed = 0.0
    elev_gain = 0.0
    elev_loss = 0.0
    alt_min: float | None = None
    alt_max: float | None = None
    hard_brakes = 0
    hard_accels = 0
    a2_sum = 0.0
    moving_s_sum = 0.0

    # OBD aggregates
    obd_covered_ms = 0
    obd_total_ms = 0
    obd_rpm_weighted = 0.0
    obd_rpm_weight = 0.0
    obd_rpm_max = 0.0
    obd_fuel = 0.0
    obd_idle_fuel = 0.0
    obd_idle_ms = 0
    obd_fuel_dist_m = 0.0
    obd_has_fuel = False
    obd_fuel_unit = "L"
    obd_coolant_start: float | None = None
    obd_coolant_max: float | None = None
    obd_volts_start: float | None = None
    obd_volts_last: float | None = None
    obd_mil = False
    obd_codes: list[str] = []
    obd_series: list[dict[str, Any]] = []

    all_lat: list[float] = []
    all_lon: list[float] = []
    all_v: list[float] = []
    speed_series: list[dict[str, Any]] = []
    alt_series: list[dict[str, Any]] = []
    events_out: list[dict[str, Any]] = []

    prev_alt: float | None = None

    for seg in segs:
        seg_start = int(seg.get("start") or start_time)
        sdata = seg["data"]
        route = sdata.get("route") if isinstance(sdata.get("route"), dict) else {}
        profile = sdata.get("profile") if isinstance(sdata.get("profile"), dict) else {}
        events = sdata.get("events") if isinstance(sdata.get("events"), list) else []
        obd = sdata.get("obd") if isinstance(sdata.get("obd"), dict) else None

        r_lat = route.get("lat") if isinstance(route.get("lat"), list) else []
        r_lon = route.get("lon") if isinstance(route.get("lon"), list) else []
        r_v = route.get("v") if isinstance(route.get("v"), list) else []
        n_r = min(len(r_lat), len(r_lon))
        for i in range(n_r):
            la = finite_or_none(r_lat[i])
            lo = finite_or_none(r_lon[i])
            if la is None or lo is None:
                continue
            sp = finite_or_none(r_v[i]) if i < len(r_v) else 0.0
            sp = max(0.0, sp or 0.0)
            all_lat.append(la)
            all_lon.append(lo)
            all_v.append(sp)
            if sp > max_speed:
                max_speed = sp

        step_ms = int(profile.get("stepMs") or 5000)
        p_dist = profile.get("dist") if isinstance(profile.get("dist"), list) else []
        p_mov = profile.get("moving") if isinstance(profile.get("moving"), list) else []
        p_vmax = profile.get("vmax") if isinstance(profile.get("vmax"), list) else []
        p_alt = profile.get("alt") if isinstance(profile.get("alt"), list) else []
        p_a2 = profile.get("a2") if isinstance(profile.get("a2"), list) else []

        n_p = len(p_dist)
        obd_total_ms += n_p * step_ms
        for i in range(n_p):
            d = max(0.0, finite_or_none(p_dist[i]) or 0.0)
            m = max(0, int(finite_or_none(p_mov[i]) or 0))
            vm = max(0.0, finite_or_none(p_vmax[i]) or 0.0)
            distance_m += d
            moving_ms += m
            if vm > max_speed:
                max_speed = vm
            rest = max(0, step_ms - m)
            if m == 0:
                stopped_ms += step_ms
            else:
                idle_ms += rest
            if i < len(p_a2):
                a2_val = finite_or_none(p_a2[i])
                if a2_val is not None and a2_val >= 0:
                    a2_sum += a2_val
                    moving_s_sum += m / 1000.0
            if i < len(p_alt):
                alt_v = finite_or_none(p_alt[i])
                if alt_v is not None:
                    alt_min = alt_v if alt_min is None else min(alt_min, alt_v)
                    alt_max = alt_v if alt_max is None else max(alt_max, alt_v)
                    if prev_alt is not None:
                        delta = alt_v - prev_alt
                        if delta >= 1.5:
                            elev_gain += delta
                            prev_alt = alt_v
                        elif delta <= -1.5:
                            elev_loss += -delta
                            prev_alt = alt_v
                    else:
                        prev_alt = alt_v
            if include_detail:
                t_rel_s = max(0, int((seg_start - start_time + i * step_ms) / 1000))
                spd_ms = (d / (m / 1000.0)) if m > 0 else 0.0
                speed_series.append({"t": t_rel_s, "v": round(spd_ms, 2), "vmax": round(vm, 2)})
                if i < len(p_alt):
                    av = finite_or_none(p_alt[i])
                    if av is not None:
                        alt_series.append({"t": t_rel_s, "alt": round(av, 1)})

        for ev in events:
            if not isinstance(ev, dict):
                continue
            if ev.get("brake"):
                hard_brakes += 1
            else:
                hard_accels += 1
            if include_detail:
                events_out.append({
                    "brake": bool(ev.get("brake")),
                    "tMs": int(ev.get("tMs") or 0),
                    "peak": round(finite_or_none(ev.get("peak")) or 0.0, 2),
                })

        if obd and isinstance(obd.get("covered"), list) and len(obd["covered"]) > 0:
            cov = obd.get("covered") or []
            rpm = obd.get("rpm") or []
            rpm_mx = obd.get("rpmMax") or []
            fuel = obd.get("fuel") or []
            i_fuel = obd.get("idleFuel") or []
            i_ms = obd.get("idleMs") or []
            cool = obd.get("coolant") or []
            volts = obd.get("volts") or []
            obd_fuel_unit = str(obd.get("fuelUnit") or obd_fuel_unit)
            cs = finite_or_none(obd.get("coolantStart"))
            if cs is not None and obd_coolant_start is None:
                obd_coolant_start = cs
            vs = finite_or_none(obd.get("voltStart"))
            if vs is not None and vs > 0 and obd_volts_start is None:
                obd_volts_start = vs
            if obd.get("hasFuel"):
                obd_has_fuel = True
            if obd.get("mil"):
                obd_mil = True
            for c in (obd.get("codes") or []):
                if isinstance(c, str) and c and c not in obd_codes:
                    obd_codes.append(c)
            for i, c_ms_raw in enumerate(cov):
                c_ms = int(finite_or_none(c_ms_raw) or 0)
                if c_ms <= 0:
                    continue
                obd_covered_ms += c_ms
                rv = finite_or_none(rpm[i]) if i < len(rpm) else None
                if rv is not None and rv > 0:
                    obd_rpm_weighted += rv * c_ms
                    obd_rpm_weight += c_ms
                rmx = finite_or_none(rpm_mx[i]) if i < len(rpm_mx) else None
                if rmx is not None and rmx > obd_rpm_max:
                    obd_rpm_max = rmx
                im = int(finite_or_none(i_ms[i]) or 0) if i < len(i_ms) else 0
                obd_idle_ms += max(0, im)
                fv_used = 0.0
                if obd.get("hasFuel") and i < len(fuel):
                    fv = finite_or_none(fuel[i])
                    if fv is not None and fv > 0:
                        fv_used = fv / 1000.0
                        obd_fuel += fv_used
                        if i < len(p_dist):
                            pd = max(0.0, finite_or_none(p_dist[i]) or 0.0)
                            obd_fuel_dist_m += pd
                if obd.get("hasFuel") and i < len(i_fuel):
                    ifv = finite_or_none(i_fuel[i])
                    if ifv is not None and ifv > 0:
                        obd_idle_fuel += ifv / 1000.0
                cv = finite_or_none(cool[i]) if i < len(cool) else None
                if cv is not None:
                    obd_coolant_max = cv if obd_coolant_max is None else max(obd_coolant_max, cv)
                vv = finite_or_none(volts[i]) if i < len(volts) else None
                if vv is not None and vv > 0:
                    obd_volts_last = vv
                if include_detail:
                    t_rel_s = max(0, int((seg_start - start_time + i * step_ms) / 1000))
                    win_dist = max(0.0, finite_or_none(p_dist[i]) or 0.0) if i < len(p_dist) else 0.0
                    # Instantaneous fuel flow rate (L/h or kg/h) & window economy (km per unit)
                    rate_hr = (fv_used / (c_ms / 3_600_000.0)) if (obd.get("hasFuel") and c_ms > 0 and fv_used >= 0) else None
                    econ_km = (win_dist / 1000.0 / fv_used) if (obd.get("hasFuel") and fv_used > 0.0002 and win_dist >= 20.0) else None
                    if econ_km is not None and econ_km > 60.0:
                        econ_km = 60.0
                    obd_series.append({
                        "t": t_rel_s,
                        "rpm": round(rv) if rv is not None else None,
                        "rpmMax": round(rmx) if rmx is not None else None,
                        "coolant": round(cv, 1) if cv is not None else None,
                        "volts": round(vv, 2) if vv is not None else None,
                        "fuelRate": round(rate_hr, 2) if rate_hr is not None else None,
                        "economy": round(econ_km, 2) if econ_km is not None else None,
                    })

    avg_moving_speed = (distance_m / (moving_ms / 1000.0)) if moving_ms > 0 else 0.0
    # Smoothness/Fluidity estimate (0..100) matching Hejje's calm rms-accel style
    if moving_s_sum > 10:
        rms_a = math.sqrt(max(0.0, a2_sum / moving_s_sum))
        smoothness = max(0, min(100, round(100 - max(0.0, rms_a - 0.35) * 42)))
    else:
        smoothness = 100

    # Mini thumbnail polyline (normalised 0..100 box, north up)
    thumb_pts: list[list[int]] = []
    if all_lat:
        idxs = thin_indices(len(all_lat), 44)
        lats = [all_lat[i] for i in idxs]
        lons = [all_lon[i] for i in idxs]
        lat0 = sum(lats) / len(lats)
        lon_scale = max(0.15, math.cos(math.radians(lat0)))
        xs = [(lo - lons[0]) * lon_scale for lo in lons]
        ys = [la - lats[0] for la in lats]
        min_x, max_x = min(xs), max(xs)
        min_y, max_y = min(ys), max(ys)
        span = max(max_x - min_x, max_y - min_y, 1e-6)
        off_x = (span - (max_x - min_x)) / 2
        off_y = (span - (max_y - min_y)) / 2
        thumb_pts = [
            [round((x - min_x + off_x) / span * 92 + 4), round(96 - (y - min_y + off_y) / span * 92)]
            for x, y in zip(xs, ys)
        ]

    # Stop count: count pauses between segments > 15 min
    stops_count = 0
    for i in range(1, len(segs)):
        gap = int(segs[i].get("start") or 0) - int(segs[i - 1].get("end") or 0)
        if gap >= 15 * 60 * 1000:
            stops_count += 1

    obd_summary = None
    if obd_covered_ms > 0:
        obd_share = min(1.0, obd_covered_ms / obd_total_ms) if obd_total_ms > 0 else 0.0
        # Average economy in km per unit (L or kg) over windows with fuel flow
        econ_km_per_unit = (
            (obd_fuel_dist_m / 1000.0 / obd_fuel)
            if (obd_has_fuel and obd_fuel >= 0.02 and obd_fuel_dist_m >= 200.0)
            else None
        )
        obd_summary = {
            "share": round(obd_share, 3),
            "rpmAvg": round(obd_rpm_weighted / obd_rpm_weight) if obd_rpm_weight > 0 else None,
            "rpmMax": round(obd_rpm_max) if obd_rpm_max > 0 else None,
            "fuel": round(obd_fuel, 3) if obd_has_fuel else None,
            "idleFuel": round(obd_idle_fuel, 3) if obd_has_fuel else None,
            "idleMs": obd_idle_ms,
            "fuelDistM": round(obd_fuel_dist_m, 1) if obd_has_fuel else None,
            "economyKmPerUnit": round(econ_km_per_unit, 2) if econ_km_per_unit is not None else None,
            "fuelUnit": obd_fuel_unit if obd_has_fuel else None,
            "coolantStart": round(obd_coolant_start, 1) if obd_coolant_start is not None else None,
            "coolantMax": round(obd_coolant_max, 1) if obd_coolant_max is not None else None,
            "voltStart": round(obd_volts_start, 2) if obd_volts_start is not None else None,
            "volts": round(obd_volts_last, 2) if obd_volts_last is not None else None,
            "mil": obd_mil,
            "codes": obd_codes,
        }

    vehicle_id_raw = data.get("vehicleId")
    vehicle_id = int(vehicle_id_raw) if isinstance(vehicle_id_raw, (int, float)) else None
    tags = [str(t) for t in (data.get("tags") or []) if isinstance(t, str)]

    summary = {
        "uuid": uuid,
        "startTime": start_time,
        "endTime": end_time,
        "totalMs": total_ms,
        "movingMs": moving_ms,
        "idleMs": idle_ms,
        "stoppedMs": stopped_ms,
        "distanceM": round(distance_m, 1),
        "avgSpeed": round(avg_moving_speed, 2),
        "maxSpeed": round(max_speed, 2),
        "elevGain": round(elev_gain, 1),
        "elevLoss": round(elev_loss, 1),
        "altMin": round(alt_min, 1) if alt_min is not None else None,
        "altMax": round(alt_max, 1) if alt_max is not None else None,
        "hardBrakes": hard_brakes,
        "hardAccels": hard_accels,
        "smoothness": smoothness,
        "stops": stops_count,
        "startPlace": data.get("startPlace") or None,
        "endPlace": data.get("endPlace") or None,
        "note": str(data.get("note") or ""),
        "tags": tags,
        "vehicleId": vehicle_id,
        "passenger": bool(data.get("passenger", False)),
        "driverName": (str(data.get("driverName")).strip() if data.get("driverName") else None) or None,
        "driverDevice": (str(data.get("driverDevice")).strip() if data.get("driverDevice") else None) or None,
        "startLat": round(all_lat[0], 6) if all_lat else None,
        "startLon": round(all_lon[0], 6) if all_lon else None,
        "endLat": round(all_lat[-1], 6) if all_lat else None,
        "endLon": round(all_lon[-1], 6) if all_lon else None,
        "segmentCount": len(segs),
        "thumb": thumb_pts,
        "obd": obd_summary,
    }

    if not include_detail:
        return sanitize_json(summary)

    # Full detail route & charts (downsampled for snappy browser rendering)
    r_idxs = thin_indices(len(all_lat), 420)
    route_pts = [[round(all_lat[i], 6), round(all_lon[i], 6), round(all_v[i], 2)] for i in r_idxs]
    s_idxs = thin_indices(len(speed_series), 260)
    a_idxs = thin_indices(len(alt_series), 220)
    o_idxs = thin_indices(len(obd_series), 240)
    detail = dict(summary)
    detail.update({
        "route": route_pts,
        "speedChart": [speed_series[i] for i in s_idxs],
        "altChart": [alt_series[i] for i in a_idxs],
        "obdChart": [obd_series[i] for i in o_idxs],
        "events": events_out[:120],
    })
    return sanitize_json(detail)


class ServerConfig:
    """Persisted server settings in <data_dir>/config.json."""

    def __init__(
        self,
        data_dir: Path,
        env_token: str | None = None,
        env_name: str | None = None,
        env_units: str | None = None,
    ) -> None:
        self.path = data_dir / "config.json"
        self.legacy_token_path = data_dir / "token.txt"
        data_dir.mkdir(parents=True, exist_ok=True)
        self._lock = threading.RLock()

        saved: dict[str, Any] = {}
        if self.path.is_file():
            try:
                loaded = json.loads(self.path.read_text(encoding="utf-8"))
                if isinstance(loaded, dict):
                    saved = loaded
            except Exception:
                saved = {}

        legacy_token = ""
        if self.legacy_token_path.is_file():
            legacy_token = self.legacy_token_path.read_text(encoding="utf-8").strip()

        token = (env_token or "").strip() or str(saved.get("token") or "").strip() or legacy_token
        initialized = bool(saved.get("initialized")) or bool((env_token or "").strip()) or bool(legacy_token)

        units = (env_units or str(saved.get("units") or "km")).strip().lower()
        if units not in ("km", "mi"):
            units = "km"

        server_name = (env_name or "").strip() or str(saved.get("serverName") or "").strip() or "Hejje Homelab"
        allow_new_devices = bool(saved.get("allowNewDevices", True))
        default_driver = str(saved.get("defaultDriver") or "").strip()

        self.initialized: bool = initialized and bool(token)
        self.token: str = token
        self.server_name: str = server_name
        self.units: str = units
        self.allow_new_devices: bool = allow_new_devices
        self.default_driver: str = default_driver

        if self.initialized and not self.path.is_file():
            self._save()

    def _save(self) -> None:
        payload = {
            "initialized": self.initialized,
            "serverName": self.server_name,
            "token": self.token,
            "units": self.units,
            "allowNewDevices": self.allow_new_devices,
            "defaultDriver": self.default_driver,
        }
        tmp = self.path.with_suffix(".tmp")
        tmp.write_text(json.dumps(payload, indent=2) + "\n", encoding="utf-8")
        try:
            os.chmod(tmp, 0o600)
        except OSError:
            pass
        os.replace(tmp, self.path)
        try:
            os.chmod(self.path, 0o600)
        except OSError:
            pass

    def public(self) -> dict[str, Any]:
        return {
            "initialized": self.initialized,
            "serverName": self.server_name,
            "units": self.units,
            "allowNewDevices": self.allow_new_devices,
            "defaultDriver": self.default_driver,
        }

    def initialize(
        self,
        server_name: str,
        token: str,
        units: str = "km",
        allow_new_devices: bool = True,
        default_driver: str = "",
    ) -> None:
        with self._lock:
            if self.initialized:
                raise PermissionError("Server is already initialized")
            clean_token = token.strip()
            if len(clean_token) < 8:
                raise ValueError("Access token must be at least 8 characters")
            clean_units = units.strip().lower()
            if clean_units not in ("km", "mi"):
                clean_units = "km"
            self.server_name = server_name.strip()[:80] or "Hejje Homelab"
            self.token = clean_token
            self.units = clean_units
            self.allow_new_devices = bool(allow_new_devices)
            self.default_driver = default_driver.strip()[:80]
            self.initialized = True
            self._save()

    def update(
        self,
        server_name: str | None = None,
        units: str | None = None,
        allow_new_devices: bool | None = None,
        default_driver: str | None = None,
        new_token: str | None = None,
    ) -> None:
        with self._lock:
            if server_name is not None:
                self.server_name = server_name.strip()[:80] or "Hejje Homelab"
            if units is not None and units.strip().lower() in ("km", "mi"):
                self.units = units.strip().lower()
            if allow_new_devices is not None:
                self.allow_new_devices = bool(allow_new_devices)
            if default_driver is not None:
                self.default_driver = default_driver.strip()[:80]
            if new_token is not None and new_token.strip():
                clean = new_token.strip()
                if len(clean) < 8:
                    raise ValueError("Access token must be at least 8 characters")
                self.token = clean
            self._save()

    def verify_token(self, candidate: str | None) -> bool:
        with self._lock:
            if not self.initialized or not self.token or not candidate:
                return False
            return hmac.compare_digest(candidate.encode("utf-8"), self.token.encode("utf-8"))


class HomelabStore:
    """Thread-safe SQLite + filesystem store for Hejje sync files, devices and trip index."""

    def __init__(self, data_dir: Path, config: ServerConfig) -> None:
        self.data_dir = Path(data_dir)
        self.files_dir = self.data_dir / "files"
        self.trips_dir = self.files_dir / "trips"
        self.db_path = self.data_dir / "hejje-homelab.db"
        self.config = config
        self._lock = threading.RLock()
        self._live: dict[str, dict[str, Any]] = {}

        self.data_dir.mkdir(parents=True, exist_ok=True)
        self.trips_dir.mkdir(parents=True, exist_ok=True)

        self._conn = sqlite3.connect(str(self.db_path), check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        with self._lock:
            self._conn.execute("PRAGMA journal_mode=WAL")
            self._conn.execute("PRAGMA synchronous=NORMAL")
            self._init_schema()
            self._reconcile_disk()

    def _init_schema(self) -> None:
        self._conn.executescript(
            """
            CREATE TABLE IF NOT EXISTS files (
                path TEXT PRIMARY KEY,
                sha TEXT NOT NULL,
                size INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                device_id TEXT,
                device_name TEXT
            );

            CREATE TABLE IF NOT EXISTS devices (
                device_id TEXT PRIMARY KEY,
                device_name TEXT NOT NULL,
                driver_name TEXT,
                last_seen INTEGER NOT NULL,
                last_sync INTEGER NOT NULL DEFAULT 0,
                app_version TEXT,
                trip_count INTEGER NOT NULL DEFAULT 0
            );

            CREATE TABLE IF NOT EXISTS events (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                at INTEGER NOT NULL,
                device_id TEXT,
                device_name TEXT,
                action TEXT NOT NULL,
                detail TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS trip_index (
                path TEXT PRIMARY KEY,
                sha TEXT NOT NULL,
                uuid TEXT NOT NULL,
                start_time INTEGER NOT NULL,
                vehicle_id INTEGER,
                driver_name TEXT,
                driver_device TEXT,
                summary_json TEXT NOT NULL
            );

            CREATE TABLE IF NOT EXISTS tracker_points (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                device_id TEXT NOT NULL,
                device_name TEXT,
                driver_name TEXT,
                vehicle_id INTEGER,
                t INTEGER NOT NULL,
                lat REAL NOT NULL,
                lon REAL NOT NULL,
                alt REAL,
                speed REAL,
                acc REAL,
                UNIQUE(device_id, t)
            );
            CREATE INDEX IF NOT EXISTS idx_tracker_device_t ON tracker_points(device_id, t);

            CREATE TABLE IF NOT EXISTS fuel_logs (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                vehicle_id INTEGER NOT NULL,
                at INTEGER NOT NULL,
                odometer_km REAL,
                liters REAL NOT NULL,
                price_total REAL,
                currency TEXT NOT NULL DEFAULT 'INR',
                full_tank INTEGER NOT NULL DEFAULT 1,
                station TEXT,
                note TEXT,
                driver_name TEXT
            );
            CREATE INDEX IF NOT EXISTS idx_fuel_vehicle_at ON fuel_logs(vehicle_id, at);
            """
        )
        # Upgrade older DBs created before driver_name column existed.
        cols = {r["name"] for r in self._conn.execute("PRAGMA table_info(devices)").fetchall()}
        if "driver_name" not in cols:
            self._conn.execute("ALTER TABLE devices ADD COLUMN driver_name TEXT")
        self._conn.commit()

    def _disk_path(self, rel_path: str) -> Path:
        if not is_valid_sync_path(rel_path):
            raise ValueError(f"Invalid sync path: {rel_path!r}")
        resolved = (self.files_dir / rel_path).resolve()
        root = self.files_dir.resolve()
        if not str(resolved).startswith(str(root) + os.sep):
            raise ValueError(f"Path escapes storage root: {rel_path!r}")
        return resolved

    def _index_trip(self, rel_path: str, sha: str, raw: bytes, fallback_device: str | None = None, fallback_driver: str | None = None) -> None:
        if not rel_path.startswith(TRIPS_DIR):
            return
        parsed = _compute_trip_data(raw, include_detail=False)
        if not parsed:
            return
        if not parsed.get("driverName") and fallback_driver:
            parsed["driverName"] = fallback_driver
        if not parsed.get("driverDevice") and fallback_device and fallback_device != "disk":
            parsed["driverDevice"] = fallback_device
        self._conn.execute(
            "INSERT OR REPLACE INTO trip_index(path, sha, uuid, start_time, vehicle_id, driver_name, driver_device, summary_json) "
            "VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            (
                rel_path,
                sha,
                parsed["uuid"],
                int(parsed["startTime"]),
                parsed["vehicleId"],
                parsed["driverName"],
                parsed["driverDevice"],
                json.dumps(parsed),
            ),
        )

    def _reconcile_disk(self) -> None:
        indexed = {
            row["path"]: row["sha"]
            for row in self._conn.execute("SELECT path, sha FROM files").fetchall()
        }
        trip_indexed = {
            row["path"]: row["sha"]
            for row in self._conn.execute("SELECT path, sha FROM trip_index").fetchall()
        }
        on_disk: set[str] = set()
        meta = self.files_dir / META_FILE
        if meta.is_file():
            on_disk.add(META_FILE)
        if self.trips_dir.is_dir():
            for entry in self.trips_dir.iterdir():
                if entry.is_file():
                    rel = f"{TRIPS_DIR}{entry.name}"
                    if is_valid_sync_path(rel):
                        on_disk.add(rel)

        changed = False
        for rel in sorted(on_disk):
            disk = self.files_dir / rel
            raw: bytes | None = None
            sha = indexed.get(rel)
            if rel not in indexed:
                raw = disk.read_bytes()
                sha = blob_sha(raw)
                self._conn.execute(
                    "INSERT OR REPLACE INTO files(path, sha, size, updated_at, device_id, device_name) "
                    "VALUES (?, ?, ?, ?, ?, ?)",
                    (rel, sha, len(raw), int(disk.stat().st_mtime * 1000), None, "disk"),
                )
                changed = True
            if rel.startswith(TRIPS_DIR) and trip_indexed.get(rel) != sha:
                if raw is None:
                    raw = disk.read_bytes()
                self._index_trip(rel, sha or blob_sha(raw), raw)
                changed = True

        for rel in list(indexed.keys()):
            if rel not in on_disk:
                self._conn.execute("DELETE FROM files WHERE path = ?", (rel,))
                self._conn.execute("DELETE FROM trip_index WHERE path = ?", (rel,))
                changed = True
        if changed:
            self._conn.commit()

    def close(self) -> None:
        with self._lock:
            self._conn.close()

    def verify_token(self, candidate: str | None) -> bool:
        return self.config.verify_token(candidate)

    def can_accept_device(self, device_id: str | None) -> bool:
        if self.config.allow_new_devices or not device_id:
            return True
        with self._lock:
            row = self._conn.execute("SELECT 1 FROM devices WHERE device_id = ?", (device_id.strip()[:128],)).fetchone()
            return row is not None

    def touch_device(
        self,
        device_id: str | None,
        device_name: str | None,
        driver_name: str | None = None,
        app_version: str | None = None,
        trip_count: int | None = None,
        mark_sync: bool = False,
    ) -> None:
        if not device_id:
            return
        clean_id = device_id.strip()[:128]
        if not clean_id:
            return
        clean_name = (device_name or "Phone").strip()[:80] or "Phone"
        clean_driver = (driver_name or "").strip()[:80] or None
        clean_ver = (app_version or "").strip()[:40] or None
        ts = now_ms()
        with self._lock:
            row = self._conn.execute(
                "SELECT driver_name, last_sync, app_version, trip_count FROM devices WHERE device_id = ?",
                (clean_id,),
            ).fetchone()
            last_sync = ts if mark_sync else (row["last_sync"] if row else 0)
            drv = clean_driver if clean_driver is not None else (row["driver_name"] if row else None)
            ver = clean_ver if clean_ver is not None else (row["app_version"] if row else None)
            trips = trip_count if (trip_count is not None and trip_count >= 0) else (row["trip_count"] if row else 0)
            self._conn.execute(
                "INSERT INTO devices(device_id, device_name, driver_name, last_seen, last_sync, app_version, trip_count) "
                "VALUES (?, ?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(device_id) DO UPDATE SET "
                "device_name = excluded.device_name, "
                "driver_name = excluded.driver_name, "
                "last_seen = excluded.last_seen, "
                "last_sync = excluded.last_sync, "
                "app_version = excluded.app_version, "
                "trip_count = excluded.trip_count",
                (clean_id, clean_name, drv, ts, last_sync, ver, trips),
            )
            self._conn.commit()

    def _log_event(self, device_id: str | None, device_name: str | None, action: str, detail: str) -> None:
        self._conn.execute(
            "INSERT INTO events(at, device_id, device_name, action, detail) VALUES (?, ?, ?, ?, ?)",
            (now_ms(), device_id, device_name or "Device", action, detail[:240]),
        )
        self._conn.execute(
            "DELETE FROM events WHERE id NOT IN (SELECT id FROM events ORDER BY id DESC LIMIT ?)",
            (MAX_EVENTS,),
        )

    def put_file(
        self,
        rel_path: str,
        data: bytes,
        device_id: str | None = None,
        device_name: str | None = None,
        driver_name: str | None = None,
        expected_sha: str | None = None,
        record_event: bool = True,
    ) -> dict[str, Any]:
        if len(data) > MAX_FILE_BYTES:
            raise OverflowError(f"File exceeds {MAX_FILE_BYTES} bytes")
        target = self._disk_path(rel_path)
        sha = blob_sha(data)
        if expected_sha and expected_sha != sha:
            raise ValueError(f"SHA mismatch: expected {expected_sha}, got {sha}")

        ts = now_ms()
        with self._lock:
            existing = self._conn.execute("SELECT sha FROM files WHERE path = ?", (rel_path,)).fetchone()
            target.parent.mkdir(parents=True, exist_ok=True)
            tmp = target.with_suffix(target.suffix + f".{secrets.token_hex(4)}.tmp")
            try:
                tmp.write_bytes(data)
                os.replace(tmp, target)
            finally:
                if tmp.exists():
                    try:
                        tmp.unlink()
                    except OSError:
                        pass

            self._conn.execute(
                "INSERT INTO files(path, sha, size, updated_at, device_id, device_name) "
                "VALUES (?, ?, ?, ?, ?, ?) "
                "ON CONFLICT(path) DO UPDATE SET "
                "sha = excluded.sha, size = excluded.size, updated_at = excluded.updated_at, "
                "device_id = excluded.device_id, device_name = excluded.device_name",
                (rel_path, sha, len(data), ts, device_id, device_name),
            )
            self._index_trip(rel_path, sha, data, fallback_device=device_name, fallback_driver=driver_name)
            if record_event:
                action = "add" if existing is None else ("update" if existing["sha"] != sha else "touch")
                if action != "touch":
                    self._log_event(device_id, driver_name or device_name, action, rel_path)
            self._conn.commit()
        return {"path": rel_path, "sha": sha, "size": len(data), "updatedAt": ts}

    def get_file(self, rel_path: str) -> tuple[bytes, dict[str, Any]] | None:
        target = self._disk_path(rel_path)
        with self._lock:
            row = self._conn.execute("SELECT * FROM files WHERE path = ?", (rel_path,)).fetchone()
            if row is None or not target.is_file():
                return None
            return target.read_bytes(), {
                "path": row["path"],
                "sha": row["sha"],
                "size": row["size"],
                "updatedAt": row["updated_at"],
                "deviceId": row["device_id"],
                "deviceName": row["device_name"],
            }

    def delete_file(
        self,
        rel_path: str,
        device_id: str | None = None,
        device_name: str | None = None,
        record_event: bool = True,
    ) -> bool:
        target = self._disk_path(rel_path)
        with self._lock:
            row = self._conn.execute("SELECT path FROM files WHERE path = ?", (rel_path,)).fetchone()
            existed = row is not None or target.is_file()
            if target.is_file():
                target.unlink()
            self._conn.execute("DELETE FROM files WHERE path = ?", (rel_path,))
            self._conn.execute("DELETE FROM trip_index WHERE path = ?", (rel_path,))
            if existed and record_event:
                self._log_event(device_id, device_name, "delete", rel_path)
            self._conn.commit()
            return existed

    def apply_batch(
        self,
        uploads: list[dict[str, Any]],
        deletes: list[str],
        device_id: str | None = None,
        device_name: str | None = None,
        driver_name: str | None = None,
    ) -> dict[str, Any]:
        uploaded: list[dict[str, Any]] = []
        deleted: list[str] = []
        added_count = 0
        updated_count = 0

        decoded_uploads: list[tuple[str, bytes, str | None]] = []
        for item in uploads:
            if not isinstance(item, dict):
                raise ValueError("Each upload entry must be an object")
            path = str(item.get("path", ""))
            if not is_valid_sync_path(path):
                raise ValueError(f"Invalid upload path: {path!r}")
            content_b64 = item.get("content")
            if not isinstance(content_b64, str):
                raise ValueError(f"Missing base64 content for {path!r}")
            try:
                raw = base64.b64decode(content_b64, validate=True)
            except Exception as exc:
                raise ValueError(f"Invalid base64 for {path!r}") from exc
            if len(raw) > MAX_FILE_BYTES:
                raise OverflowError(f"File {path!r} exceeds {MAX_FILE_BYTES} bytes")
            exp_sha = item.get("sha")
            if exp_sha is not None and not isinstance(exp_sha, str):
                raise ValueError(f"Invalid sha for {path!r}")
            if exp_sha and blob_sha(raw) != exp_sha:
                raise ValueError(f"SHA mismatch for {path!r}")
            decoded_uploads.append((path, raw, exp_sha))

        for path in deletes:
            if not isinstance(path, str) or not is_valid_sync_path(path):
                raise ValueError(f"Invalid delete path: {path!r}")

        with self._lock:
            for path, raw, exp_sha in decoded_uploads:
                existed = self._conn.execute("SELECT sha FROM files WHERE path = ?", (path,)).fetchone()
                info = self.put_file(
                    path,
                    raw,
                    device_id=device_id,
                    device_name=device_name,
                    driver_name=driver_name,
                    expected_sha=exp_sha,
                    record_event=False,
                )
                uploaded.append(info)
                if existed is None:
                    added_count += 1
                elif existed["sha"] != info["sha"]:
                    updated_count += 1

            for path in deletes:
                if self.delete_file(path, device_id=device_id, device_name=device_name, record_event=False):
                    deleted.append(path)

            if added_count or updated_count or deleted:
                parts = []
                if added_count:
                    parts.append(f"{added_count} added")
                if updated_count:
                    parts.append(f"{updated_count} updated")
                if deleted:
                    parts.append(f"{len(deleted)} deleted")
                self._log_event(device_id, driver_name or device_name, "sync", ", ".join(parts))
                self._conn.commit()

        return {
            "uploaded": uploaded,
            "deleted": deleted,
            "manifest": self.manifest(),
        }

    def update_live(self, device_id: str, payload: dict[str, Any]) -> dict[str, Any]:
        """Store or clear an in-memory live telemetry snapshot for an active drive."""
        clean_id = device_id.strip()[:128]
        if not clean_id:
            raise ValueError("Missing deviceId")
        with self._lock:
            self._prune_live()
            if not payload.get("active", True):
                self._live.pop(clean_id, None)
                return {"ok": True, "active": False, "live": self.get_live()}
            obd_in = payload.get("obd")
            obd_out = None
            if isinstance(obd_in, dict):
                obd_out = {
                    "status": str(obd_in.get("status") or ""),
                    "rpm": finite_or_none(obd_in.get("rpm")),
                    "coolant": finite_or_none(obd_in.get("coolant")),
                    "volts": finite_or_none(obd_in.get("volts")),
                    "fuelRate": finite_or_none(obd_in.get("fuelRate")),
                    "economyKmPerUnit": finite_or_none(obd_in.get("economyKmPerUnit")),
                    "tripFuel": finite_or_none(obd_in.get("tripFuel")),
                    "tripEconomyKmPerUnit": finite_or_none(obd_in.get("tripEconomyKmPerUnit")),
                    "tripIdleMs": int(finite_or_none(obd_in.get("tripIdleMs")) or 0),
                    "fuelUnit": str(obd_in.get("fuelUnit") or "L")[:8],
                    "mil": bool(obd_in.get("mil", False)),
                }
            meta = self._meta()
            v_map = {v["id"]: v for v in meta["vehicles"]}
            vid_raw = payload.get("vehicleId")
            vid = int(vid_raw) if isinstance(vid_raw, (int, float)) else None
            v_info = v_map.get(vid) if vid is not None else None
            entry = {
                "deviceId": clean_id,
                "deviceName": str(payload.get("deviceName") or "Phone").strip()[:80],
                "driverName": str(payload.get("driverName") or "").strip()[:80],
                "vehicleId": vid,
                "vehicleName": str(payload.get("vehicleName") or (v_info or {}).get("name") or "").strip()[:80],
                "vehicleKind": str(payload.get("vehicleKind") or (v_info or {}).get("kind") or "CAR").upper(),
                "passenger": bool(payload.get("passenger", False)),
                "startedAt": int(finite_or_none(payload.get("startedAt")) or now_ms()),
                "updatedAt": now_ms(),
                "distanceM": round(max(0.0, finite_or_none(payload.get("distanceM")) or 0.0), 1),
                "speedMs": round(max(0.0, finite_or_none(payload.get("speedMs")) or 0.0), 2),
                "lat": finite_or_none(payload.get("lat")),
                "lon": finite_or_none(payload.get("lon")),
                "obd": obd_out,
            }
            self._live[clean_id] = sanitize_json(entry)
            return {"ok": True, "active": True, "live": self.get_live()}

    def _prune_live(self) -> None:
        cutoff = now_ms() - LIVE_TTL_MS
        for k in [k for k, v in self._live.items() if int(v.get("updatedAt") or 0) < cutoff]:
            self._live.pop(k, None)

    def _is_duplicate_window(self, start_ms: int, end_ms: int) -> bool:
        rows = self._conn.execute("SELECT summary_json FROM trip_index").fetchall()
        for r in rows:
            try:
                t = json.loads(r["summary_json"])
                ks = int(t.get("startTime") or 0)
                ke = int(t.get("endTime") or 0)
            except Exception:
                continue
            overlap = min(ke, end_ms) - max(ks, start_ms)
            shorter = max(1, min(ke - ks, end_ms - start_ms))
            if overlap > 0.5 * shorter:
                return True
        return False

    def import_gpx(
        self,
        xml_bytes: bytes,
        driver_name: str | None = None,
        driver_device: str | None = None,
        vehicle_id: int | None = None,
        tags: list[str] | None = None,
        note: str = "",
        device_id: str | None = None,
    ) -> dict[str, Any]:
        """Import GPX XML (from iPhone, Android, or web UI) as native Hejje trips."""
        track_lists = parse_gpx_tracks(xml_bytes)
        if not track_lists:
            raise ValueError("No valid GPX track points found")
        added: list[str] = []
        duplicates = 0
        failed = 0
        with self._lock:
            for pts in track_lists:
                built = build_backup_trip_gz(
                    pts,
                    note=note,
                    tags=tags,
                    vehicle_id=vehicle_id,
                    driver_name=driver_name,
                    driver_device=driver_device,
                )
                if built is None:
                    failed += 1
                    continue
                uid, raw, s_ms, e_ms, _dist = built
                if self._is_duplicate_window(s_ms, e_ms):
                    duplicates += 1
                    continue
                self.put_file(
                    f"{TRIPS_DIR}{uid}.json.gz",
                    raw,
                    device_id=device_id,
                    device_name=driver_device or "GPX Import",
                    driver_name=driver_name,
                    record_event=False,
                )
                added.append(uid)
            if added:
                self._log_event(device_id, driver_name or driver_device or "GPX Import", "import", f"{len(added)} GPX trip(s)")
                self._conn.commit()
        return {"ok": True, "added": len(added), "duplicates": duplicates, "failed": failed, "uuids": added}

    def ingest_owntracks(
        self,
        payload: dict[str, Any],
        device_id: str,
        device_name: str | None = None,
        driver_name: str | None = None,
        vehicle_id: int | None = None,
    ) -> dict[str, Any]:
        """Accept OwnTracks HTTP location/cmd payloads (supports offline batch replay on iOS & Android)."""
        clean_id = device_id.strip()[:128] or "owntracks"
        msg_type = str(payload.get("_type") or "").lower()
        if msg_type == "cmd" and str(payload.get("action") or "").lower() == "finalize":
            saved = self.finalize_tracker_device(clean_id)
            return {"ok": True, "finalized": saved}

        if msg_type != "location":
            return {"ok": True, "ignored": msg_type or "unknown"}

        try:
            lat = float(payload["lat"])
            lon = float(payload["lon"])
            tst_s = int(payload["tst"])
        except (KeyError, TypeError, ValueError) as exc:
            raise ValueError("OwnTracks location requires lat, lon, and tst") from exc
        if not (math.isfinite(lat) and math.isfinite(lon) and -90 <= lat <= 90 and -180 <= lon <= 180):
            raise ValueError("Invalid coordinates")

        t_ms = tst_s * 1000
        alt = finite_or_none(payload.get("alt"))
        # OwnTracks 'vel' is km/h
        vel_kmh = finite_or_none(payload.get("vel"))
        speed_ms = (vel_kmh / 3.6) if (vel_kmh is not None and vel_kmh >= 0) else None
        acc = finite_or_none(payload.get("acc"))
        clean_dev = (device_name or str(payload.get("tid") or clean_id)).strip()[:80]
        clean_drv = (driver_name or "").strip()[:80] or None

        finalized: list[str] = []
        with self._lock:
            # If the new point arrives > TRACKER_GAP_MS after the latest buffered point, finalize the previous drive first.
            last_row = self._conn.execute(
                "SELECT MAX(t) AS max_t FROM tracker_points WHERE device_id = ?",
                (clean_id,),
            ).fetchone()
            last_t = int(last_row["max_t"]) if (last_row and last_row["max_t"] is not None) else None
            if last_t is not None and (t_ms - last_t) > TRACKER_GAP_MS:
                finalized = self.finalize_tracker_device(clean_id)

            self._conn.execute(
                "INSERT OR IGNORE INTO tracker_points(device_id, device_name, driver_name, vehicle_id, t, lat, lon, alt, speed, acc) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (clean_id, clean_dev, clean_drv, vehicle_id, t_ms, lat, lon, alt, speed_ms, acc),
            )
            self._conn.commit()
            rows = self._conn.execute(
                "SELECT t, lat, lon, speed FROM tracker_points WHERE device_id = ? ORDER BY t ASC",
                (clean_id,),
            ).fetchall()

        # Update live view when point is recent (< 2 min old) so offline replays don't flash as "live"
        if abs(now_ms() - t_ms) < 120_000 and rows:
            dist_m = 0.0
            for i in range(1, len(rows)):
                dist_m += _haversine_m(rows[i - 1]["lat"], rows[i - 1]["lon"], rows[i]["lat"], rows[i]["lon"])
            self.update_live(clean_id, {
                "active": True,
                "deviceId": clean_id,
                "deviceName": clean_dev,
                "driverName": clean_drv or "",
                "vehicleId": vehicle_id,
                "startedAt": int(rows[0]["t"]),
                "distanceM": dist_m,
                "speedMs": speed_ms or 0.0,
                "lat": lat,
                "lon": lon,
            })

        return {"ok": True, "buffered": len(rows), "finalized": finalized}

    def finalize_tracker_device(self, device_id: str) -> list[str]:
        """Convert buffered OwnTracks points for device_id into Hejje trip file(s), splitting on >15 min gaps."""
        saved: list[str] = []
        with self._lock:
            rows = self._conn.execute(
                "SELECT device_name, driver_name, vehicle_id, t, lat, lon, alt, speed "
                "FROM tracker_points WHERE device_id = ? ORDER BY t ASC",
                (device_id,),
            ).fetchall()
            if not rows:
                return []
            self._conn.execute("DELETE FROM tracker_points WHERE device_id = ?", (device_id,))
            self._conn.commit()

            groups: list[list[sqlite3.Row]] = [[rows[0]]]
            for r in rows[1:]:
                if int(r["t"]) - int(groups[-1][-1]["t"]) > TRACKER_GAP_MS:
                    groups.append([r])
                else:
                    groups[-1].append(r)

            for grp in groups:
                if len(grp) < 2:
                    continue
                pts = [{"t": r["t"], "lat": r["lat"], "lon": r["lon"], "alt": r["alt"], "speed": r["speed"]} for r in grp]
                dev_name = grp[-1]["device_name"] or device_id
                drv_name = grp[-1]["driver_name"]
                vid = grp[-1]["vehicle_id"]
                built = build_backup_trip_gz(
                    pts,
                    driver_name=drv_name,
                    driver_device=dev_name,
                    vehicle_id=vid,
                    tags=["OwnTracks"],
                )
                if built is None:
                    continue
                uid, raw, s_ms, e_ms, dist_m = built
                if dist_m < 100.0 or self._is_duplicate_window(s_ms, e_ms):
                    continue
                self.put_file(
                    f"{TRIPS_DIR}{uid}.json.gz",
                    raw,
                    device_id=device_id,
                    device_name=dev_name,
                    driver_name=drv_name,
                    record_event=False,
                )
                saved.append(uid)

            if saved:
                dev_label = rows[-1]["driver_name"] or rows[-1]["device_name"] or device_id
                self._log_event(device_id, dev_label, "import", f"{len(saved)} OwnTracks trip(s)")
                self._conn.commit()
            self._live.pop(device_id, None)
        return saved

    def sweep_idle_trackers(self) -> list[str]:
        """Auto-finalize any OwnTracks device whose latest buffered point is older than TRACKER_GAP_MS."""
        cutoff = now_ms() - TRACKER_GAP_MS
        finalized: list[str] = []
        with self._lock:
            rows = self._conn.execute(
                "SELECT device_id, MAX(t) AS max_t FROM tracker_points GROUP BY device_id HAVING max_t < ?",
                (cutoff,),
            ).fetchall()
            ids = [r["device_id"] for r in rows]
        for did in ids:
            finalized.extend(self.finalize_tracker_device(did))
        return finalized

    def get_live(self) -> list[dict[str, Any]]:
        self.sweep_idle_trackers()
        with self._lock:
            self._prune_live()
            return sorted(self._live.values(), key=lambda x: int(x.get("updatedAt") or 0), reverse=True)

    # ---- Fuel fill-up log (tank-to-tank real-world mileage) ----

    def add_fuel_log(self, payload: dict[str, Any]) -> dict[str, Any]:
        liters = finite_or_none(payload.get("liters"))
        if liters is None or liters <= 0:
            raise ValueError("Fuel amount must be greater than 0")
        vid_raw = payload.get("vehicleId", 1)
        try:
            vehicle_id = int(vid_raw)
        except (TypeError, ValueError) as exc:
            raise ValueError("Invalid vehicleId") from exc
        at_raw = payload.get("at")
        at_ms = int(at_raw) if isinstance(at_raw, (int, float)) else (_parse_iso_ms(str(at_raw)) if at_raw else None)
        if not at_ms:
            at_ms = now_ms()
        odom = finite_or_none(payload.get("odometerKm"))
        if odom is not None and odom < 0:
            raise ValueError("Odometer cannot be negative")
        price_total = finite_or_none(payload.get("priceTotal"))
        if price_total is not None and price_total < 0:
            raise ValueError("Price cannot be negative")
        currency = str(payload.get("currency") or "INR").strip().upper()[:8] or "INR"
        full_tank = 1 if payload.get("fullTank", True) else 0
        station = str(payload.get("station") or "").strip()[:120] or None
        note = str(payload.get("note") or "").strip()[:240] or None
        driver_name = str(payload.get("driverName") or "").strip()[:80] or None

        with self._lock:
            cur = self._conn.execute(
                "INSERT INTO fuel_logs(vehicle_id, at, odometer_km, liters, price_total, currency, full_tank, station, note, driver_name) "
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                (vehicle_id, at_ms, odom, round(liters, 3), round(price_total, 2) if price_total is not None else None, currency, full_tank, station, note, driver_name),
            )
            row_id = int(cur.lastrowid)
            self._log_event(None, driver_name or "Fuel log", "fuel", f"{liters:.2f} L/kg (vehicle {vehicle_id})")
            self._conn.commit()
        return {"ok": True, "id": row_id}

    def delete_fuel_log(self, entry_id: int) -> bool:
        with self._lock:
            cur = self._conn.execute("DELETE FROM fuel_logs WHERE id = ?", (entry_id,))
            self._conn.commit()
            return cur.rowcount > 0

    def list_fuel_logs(self, vehicle_id: int | None = None) -> dict[str, Any]:
        """Return fuel fill-ups with accurate tank-to-tank mileage computed between full-tank stops."""
        with self._lock:
            meta = self._meta()
            v_map = {v["id"]: (v.get("name") or v.get("kind", "CAR").title()) for v in meta["vehicles"]}
            if vehicle_id is not None:
                rows = self._conn.execute(
                    "SELECT * FROM fuel_logs WHERE vehicle_id = ? ORDER BY at ASC, id ASC", (vehicle_id,)
                ).fetchall()
            else:
                rows = self._conn.execute(
                    "SELECT * FROM fuel_logs ORDER BY vehicle_id ASC, at ASC, id ASC"
                ).fetchall()

        # Group by vehicle and sort chronologically / by odometer for accurate tank-to-tank math
        by_v: dict[int, list[dict[str, Any]]] = {}
        for r in rows:
            entry = {
                "id": int(r["id"]),
                "vehicleId": int(r["vehicle_id"]),
                "vehicleName": v_map.get(int(r["vehicle_id"]), f"Vehicle {r['vehicle_id']}"),
                "at": int(r["at"]),
                "odometerKm": finite_or_none(r["odometer_km"]),
                "liters": round(float(r["liters"]), 3),
                "priceTotal": round(float(r["price_total"]), 2) if r["price_total"] is not None else None,
                "currency": str(r["currency"] or "INR"),
                "fullTank": bool(r["full_tank"]),
                "station": r["station"] or "",
                "note": r["note"] or "",
                "driverName": r["driver_name"] or "",
                "distanceKm": None,
                "mileageKmPerL": None,
                "costPerKm": None,
            }
            by_v.setdefault(entry["vehicleId"], []).append(entry)

        all_entries: list[dict[str, Any]] = []
        total_liters = 0.0
        total_cost = 0.0
        tracked_dist_km = 0.0
        tracked_liters = 0.0
        tracked_cost = 0.0
        currency = "INR"
        by_vehicle_stats: dict[str, dict[str, Any]] = {}

        for vid, items in by_v.items():
            items.sort(key=lambda e: (e["odometerKm"] if e["odometerKm"] is not None else float("inf"), e["at"], e["id"]))
            prev_full_odom: float | None = None
            pending_liters = 0.0
            pending_cost = 0.0
            v_liters = 0.0
            v_cost = 0.0
            v_dist = 0.0
            v_tracked_l = 0.0
            v_tracked_c = 0.0
            for e in items:
                currency = e["currency"]
                v_liters += e["liters"]
                total_liters += e["liters"]
                if e["priceTotal"] is not None:
                    v_cost += e["priceTotal"]
                    total_cost += e["priceTotal"]
                if prev_full_odom is not None:
                    pending_liters += e["liters"]
                    if e["priceTotal"] is not None:
                        pending_cost += e["priceTotal"]
                if e["fullTank"] and e["odometerKm"] is not None:
                    if prev_full_odom is not None and e["odometerKm"] > prev_full_odom and pending_liters > 0:
                        dist = e["odometerKm"] - prev_full_odom
                        e["distanceKm"] = round(dist, 1)
                        e["mileageKmPerL"] = round(dist / pending_liters, 2)
                        if pending_cost > 0:
                            e["costPerKm"] = round(pending_cost / dist, 2)
                        v_dist += dist
                        v_tracked_l += pending_liters
                        v_tracked_c += pending_cost
                        tracked_dist_km += dist
                        tracked_liters += pending_liters
                        tracked_cost += pending_cost
                    prev_full_odom = e["odometerKm"]
                    pending_liters = 0.0
                    pending_cost = 0.0
                all_entries.append(e)

            by_vehicle_stats[str(vid)] = {
                "vehicleId": vid,
                "vehicleName": v_map.get(vid, f"Vehicle {vid}"),
                "fills": len(items),
                "totalLiters": round(v_liters, 2),
                "totalCost": round(v_cost, 2),
                "avgKmPerL": round(v_dist / v_tracked_l, 2) if (v_dist > 0 and v_tracked_l > 0) else None,
                "costPerKm": round(v_tracked_c / v_dist, 2) if (v_dist > 0 and v_tracked_c > 0) else None,
            }

        all_entries.sort(key=lambda e: (e["at"], e["id"]), reverse=True)
        return {
            "entries": all_entries,
            "stats": {
                "fills": len(all_entries),
                "totalLiters": round(total_liters, 2),
                "totalCost": round(total_cost, 2),
                "avgKmPerL": round(tracked_dist_km / tracked_liters, 2) if (tracked_dist_km > 0 and tracked_liters > 0) else None,
                "costPerKm": round(tracked_cost / tracked_dist_km, 2) if (tracked_dist_km > 0 and tracked_cost > 0) else None,
                "currency": currency,
                "byVehicle": by_vehicle_stats,
            },
        }

    def devices(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT device_id, device_name, driver_name, last_seen, last_sync, app_version, trip_count "
                "FROM devices ORDER BY last_seen DESC"
            ).fetchall()
            return [
                {
                    "id": r["device_id"],
                    "name": r["device_name"],
                    "driverName": r["driver_name"] or "",
                    "lastSeen": r["last_seen"],
                    "lastSync": r["last_sync"],
                    "appVersion": r["app_version"] or "",
                    "tripCount": r["trip_count"],
                }
                for r in rows
            ]

    def manifest(self) -> dict[str, Any]:
        with self._lock:
            rows = self._conn.execute(
                "SELECT path, sha, size, updated_at, device_id, device_name FROM files ORDER BY path"
            ).fetchall()
            files: dict[str, dict[str, Any]] = {}
            trips = 0
            total_bytes = 0
            for r in rows:
                path = r["path"]
                size = int(r["size"])
                total_bytes += size
                if path.startswith(TRIPS_DIR):
                    trips += 1
                files[path] = {
                    "sha": r["sha"],
                    "size": size,
                    "updatedAt": r["updated_at"],
                    "deviceId": r["device_id"] or "",
                    "deviceName": r["device_name"] or "",
                }
            return {
                "serverName": self.config.server_name,
                "version": API_VERSION,
                "trips": trips,
                "totalBytes": total_bytes,
                "files": files,
                "devices": self.devices(),
            }

    def status(self) -> dict[str, Any]:
        with self._lock:
            m = self.manifest()
            events = [
                {
                    "at": r["at"],
                    "deviceId": r["device_id"] or "",
                    "deviceName": r["device_name"] or "",
                    "action": r["action"],
                    "detail": r["detail"],
                }
                for r in self._conn.execute(
                    "SELECT at, device_id, device_name, action, detail FROM events ORDER BY id DESC LIMIT 30"
                ).fetchall()
            ]
            return {
                "ok": True,
                "initialized": self.config.initialized,
                "serverName": self.config.server_name,
                "units": self.config.units,
                "allowNewDevices": self.config.allow_new_devices,
                "defaultDriver": self.config.default_driver,
                "version": API_VERSION,
                "trips": m["trips"],
                "fileCount": len(m["files"]),
                "totalBytes": m["totalBytes"],
                "devices": m["devices"],
                "events": events,
            }

    def _meta(self) -> dict[str, Any]:
        found = self.get_file(META_FILE)
        if not found:
            return {
                "vehicles": [{"id": 1, "name": "My car", "kind": "CAR", "archived": False, "obd": False, "deviceCount": 0}],
                "tags": [],
                "zones": [],
                "roadSegments": [],
                "miles": self.config.units == "mi",
            }
        return parse_meta(found[0])

    def _all_trip_summaries(self) -> list[dict[str, Any]]:
        with self._lock:
            rows = self._conn.execute("SELECT summary_json FROM trip_index ORDER BY start_time DESC").fetchall()
            out: list[dict[str, Any]] = []
            for r in rows:
                try:
                    out.append(json.loads(r["summary_json"]))
                except Exception:
                    continue
            return out

    def browse_summary(self) -> dict[str, Any]:
        """Full app-like overview: vehicles with aggregated stats, drivers, tags, places and totals."""
        with self._lock:
            meta = self._meta()
            trips = self._all_trip_summaries()
            vehicles_by_id = {v["id"]: dict(v) for v in meta["vehicles"]}
            default_vid = meta["vehicles"][0]["id"] if meta["vehicles"] else 1

            # Aggregate per-vehicle stats
            v_stats: dict[int, dict[str, Any]] = {}
            for vid, v in vehicles_by_id.items():
                v_stats[vid] = {
                    **v,
                    "tripCount": 0,
                    "distanceM": 0.0,
                    "movingMs": 0,
                    "fuelUsed": 0.0,
                    "fuelDistM": 0.0,
                    "fuelUnit": None,
                    "obdTrips": 0,
                    "lastTripAt": 0,
                    "lastDriver": None,
                    "lastDevice": None,
                }

            drivers_map: dict[str, dict[str, Any]] = {}
            all_tags: set[str] = set(meta["tags"])
            total_distance = 0.0
            total_moving = 0
            total_elev = 0.0

            for t in trips:
                vid = t.get("vehicleId")
                if vid is None or vid not in v_stats:
                    if vid == 0:
                        if 0 not in v_stats:
                            v_stats[0] = {
                                "id": 0,
                                "name": "Vehicle not set",
                                "kind": "CAR",
                                "archived": False,
                                "obd": False,
                                "deviceCount": 0,
                                "tripCount": 0,
                                "distanceM": 0.0,
                                "movingMs": 0,
                                "fuelUsed": 0.0,
                                "fuelDistM": 0.0,
                                "fuelUnit": None,
                                "obdTrips": 0,
                                "lastTripAt": 0,
                                "lastDriver": None,
                                "lastDevice": None,
                            }
                    else:
                        vid = default_vid

                st = v_stats[vid]
                st["tripCount"] += 1
                dist = float(t.get("distanceM") or 0.0)
                mov = int(t.get("movingMs") or 0)
                st["distanceM"] += dist
                st["movingMs"] += mov
                obd = t.get("obd")
                if isinstance(obd, dict):
                    st["obdTrips"] += 1
                    if obd.get("fuel") is not None:
                        st["fuelUsed"] += float(obd["fuel"])
                        st["fuelDistM"] += float(obd.get("fuelDistM") or 0.0)
                        st["fuelUnit"] = obd.get("fuelUnit") or "L"
                if int(t.get("startTime") or 0) > st["lastTripAt"]:
                    st["lastTripAt"] = int(t.get("startTime") or 0)
                    st["lastDriver"] = t.get("driverName")
                    st["lastDevice"] = t.get("driverDevice")

                total_distance += dist
                total_moving += mov
                total_elev += float(t.get("elevGain") or 0.0)
                for tag in (t.get("tags") or []):
                    all_tags.add(tag)

                drv_key = t.get("driverName") or t.get("driverDevice") or ""
                if drv_key:
                    d_entry = drivers_map.setdefault(drv_key, {
                        "name": t.get("driverName") or t.get("driverDevice"),
                        "devices": set(),
                        "tripCount": 0,
                        "distanceM": 0.0,
                        "movingMs": 0,
                        "lastTripAt": 0,
                    })
                    if t.get("driverDevice"):
                        d_entry["devices"].add(t["driverDevice"])
                    d_entry["tripCount"] += 1
                    d_entry["distanceM"] += dist
                    d_entry["movingMs"] += mov
                    d_entry["lastTripAt"] = max(d_entry["lastTripAt"], int(t.get("startTime") or 0))

            vehicles_out = []
            for st in v_stats.values():
                st["distanceM"] = round(st["distanceM"], 1)
                used = float(st["fuelUsed"])
                fdist = float(st.pop("fuelDistM", 0.0))
                st["avgEconomyKmPerUnit"] = round(fdist / 1000.0 / used, 2) if (used >= 0.02 and fdist >= 200.0) else None
                st["fuelUsed"] = round(used, 2) if used > 0 else None
                vehicles_out.append(st)
            vehicles_out.sort(key=lambda x: (x["archived"], -x["tripCount"], x["id"]))

            drivers_out = []
            for entry in drivers_map.values():
                drivers_out.append({
                    "name": entry["name"],
                    "devices": sorted(entry["devices"]),
                    "tripCount": entry["tripCount"],
                    "distanceM": round(entry["distanceM"], 1),
                    "movingMs": entry["movingMs"],
                    "lastTripAt": entry["lastTripAt"],
                })
            drivers_out.sort(key=lambda x: -x["tripCount"])

            return {
                "serverName": self.config.server_name,
                "units": self.config.units,
                "totals": {
                    "trips": len(trips),
                    "distanceM": round(total_distance, 1),
                    "movingMs": total_moving,
                    "elevGain": round(total_elev, 1),
                    "vehicles": len([v for v in vehicles_out if v["id"] != 0 and not v["archived"]]),
                    "devices": len(self.devices()),
                },
                "vehicles": vehicles_out,
                "drivers": drivers_out,
                "tags": sorted(all_tags),
                "zones": meta["zones"],
                "devices": self.devices(),
            }

    def browse_trips(
        self,
        vehicle_id: int | None = None,
        driver: str | None = None,
        tag: str | None = None,
        query: str | None = None,
    ) -> dict[str, Any]:
        with self._lock:
            meta = self._meta()
            default_vid = meta["vehicles"][0]["id"] if meta["vehicles"] else 1
            v_map = {v["id"]: v for v in meta["vehicles"]}
            trips = self._all_trip_summaries()

            q_low = (query or "").strip().lower()
            d_low = (driver or "").strip().lower()
            t_low = (tag or "").strip().lower()

            filtered: list[dict[str, Any]] = []
            for t in trips:
                vid = t.get("vehicleId")
                effective_vid = vid if (vid is not None and (vid in v_map or vid == 0)) else default_vid
                if vehicle_id is not None and effective_vid != vehicle_id:
                    continue
                if d_low:
                    dn = (t.get("driverName") or "").lower()
                    dd = (t.get("driverDevice") or "").lower()
                    if d_low != dn and d_low != dd:
                        continue
                if t_low and not any(x.lower() == t_low for x in (t.get("tags") or [])):
                    continue
                if q_low:
                    hay = " ".join([
                        str(t.get("startPlace") or ""),
                        str(t.get("endPlace") or ""),
                        str(t.get("note") or ""),
                        str(t.get("driverName") or ""),
                        str(t.get("driverDevice") or ""),
                        " ".join(t.get("tags") or []),
                        str(v_map.get(effective_vid, {}).get("name") or ""),
                    ]).lower()
                    if q_low not in hay:
                        continue
                v_info = v_map.get(effective_vid)
                t_out = dict(t)
                t_out["effectiveVehicleId"] = effective_vid
                t_out["vehicleName"] = (
                    "Vehicle not set" if effective_vid == 0 else ((v_info or {}).get("name") or (v_info or {}).get("kind", "CAR").title())
                )
                t_out["vehicleKind"] = "UNSET" if effective_vid == 0 else (v_info or {}).get("kind", "CAR")
                filtered.append(t_out)

            return {"trips": filtered, "total": len(filtered)}

    def browse_trip_detail(self, uuid: str) -> dict[str, Any] | None:
        rel = f"{TRIPS_DIR}{uuid}.json.gz"
        if not is_valid_sync_path(rel):
            return None
        found = self.get_file(rel)
        if not found:
            return None
        raw, meta_row = found
        detail = _compute_trip_data(raw, include_detail=True)
        if not detail:
            return None
        meta = self._meta()
        v_map = {v["id"]: v for v in meta["vehicles"]}
        default_vid = meta["vehicles"][0]["id"] if meta["vehicles"] else 1
        vid = detail.get("vehicleId")
        effective_vid = vid if (vid is not None and (vid in v_map or vid == 0)) else default_vid
        v_info = v_map.get(effective_vid)
        detail["effectiveVehicleId"] = effective_vid
        detail["vehicleName"] = (
            "Vehicle not set" if effective_vid == 0 else ((v_info or {}).get("name") or (v_info or {}).get("kind", "CAR").title())
        )
        detail["vehicleKind"] = "UNSET" if effective_vid == 0 else (v_info or {}).get("kind", "CAR")
        if not detail.get("driverDevice") and meta_row.get("deviceName") and meta_row["deviceName"] != "disk":
            detail["driverDevice"] = meta_row["deviceName"]
        detail["fileSize"] = meta_row["size"]
        detail["uploadedAt"] = meta_row["updatedAt"]
        detail["units"] = self.config.units
        return sanitize_json(detail)

    def export_tar_gz(self) -> bytes:
        buf = io.BytesIO()
        with self._lock:
            rows = self._conn.execute("SELECT path FROM files ORDER BY path").fetchall()
            with tarfile.open(fileobj=buf, mode="w:gz") as tf:
                for row in rows:
                    rel = row["path"]
                    disk = self._disk_path(rel)
                    if disk.is_file():
                        data = disk.read_bytes()
                        info = tarfile.TarInfo(name=f"hejje/{rel}")
                        info.size = len(data)
                        info.mtime = int(disk.stat().st_mtime)
                        tf.addfile(info, io.BytesIO(data))
        return buf.getvalue()


def _load_dashboard_html() -> bytes:
    if DASHBOARD_FILE.is_file():
        return DASHBOARD_FILE.read_bytes()
    return b"<!doctype html><html><body><h1>Hejje Homelab</h1><p>dashboard.html not found</p></body></html>"


def make_handler(store: HomelabStore) -> type[BaseHTTPRequestHandler]:
    dashboard_bytes = _load_dashboard_html()

    class Handler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, fmt: str, *args: Any) -> None:
            sys.stderr.write(f"[hejje-server] {self.address_string()} - {fmt % args}\n")

        def _send_json(self, code: int, payload: dict[str, Any]) -> None:
            body = json.dumps(sanitize_json(payload), allow_nan=False).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(body)

        def _send_bytes(self, code: int, body: bytes, content_type: str, extra_headers: dict[str, str] | None = None) -> None:
            self.send_response(code)
            self.send_header("Content-Type", content_type)
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Cache-Control", "no-store")
            if extra_headers:
                for k, v in extra_headers.items():
                    self.send_header(k, v)
            self.end_headers()
            self.wfile.write(body)

        def _extract_token(self) -> str | None:
            auth = self.headers.get("Authorization", "")
            if auth.lower().startswith("bearer "):
                return auth[7:].strip()
            if auth.lower().startswith("basic "):
                try:
                    decoded = base64.b64decode(auth[6:].strip()).decode("utf-8")
                    user, _, pw = decoded.partition(":")
                    return pw.strip() if pw else user.strip()
                except Exception:
                    return None
            alt = self.headers.get("X-Hejje-Token")
            return alt.strip() if alt else None

        def _device_headers(self, mark_sync: bool = False) -> tuple[str | None, str | None, str | None]:
            device_id = self.headers.get("X-Hejje-Device-Id")
            raw_name = self.headers.get("X-Hejje-Device-Name")
            device_name = unquote(raw_name) if raw_name else None
            raw_driver = self.headers.get("X-Hejje-Driver-Name")
            driver_name = unquote(raw_driver) if raw_driver else None
            app_ver = self.headers.get("X-Hejje-App-Version")
            tc_raw = self.headers.get("X-Hejje-Trip-Count")
            trip_count = int(tc_raw) if (tc_raw and tc_raw.isdigit()) else None
            store.touch_device(device_id, device_name, driver_name, app_ver, trip_count, mark_sync=mark_sync)
            return device_id, device_name, driver_name

        def _require_auth(self) -> bool:
            if not store.config.initialized:
                self._send_json(HTTPStatus.SERVICE_UNAVAILABLE, {"error": "Server is not initialized yet", "initialized": False})
                return False
            if not store.verify_token(self._extract_token()):
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "Unauthorized"})
                return False
            return True

        def _read_body(self, max_bytes: int) -> bytes | None:
            length_raw = self.headers.get("Content-Length")
            if length_raw is None:
                return b""
            try:
                length = int(length_raw)
            except ValueError:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Invalid Content-Length"})
                return None
            if length < 0:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Invalid Content-Length"})
                return None
            if length > max_bytes:
                self._send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": "Payload too large"})
                return None
            return self.rfile.read(length) if length > 0 else b""

        def _read_json(self, max_bytes: int = 128 * 1024) -> dict[str, Any] | None:
            raw = self._read_body(max_bytes)
            if raw is None:
                return None
            try:
                data = json.loads(raw.decode("utf-8")) if raw else {}
                if not isinstance(data, dict):
                    raise ValueError("Expected JSON object")
                return data
            except (json.JSONDecodeError, UnicodeDecodeError, ValueError) as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return None

        def do_GET(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            qs = parse_qs(parsed.query)

            if path == "/" or path == "/index.html":
                self._send_bytes(HTTPStatus.OK, _load_dashboard_html() or dashboard_bytes, "text/html; charset=utf-8")
                return

            if path == "/manifest.webmanifest":
                icon_svg = (
                    '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 192 192">'
                    '<rect width="192" height="192" rx="44" fill="#d95d24"/>'
                    '<text x="96" y="128" font-family="system-ui,sans-serif" font-size="112" '
                    'font-weight="800" text-anchor="middle" fill="#ffffff">H</text></svg>'
                )
                import urllib.parse as _up
                manifest = {
                    "name": store.config.server_name,
                    "short_name": "Hejje",
                    "start_url": "/",
                    "display": "standalone",
                    "background_color": "#111210",
                    "theme_color": "#d95d24",
                    "icons": [{"src": "data:image/svg+xml," + _up.quote(icon_svg), "sizes": "192x192", "type": "image/svg+xml"}],
                }
                self._send_bytes(HTTPStatus.OK, json.dumps(manifest).encode("utf-8"), "application/manifest+json; charset=utf-8")
                return

            if path == "/api/health":
                self._send_json(HTTPStatus.OK, {
                    "ok": True,
                    "initialized": store.config.initialized,
                    "serverName": store.config.server_name,
                    "units": store.config.units,
                    "version": API_VERSION,
                })
                return

            if path == "/api/setup/status":
                self._send_json(HTTPStatus.OK, store.config.public())
                return

            if not path.startswith("/api/"):
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
                return

            if not self._require_auth():
                return

            if path == "/api/status":
                self._device_headers(mark_sync=False)
                self._send_json(HTTPStatus.OK, store.status())
                return

            if path == "/api/manifest":
                self._device_headers(mark_sync=False)
                self._send_json(HTTPStatus.OK, store.manifest())
                return

            if path == "/api/data/summary":
                self._send_json(HTTPStatus.OK, store.browse_summary())
                return

            if path == "/api/live":
                self._send_json(HTTPStatus.OK, {"live": store.get_live()})
                return

            if path == "/api/fuel":
                vid_raw = (qs.get("vehicleId") or [None])[0]
                vid = int(vid_raw) if (vid_raw is not None and re.match(r"^-?\d+$", vid_raw)) else None
                self._send_json(HTTPStatus.OK, store.list_fuel_logs(vid))
                return

            if path == "/api/data/trips":
                vid_raw = (qs.get("vehicleId") or [None])[0]
                vid = int(vid_raw) if (vid_raw is not None and re.match(r"^-?\d+$", vid_raw)) else None
                driver = (qs.get("driver") or [None])[0]
                tag = (qs.get("tag") or [None])[0]
                query = (qs.get("q") or [None])[0]
                self._send_json(HTTPStatus.OK, store.browse_trips(vid, driver, tag, query))
                return

            if path.startswith("/api/data/trips/"):
                uuid = unquote(path[len("/api/data/trips/"):]).strip("/")
                detail = store.browse_trip_detail(uuid)
                if detail is None:
                    self._send_json(HTTPStatus.NOT_FOUND, {"error": "Trip not found"})
                    return
                self._send_json(HTTPStatus.OK, detail)
                return

            if path == "/api/export":
                self._device_headers(mark_sync=False)
                archive = store.export_tar_gz()
                self._send_bytes(
                    HTTPStatus.OK,
                    archive,
                    "application/gzip",
                    {"Content-Disposition": 'attachment; filename="hejje-server-backup.tar.gz"'},
                )
                return

            if path.startswith("/api/files/"):
                rel = unquote(path[len("/api/files/"):])
                if not is_valid_sync_path(rel):
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Invalid file path"})
                    return
                self._device_headers(mark_sync=False)
                found = store.get_file(rel)
                if found is None:
                    self._send_json(HTTPStatus.NOT_FOUND, {"error": "File not found"})
                    return
                raw, meta = found
                self._send_bytes(HTTPStatus.OK, raw, "application/gzip", {"X-Hejje-Sha": meta["sha"]})
                return

            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})

        def do_PUT(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            if not path.startswith("/api/files/"):
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
                return
            if not self._require_auth():
                return

            dev_id = self.headers.get("X-Hejje-Device-Id")
            if not store.can_accept_device(dev_id):
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "New devices are disabled in server settings"})
                return

            rel = unquote(path[len("/api/files/"):])
            if not is_valid_sync_path(rel):
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Invalid file path"})
                return
            raw = self._read_body(MAX_FILE_BYTES)
            if raw is None:
                return
            device_id, device_name, driver_name = self._device_headers(mark_sync=True)
            expected_sha = self.headers.get("X-Hejje-Sha")
            try:
                info = store.put_file(rel, raw, device_id=device_id, device_name=device_name, driver_name=driver_name, expected_sha=expected_sha)
                self._send_json(HTTPStatus.OK, info)
            except OverflowError as exc:
                self._send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": str(exc)})
            except ValueError as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})

        def do_DELETE(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path
            if path.startswith("/api/fuel/"):
                if not self._require_auth():
                    return
                raw_id = path[len("/api/fuel/"):].strip("/")
                if not raw_id.isdigit():
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Invalid fuel log id"})
                    return
                deleted = store.delete_fuel_log(int(raw_id))
                self._send_json(HTTPStatus.OK, {"deleted": deleted, "id": int(raw_id)})
                return
            if not path.startswith("/api/files/"):
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
                return
            if not self._require_auth():
                return

            rel = unquote(path[len("/api/files/"):])
            if not is_valid_sync_path(rel):
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Invalid file path"})
                return
            device_id, device_name, _driver = self._device_headers(mark_sync=True)
            deleted = store.delete_file(rel, device_id=device_id, device_name=device_name)
            self._send_json(HTTPStatus.OK, {"deleted": deleted, "path": rel})

        def do_POST(self) -> None:
            parsed = urlparse(self.path)
            path = parsed.path

            if path == "/api/setup":
                body = self._read_json()
                if body is None:
                    return
                try:
                    store.config.initialize(
                        server_name=str(body.get("serverName") or "Hejje Homelab"),
                        token=str(body.get("token") or ""),
                        units=str(body.get("units") or "km"),
                        allow_new_devices=bool(body.get("allowNewDevices", True)),
                        default_driver=str(body.get("defaultDriver") or ""),
                    )
                except PermissionError as exc:
                    self._send_json(HTTPStatus.CONFLICT, {"error": str(exc)})
                    return
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                    return
                self._send_json(HTTPStatus.OK, {"ok": True, **store.config.public()})
                return

            if not path.startswith("/api/"):
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})
                return
            if not self._require_auth():
                return

            if path == "/api/settings":
                body = self._read_json()
                if body is None:
                    return
                try:
                    store.config.update(
                        server_name=body.get("serverName") if "serverName" in body else None,
                        units=body.get("units") if "units" in body else None,
                        allow_new_devices=body.get("allowNewDevices") if "allowNewDevices" in body else None,
                        default_driver=body.get("defaultDriver") if "defaultDriver" in body else None,
                        new_token=body.get("newToken") if body.get("newToken") else None,
                    )
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                    return
                self._send_json(HTTPStatus.OK, {"ok": True, **store.config.public()})
                return

            if path == "/api/fuel":
                body = self._read_json(64 * 1024)
                if body is None:
                    return
                try:
                    self._send_json(HTTPStatus.OK, store.add_fuel_log(body))
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return

            if path == "/api/devices/register":
                body = self._read_json()
                if body is None:
                    return
                dev_id = body.get("deviceId") or self.headers.get("X-Hejje-Device-Id")
                if not store.can_accept_device(dev_id):
                    self._send_json(HTTPStatus.FORBIDDEN, {"error": "New devices are disabled in server settings"})
                    return
                dev_name = body.get("deviceName") or (unquote(self.headers["X-Hejje-Device-Name"]) if "X-Hejje-Device-Name" in self.headers else None)
                drv_name = body.get("driverName") or (unquote(self.headers["X-Hejje-Driver-Name"]) if "X-Hejje-Driver-Name" in self.headers else None)
                app_ver = body.get("appVersion") or self.headers.get("X-Hejje-App-Version")
                trip_count = body.get("tripCount") if isinstance(body.get("tripCount"), int) else None
                store.touch_device(dev_id, dev_name, drv_name, app_ver, trip_count, mark_sync=False)
                self._send_json(HTTPStatus.OK, store.status())
                return

            if path == "/api/live":
                body = self._read_json(64 * 1024)
                if body is None:
                    return
                dev_id = str(body.get("deviceId") or self.headers.get("X-Hejje-Device-Id") or "").strip()
                if not store.can_accept_device(dev_id):
                    self._send_json(HTTPStatus.FORBIDDEN, {"error": "New devices are disabled in server settings"})
                    return
                dev_name = body.get("deviceName") or (unquote(self.headers["X-Hejje-Device-Name"]) if "X-Hejje-Device-Name" in self.headers else None)
                drv_name = body.get("driverName") or (unquote(self.headers["X-Hejje-Driver-Name"]) if "X-Hejje-Driver-Name" in self.headers else None)
                app_ver = body.get("appVersion") or self.headers.get("X-Hejje-App-Version")
                store.touch_device(dev_id, dev_name, drv_name, app_ver, None, mark_sync=False)
                body.setdefault("deviceId", dev_id)
                if dev_name and not body.get("deviceName"):
                    body["deviceName"] = dev_name
                if drv_name and not body.get("driverName"):
                    body["driverName"] = drv_name
                try:
                    self._send_json(HTTPStatus.OK, store.update_live(dev_id, body))
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return

            if path == "/api/import/gpx":
                qs = parse_qs(parsed.query)
                ctype = (self.headers.get("Content-Type") or "").lower()
                raw = self._read_body(MAX_GPX_BYTES)
                if raw is None:
                    return
                drv_name = (qs.get("driverName") or [None])[0] or (unquote(self.headers["X-Hejje-Driver-Name"]) if "X-Hejje-Driver-Name" in self.headers else None)
                dev_name = (qs.get("deviceName") or [None])[0] or (unquote(self.headers["X-Hejje-Device-Name"]) if "X-Hejje-Device-Name" in self.headers else None)
                dev_id = (qs.get("deviceId") or [None])[0] or self.headers.get("X-Hejje-Device-Id")
                vid_raw = (qs.get("vehicleId") or [None])[0] or self.headers.get("X-Hejje-Vehicle-Id")
                tags_raw = (qs.get("tags") or [None])[0] or (unquote(self.headers["X-Hejje-Tags"]) if "X-Hejje-Tags" in self.headers else "")
                note = (qs.get("note") or [None])[0] or (unquote(self.headers["X-Hejje-Note"]) if "X-Hejje-Note" in self.headers else "")
                tags = [t.strip() for t in tags_raw.split(",") if t.strip()]
                xml_bytes = raw
                if "application/json" in ctype:
                    try:
                        obj = json.loads(raw.decode("utf-8"))
                        xml_bytes = str(obj.get("gpx") or "").encode("utf-8")
                        drv_name = obj.get("driverName") or drv_name
                        dev_name = obj.get("driverDevice") or obj.get("deviceName") or dev_name
                        dev_id = obj.get("deviceId") or dev_id
                        if obj.get("vehicleId") is not None:
                            vid_raw = str(obj["vehicleId"])
                        if isinstance(obj.get("tags"), list):
                            tags = [str(x).strip() for x in obj["tags"] if str(x).strip()]
                        if obj.get("note") is not None:
                            note = str(obj["note"])
                    except Exception as exc:
                        self._send_json(HTTPStatus.BAD_REQUEST, {"error": f"Invalid JSON: {exc}"})
                        return
                vid = int(vid_raw) if (vid_raw is not None and re.match(r"^-?\d+$", str(vid_raw))) else None
                if dev_id and not store.can_accept_device(dev_id):
                    self._send_json(HTTPStatus.FORBIDDEN, {"error": "New devices are disabled in server settings"})
                    return
                if dev_id:
                    store.touch_device(dev_id, dev_name or "GPX", drv_name, self.headers.get("X-Hejje-App-Version"), None, mark_sync=True)
                try:
                    res = store.import_gpx(xml_bytes, drv_name, dev_name, vid, tags, note, dev_id)
                    self._send_json(HTTPStatus.OK, res)
                except OverflowError as exc:
                    self._send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": str(exc)})
                except (ET.ParseError, ValueError) as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return

            if path == "/api/owntracks/finalize":
                qs = parse_qs(parsed.query)
                body = self._read_json(64 * 1024)
                if body is None:
                    return
                dev_id = str(body.get("deviceId") or (qs.get("deviceId") or [None])[0] or self.headers.get("X-Hejje-Device-Id") or "").strip()
                if not dev_id:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "Missing deviceId"})
                    return
                saved = store.finalize_tracker_device(dev_id)
                self._send_json(HTTPStatus.OK, {"ok": True, "finalized": saved})
                return

            if path == "/api/owntracks":
                qs = parse_qs(parsed.query)
                body = self._read_json(256 * 1024)
                if body is None:
                    return
                # OwnTracks sends X-Limit-U / X-Limit-D headers on HTTP mode too!
                ot_user = self.headers.get("X-Limit-U")
                ot_dev = self.headers.get("X-Limit-D")
                dev_id = str(
                    (qs.get("deviceId") or [None])[0]
                    or self.headers.get("X-Hejje-Device-Id")
                    or (f"{ot_user}-{ot_dev}" if (ot_user and ot_dev) else (ot_dev or ot_user or ""))
                    or body.get("tid")
                    or "owntracks"
                ).strip()
                if not store.can_accept_device(dev_id):
                    self._send_json(HTTPStatus.FORBIDDEN, {"error": "New devices are disabled in server settings"})
                    return
                drv_name = (
                    (qs.get("driverName") or [None])[0]
                    or (unquote(self.headers["X-Hejje-Driver-Name"]) if "X-Hejje-Driver-Name" in self.headers else None)
                    or ot_user
                )
                dev_name = (
                    (qs.get("deviceName") or [None])[0]
                    or (unquote(self.headers["X-Hejje-Device-Name"]) if "X-Hejje-Device-Name" in self.headers else None)
                    or ot_dev
                    or body.get("tid")
                    or dev_id
                )
                vid_raw = (qs.get("vehicleId") or [None])[0] or self.headers.get("X-Hejje-Vehicle-Id")
                vid = int(vid_raw) if (vid_raw is not None and re.match(r"^-?\d+$", str(vid_raw))) else None
                store.touch_device(dev_id, dev_name, drv_name, "OwnTracks", None, mark_sync=True)
                try:
                    res = store.ingest_owntracks(body, dev_id, dev_name, drv_name, vid)
                    ua = (self.headers.get("User-Agent") or "").lower()
                    reply = [] if "owntracks" in ua else res
                    self._send_bytes(HTTPStatus.OK, json.dumps(reply).encode("utf-8"), "application/json; charset=utf-8")
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return

            if path == "/api/sync/batch":
                dev_id = self.headers.get("X-Hejje-Device-Id")
                if not store.can_accept_device(dev_id):
                    self._send_json(HTTPStatus.FORBIDDEN, {"error": "New devices are disabled in server settings"})
                    return
                body = self._read_json(MAX_BATCH_BYTES)
                if body is None:
                    return
                uploads = body.get("uploads", [])
                deletes = body.get("deletes", [])
                if not isinstance(uploads, list) or not isinstance(deletes, list):
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "uploads and deletes must be arrays"})
                    return
                device_id, device_name, driver_name = self._device_headers(mark_sync=True)
                try:
                    result = store.apply_batch(uploads, deletes, device_id=device_id, device_name=device_name, driver_name=driver_name)
                    self._send_json(HTTPStatus.OK, result)
                except OverflowError as exc:
                    self._send_json(HTTPStatus.REQUEST_ENTITY_TOO_LARGE, {"error": str(exc)})
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return

            self._send_json(HTTPStatus.NOT_FOUND, {"error": "Not found"})

    return Handler


def create_server(
    host: str,
    port: int,
    data_dir: Path,
    token: str | None = None,
    server_name: str | None = None,
    units: str | None = None,
) -> tuple[ThreadingHTTPServer, HomelabStore]:
    cfg = ServerConfig(data_dir=data_dir, env_token=token, env_name=server_name, env_units=units)
    store = HomelabStore(data_dir=data_dir, config=cfg)
    httpd = ThreadingHTTPServer((host, port), make_handler(store))
    return httpd, store


def main() -> int:
    parser = argparse.ArgumentParser(description="Hejje Homelab multi-device sync server & web UI")
    parser.add_argument("--host", default=os.environ.get("HEJJE_HOST", "0.0.0.0"))
    parser.add_argument("--port", type=int, default=int(os.environ.get("HEJJE_PORT", "8420")))
    parser.add_argument("--data-dir", default=os.environ.get("HEJJE_DATA_DIR", "./data"))
    parser.add_argument("--token", default=os.environ.get("HEJJE_TOKEN"))
    parser.add_argument("--server-name", default=os.environ.get("HEJJE_SERVER_NAME"))
    parser.add_argument("--units", default=os.environ.get("HEJJE_UNITS"))
    args = parser.parse_args()

    data_dir = Path(args.data_dir)
    httpd, store = create_server(
        args.host,
        args.port,
        data_dir,
        token=args.token,
        server_name=args.server_name,
        units=args.units,
    )

    def _stop(_sig: int, _frame: Any) -> None:
        threading.Thread(target=httpd.shutdown, daemon=True).start()

    signal.signal(signal.SIGINT, _stop)
    signal.signal(signal.SIGTERM, _stop)

    print(f"Hejje server listening on http://{args.host}:{args.port}")
    print(f"Data directory: {data_dir.resolve()}")
    if store.config.initialized:
        print(f"Initialized as '{store.config.server_name}' ({store.config.units}).")
    else:
        print("First-run setup pending! Open the server URL in a browser to complete initialization.")
    sys.stdout.flush()

    try:
        httpd.serve_forever()
    finally:
        httpd.server_close()
        store.close()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
