"""Unit and integration tests for the Hejje Homelab server & browsing API."""

from __future__ import annotations

import base64
import gzip
import io
import json
import tarfile
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from urllib.parse import quote

import server


class HejjeServerTest(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.TemporaryDirectory()
        self.data_dir = Path(self.tmp.name)
        self.token = "test-secret-token-123"
        self.httpd, self.store = server.create_server(
            host="127.0.0.1",
            port=0,
            data_dir=self.data_dir,
            token=self.token,
            server_name="Family Homelab",
            units="km",
        )
        self.port = self.httpd.server_address[1]
        self.base = f"http://127.0.0.1:{self.port}"
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)
        self.thread.start()

    def tearDown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
        self.store.close()
        self.thread.join(timeout=3)
        self.tmp.cleanup()

    def _req(
        self,
        method: str,
        path: str,
        body: bytes | None = None,
        token: str | None = None,
        headers: dict[str, str] | None = None,
    ) -> tuple[int, dict[str, str], bytes]:
        hdrs = dict(headers or {})
        use_token = self.token if token is None else token
        if use_token:
            hdrs["Authorization"] = f"Bearer {use_token}"
        req = urllib.request.Request(self.base + path, data=body, headers=hdrs, method=method)
        try:
            with urllib.request.urlopen(req, timeout=5) as resp:
                return resp.status, dict(resp.headers.items()), resp.read()
        except urllib.error.HTTPError as err:
            try:
                return err.code, dict(err.headers.items()), err.read()
            finally:
                err.close()

    def _gz_json(self, obj: dict) -> bytes:
        return gzip.compress(json.dumps(obj).encode("utf-8"))

    def _sample_meta(self) -> bytes:
        vehicles = [
            {"id": 1, "name": "Swift", "kind": "CAR", "obd": True, "archived": False, "devices": [{"address": "AA:BB", "name": "Car BT"}]},
            {"id": 2, "name": "Pulsar", "kind": "MOTORBIKE", "obd": False, "archived": False, "devices": []},
        ]
        return self._gz_json({
            "format": "hejje-backup",
            "version": 1,
            "settings": {"vehicles": json.dumps(vehicles), "miles": "false"},
            "tags": ["Commute", "Road trip"],
            "zones": [{"name": "Home", "lat": 12.97, "lon": 77.59, "radiusM": 200}],
            "roadSegments": [],
        })

    def _sample_trip(
        self,
        uuid: str,
        start_ms: int,
        vehicle_id: int,
        driver_name: str,
        driver_device: str,
        start_place: str,
        end_place: str,
        tags: list[str],
        with_obd: bool = False,
        include_nan: bool = False,
    ) -> bytes:
        alt = [900.0, float("nan") if include_nan else 905.0, 912.0]
        obd = None
        if with_obd:
            obd = {
                "covered": [5000, 5000, 5000],
                "rpm": [1800.0, 2200.0, 2000.0],
                "rpmMax": [2400.0, 3100.0, 2600.0],
                "fuel": [12.0, 15.0, 10.0],
                "coolant": [82.0, 88.0, 90.0],
                "volts": [14.1, 14.2, 14.0],
                "fuelUnit": "L",
                "hasFuel": True,
                "mil": False,
                "codes": [],
            }
        trip_obj = {
            "uuid": uuid,
            "note": f"Trip by {driver_name}",
            "startPlace": start_place,
            "endPlace": end_place,
            "tags": tags,
            "vehicleId": vehicle_id,
            "passenger": False,
            "driverName": driver_name,
            "driverDevice": driver_device,
            "segments": [{
                "start": start_ms,
                "end": start_ms + 900_000,
                "data": {
                    "route": {
                        "lat": [12.97, 12.98, 12.99],
                        "lon": [77.59, 77.60, 77.61],
                        "t": [0, 450, 900],
                        "v": [8.0, 14.0, 11.0],
                    },
                    "profile": {
                        "stepMs": 5000,
                        "dist": [1000.0, 2000.0, 1500.0],
                        "moving": [5000, 5000, 4500],
                        "vmax": [12.0, 18.0, 15.0],
                        "alt": alt,
                        "a2": [0.4, 0.6, 0.3],
                    },
                    "events": [{"brake": True, "tMs": 10000, "lat": 12.98, "lon": 77.60, "peak": 3.4}],
                    "baro": False,
                    "obd": obd,
                },
            }],
        }
        return self._gz_json(trip_obj)

    def test_first_run_setup_wizard_and_settings_update(self) -> None:
        with tempfile.TemporaryDirectory() as d:
            httpd, store = server.create_server("127.0.0.1", 0, Path(d))
            port = httpd.server_address[1]
            t = threading.Thread(target=httpd.serve_forever, daemon=True)
            t.start()
            try:
                base = f"http://127.0.0.1:{port}"
                # Before setup: uninitialized
                with urllib.request.urlopen(f"{base}/api/setup/status") as r:
                    st = json.loads(r.read())
                self.assertFalse(st["initialized"])

                # Protected API returns 503 until initialized
                try:
                    urllib.request.urlopen(f"{base}/api/status")
                    self.fail("Expected 503 before setup")
                except urllib.error.HTTPError as e:
                    self.assertEqual(e.code, 503)
                    e.close()

                # Complete setup via /api/setup
                setup_body = json.dumps({
                    "serverName": "Our Garage",
                    "token": "my-strong-token-99",
                    "units": "mi",
                    "defaultDriver": "Family",
                    "allowNewDevices": False,
                }).encode()
                req = urllib.request.Request(f"{base}/api/setup", data=setup_body, headers={"Content-Type": "application/json"}, method="POST")
                with urllib.request.urlopen(req) as r:
                    res = json.loads(r.read())
                self.assertTrue(res["initialized"])
                self.assertEqual(res["serverName"], "Our Garage")
                self.assertEqual(res["units"], "mi")
                self.assertFalse(res["allowNewDevices"])

                # Second /api/setup is rejected with 409 Conflict
                req2 = urllib.request.Request(f"{base}/api/setup", data=setup_body, headers={"Content-Type": "application/json"}, method="POST")
                try:
                    urllib.request.urlopen(req2)
                    self.fail("Expected 409 on re-setup")
                except urllib.error.HTTPError as e:
                    self.assertEqual(e.code, 409)
                    e.close()

                # Update settings authenticated
                upd = json.dumps({"units": "km", "serverName": "Family Lab"}).encode()
                req3 = urllib.request.Request(
                    f"{base}/api/settings",
                    data=upd,
                    headers={"Content-Type": "application/json", "Authorization": "Bearer my-strong-token-99"},
                    method="POST",
                )
                with urllib.request.urlopen(req3) as r:
                    res3 = json.loads(r.read())
                self.assertEqual(res3["units"], "km")
                self.assertEqual(res3["serverName"], "Family Lab")
            finally:
                httpd.shutdown()
                httpd.server_close()
                store.close()
                t.join(timeout=3)

    def test_health_and_dashboard_served(self) -> None:
        code, _, raw = self._req("GET", "/api/health", token="")
        self.assertEqual(code, 200)
        self.assertTrue(json.loads(raw)["ok"])

        code, hdrs, html = self._req("GET", "/", token="")
        self.assertEqual(code, 200)
        self.assertIn("text/html", hdrs.get("Content-Type", ""))
        self.assertIn(b"Welcome to Hejje Server", html)
        self.assertIn(b"Your garage", html)

    def test_api_rejects_wrong_token(self) -> None:
        for bad in ("", "wrong-token"):
            self.assertEqual(self._req("GET", "/api/manifest", token=bad)[0], 401)
            self.assertEqual(self._req("GET", "/api/data/summary", token=bad)[0], 401)

    def test_browse_vehicles_trips_filters_detail_and_nan_safety(self) -> None:
        t_car = self._sample_trip("car-1", 1700000000000, 1, "Arjun", "Pixel 8", "Home", "Office", ["Commute"], with_obd=True, include_nan=True)
        t_bike = self._sample_trip("bike-1", 1700005000000, 2, "Dad", "Dad's S24", "Home", "Market", ["Errand"], with_obd=False)

        batch = json.dumps({
            "uploads": [
                {"path": "meta.json.gz", "content": base64.b64encode(self._sample_meta()).decode()},
                {"path": "trips/car-1.json.gz", "content": base64.b64encode(t_car).decode()},
                {"path": "trips/bike-1.json.gz", "content": base64.b64encode(t_bike).decode()},
            ],
            "deletes": [],
        }).encode()
        code, _, _ = self._req(
            "POST", "/api/sync/batch", body=batch,
            headers={
                "Content-Type": "application/json",
                "X-Hejje-Device-Id": "dev-1",
                "X-Hejje-Device-Name": quote("Pixel 8"),
                "X-Hejje-Driver-Name": quote("Arjun"),
                "X-Hejje-Trip-Count": "2",
            },
        )
        self.assertEqual(code, 200)

        code, _, raw = self._req("GET", "/api/data/summary")
        self.assertEqual(code, 200)
        summary = json.loads(raw)
        self.assertEqual(summary["totals"]["trips"], 2)
        self.assertEqual(summary["totals"]["distanceM"], 9000.0)
        v_by_name = {v["name"]: v for v in summary["vehicles"]}
        self.assertEqual(v_by_name["Swift"]["tripCount"], 1)
        self.assertEqual(v_by_name["Swift"]["lastDriver"], "Arjun")
        self.assertEqual(v_by_name["Pulsar"]["tripCount"], 1)
        self.assertEqual(v_by_name["Pulsar"]["lastDriver"], "Dad")
        self.assertEqual({d["name"] for d in summary["drivers"]}, {"Arjun", "Dad"})

        # Filter by vehicle
        code, _, raw = self._req("GET", "/api/data/trips?vehicleId=2")
        self.assertEqual(code, 200)
        bike_trips = json.loads(raw)["trips"]
        self.assertEqual(len(bike_trips), 1)
        self.assertEqual(bike_trips[0]["uuid"], "bike-1")
        self.assertEqual(bike_trips[0]["driverName"], "Dad")
        self.assertEqual(bike_trips[0]["driverDevice"], "Dad's S24")

        # Filter by driver
        code, _, raw = self._req("GET", "/api/data/trips?driver=Arjun")
        self.assertEqual(len(json.loads(raw)["trips"]), 1)

        # Trip detail (verifies strict JSON with no NaN + OBD + route + charts)
        code, _, raw = self._req("GET", "/api/data/trips/car-1")
        self.assertEqual(code, 200)
        self.assertNotIn(b"NaN", raw)
        detail = json.loads(raw)
        self.assertEqual(detail["vehicleName"], "Swift")
        self.assertEqual(detail["driverName"], "Arjun")
        self.assertEqual(len(detail["route"]), 3)
        self.assertEqual(len(detail["speedChart"]), 3)
        self.assertIsNotNone(detail["obd"])
        self.assertEqual(detail["obd"]["rpmMax"], 3100)
        self.assertEqual(detail["obd"]["fuelUnit"], "L")
        self.assertAlmostEqual(detail["obd"]["fuel"], 0.037, places=3)
        self.assertIsNotNone(detail["obd"]["economyKmPerUnit"])
        self.assertAlmostEqual(detail["obd"]["economyKmPerUnit"], 4.5 / 0.037, places=1)
        self.assertEqual(len(detail["obdChart"]), 3)
        self.assertEqual(detail["obdChart"][0]["rpm"], 1800)
        self.assertIsNotNone(detail["obdChart"][0]["fuelRate"])
        self.assertIsNotNone(v_by_name["Swift"]["avgEconomyKmPerUnit"])

    def test_live_telemetry_endpoint_and_clear(self) -> None:
        live_payload = json.dumps({
            "active": True,
            "deviceId": "dev-dad",
            "deviceName": "Dad's S24",
            "driverName": "Dad",
            "vehicleId": 1,
            "vehicleName": "Swift",
            "vehicleKind": "CAR",
            "startedAt": 1700000000000,
            "distanceM": 3200.5,
            "speedMs": 14.5,
            "lat": 12.97,
            "lon": 77.59,
            "obd": {
                "status": "LIVE",
                "rpm": 2150,
                "coolant": 88,
                "fuelRate": 4.2,
                "tripEconomyKmPerUnit": 16.4,
                "fuelUnit": "L",
                "mil": False,
            },
        }).encode()
        code, _, raw = self._req(
            "POST", "/api/live", body=live_payload, headers={"Content-Type": "application/json"},
        )
        self.assertEqual(code, 200)
        self.assertTrue(json.loads(raw)["active"])

        code, _, raw = self._req("GET", "/api/live")
        self.assertEqual(code, 200)
        items = json.loads(raw)["live"]
        self.assertEqual(len(items), 1)
        self.assertEqual(items[0]["driverName"], "Dad")
        self.assertEqual(items[0]["obd"]["rpm"], 2150.0)
        self.assertEqual(items[0]["obd"]["tripEconomyKmPerUnit"], 16.4)

        # Stopping the drive clears it immediately
        stop_payload = json.dumps({"active": False, "deviceId": "dev-dad"}).encode()
        code, _, raw = self._req(
            "POST", "/api/live", body=stop_payload, headers={"Content-Type": "application/json"},
        )
        self.assertEqual(code, 200)
        self.assertEqual(json.loads(raw)["live"], [])

    def test_pwa_manifest_and_gpx_import(self) -> None:
        code, hdrs, raw = self._req("GET", "/manifest.webmanifest", token="")
        self.assertEqual(code, 200)
        self.assertIn("manifest+json", hdrs.get("Content-Type", ""))
        manifest = json.loads(raw)
        self.assertEqual(manifest["display"], "standalone")

        gpx_xml = """<?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" xmlns="http://www.topografix.com/GPX/1/1">
          <trk><name>Morning Drive</name><trkseg>
            <trkpt lat="12.9716" lon="77.5946"><ele>920</ele><time>2026-01-01T08:00:00Z</time></trkpt>
            <trkpt lat="12.9760" lon="77.5990"><ele>925</ele><time>2026-01-01T08:01:00Z</time></trkpt>
            <trkpt lat="12.9810" lon="77.6040"><ele>930</ele><time>2026-01-01T08:02:00Z</time></trkpt>
          </trkseg></trk>
        </gpx>""".encode("utf-8")

        code, _, raw = self._req(
            "POST",
            "/api/import/gpx?driverName=Arjun&deviceName=iPhone%2015&vehicleId=1&tags=Commute",
            body=gpx_xml,
            headers={"Content-Type": "application/gpx+xml"},
        )
        self.assertEqual(code, 200)
        res = json.loads(raw)
        self.assertEqual(res["added"], 1)
        self.assertEqual(res["duplicates"], 0)
        uid = res["uuids"][0]

        # Re-importing the exact same GPX is detected as a duplicate
        code, _, raw2 = self._req(
            "POST", "/api/import/gpx", body=gpx_xml, headers={"Content-Type": "application/gpx+xml"},
        )
        self.assertEqual(code, 200)
        self.assertEqual(json.loads(raw2)["duplicates"], 1)

        # Verify trip appears in browse API with driver & phone attribution
        code, _, raw3 = self._req("GET", f"/api/data/trips/{uid}")
        self.assertEqual(code, 200)
        detail = json.loads(raw3)
        self.assertEqual(detail["driverName"], "Arjun")
        self.assertEqual(detail["driverDevice"], "iPhone 15")
        self.assertGreater(detail["distanceM"], 1000.0)
        self.assertEqual(len(detail["route"]), 3)

    def test_owntracks_basic_auth_offline_replay_and_finalize(self) -> None:
        basic = base64.b64encode(f"hejje:{self.token}".encode()).decode()
        headers = {
            "Authorization": f"Basic {basic}",
            "Content-Type": "application/json",
            "User-Agent": "OwnTracks/iOS",
        }
        # Simulate offline garage points arriving out of order + one duplicate retry
        t0 = 1700000000
        points = [
            {"_type": "location", "lat": 12.9716, "lon": 77.5946, "tst": t0, "vel": 18, "alt": 910, "tid": "AR"},
            {"_type": "location", "lat": 12.9810, "lon": 77.6040, "tst": t0 + 120, "vel": 42, "alt": 920, "tid": "AR"},
            {"_type": "location", "lat": 12.9760, "lon": 77.5990, "tst": t0 + 60, "vel": 35, "alt": 915, "tid": "AR"},
            {"_type": "location", "lat": 12.9760, "lon": 77.5990, "tst": t0 + 60, "vel": 35, "alt": 915, "tid": "AR"},
        ]
        for pt in points:
            code, _, raw = self._req(
                "POST",
                "/api/owntracks?driverName=Arjun&deviceName=iPhone%2015&vehicleId=1",
                body=json.dumps(pt).encode(),
                token="",
                headers=headers,
            )
            self.assertEqual(code, 200)
            self.assertEqual(json.loads(raw), [])

        # Finalize the buffered drive
        code, _, raw = self._req(
            "POST",
            "/api/owntracks/finalize",
            body=json.dumps({"deviceId": "AR"}).encode(),
        )
        self.assertEqual(code, 200)
        finalized = json.loads(raw)["finalized"]
        self.assertEqual(len(finalized), 1)

        code, _, raw = self._req("GET", f"/api/data/trips/{finalized[0]}")
        self.assertEqual(code, 200)
        detail = json.loads(raw)
        self.assertEqual(detail["driverName"], "Arjun")
        self.assertEqual(detail["driverDevice"], "iPhone 15")
        self.assertEqual(len(detail["route"]), 3)
        self.assertIn("OwnTracks", detail["tags"])

    def test_fuel_fill_up_log_tank_to_tank_mileage_and_delete(self) -> None:
        # 1) Initial full tank at 10,000 km
        f1 = {"vehicleId": 1, "at": "2026-01-01T10:00:00Z", "odometerKm": 10000, "liters": 30.0, "priceTotal": 3000, "currency": "INR", "fullTank": True, "station": "HP", "driverName": "Dad"}
        # 2) Partial top-up at 10,200 km (10 L, Rs 1000)
        f2 = {"vehicleId": 1, "at": "2026-01-05T10:00:00Z", "odometerKm": 10200, "liters": 10.0, "priceTotal": 1000, "currency": "INR", "fullTank": False, "station": "IOC", "driverName": "Arjun"}
        # 3) Next full tank at 10,540 km (20 L, Rs 2000) -> 540 km / (10 + 20) L = 18.0 km/L, Rs 3000 / 540 km = 5.56/km
        f3 = {"vehicleId": 1, "at": "2026-01-10T10:00:00Z", "odometerKm": 10540, "liters": 20.0, "priceTotal": 2000, "currency": "INR", "fullTank": True, "station": "HP", "driverName": "Dad"}

        ids = []
        for f in (f1, f2, f3):
            code, _, raw = self._req("POST", "/api/fuel", body=json.dumps(f).encode(), headers={"Content-Type": "application/json"})
            self.assertEqual(code, 200)
            ids.append(json.loads(raw)["id"])

        code, _, raw = self._req("GET", "/api/fuel?vehicleId=1")
        self.assertEqual(code, 200)
        data = json.loads(raw)
        self.assertEqual(data["stats"]["fills"], 3)
        self.assertAlmostEqual(data["stats"]["totalLiters"], 60.0, places=2)
        self.assertAlmostEqual(data["stats"]["totalCost"], 6000.0, places=2)
        self.assertAlmostEqual(data["stats"]["avgKmPerL"], 18.0, places=2)
        self.assertAlmostEqual(data["stats"]["costPerKm"], 3000.0 / 540.0, places=2)
        newest = data["entries"][0]
        self.assertAlmostEqual(newest["mileageKmPerL"], 18.0, places=2)
        self.assertAlmostEqual(newest["distanceKm"], 540.0, places=1)

        code, _, raw = self._req("DELETE", f"/api/fuel/{ids[1]}")
        self.assertEqual(code, 200)
        self.assertTrue(json.loads(raw)["deleted"])
        self.assertEqual(json.loads(self._req("GET", "/api/fuel?vehicleId=1")[2])["stats"]["fills"], 2)

    def test_put_get_delete_sha_and_traversal(self) -> None:
        payload = self._sample_trip("t1", 1700000000000, 1, "Arjun", "Pixel", "A", "B", [])
        sha = server.blob_sha(payload)
        self.assertEqual(self._req("PUT", "/api/files/trips/t1.json.gz", body=payload, headers={"X-Hejje-Sha": sha})[0], 200)
        self.assertEqual(self._req("PUT", "/api/files/trips/t1.json.gz", body=payload, headers={"X-Hejje-Sha": "0" * 40})[0], 400)
        self.assertEqual(self._req("PUT", "/api/files/../config.json", body=b"bad")[0], 400)
        code, _, got = self._req("GET", "/api/files/trips/t1.json.gz")
        self.assertEqual(code, 200)
        self.assertEqual(got, payload)
        self.assertEqual(self._req("DELETE", "/api/files/trips/t1.json.gz")[0], 200)
        self.assertEqual(self._req("GET", "/api/files/trips/t1.json.gz")[0], 404)

    def test_export_tar_gz_and_disk_reconcile(self) -> None:
        t1 = self._sample_trip("exp-1", 1700000000000, 1, "Dad", "Phone", "Home", "Club", [])
        self._req("PUT", "/api/files/meta.json.gz", body=self._sample_meta())
        self._req("PUT", "/api/files/trips/exp-1.json.gz", body=t1)
        code, _, archive = self._req("GET", "/api/export")
        self.assertEqual(code, 200)
        with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as tf:
            self.assertEqual(sorted(tf.getnames()), ["hejje/meta.json.gz", "hejje/trips/exp-1.json.gz"])

        reopened_cfg = server.ServerConfig(self.data_dir, env_token=self.token)
        reopened = server.HomelabStore(self.data_dir, reopened_cfg)
        try:
            self.assertEqual(reopened.browse_summary()["totals"]["trips"], 1)
        finally:
            reopened.close()


if __name__ == "__main__":
    unittest.main()
