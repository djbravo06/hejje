# Hejje Homelab Server

Self-hosted storage, multi-device sync server, and full web dashboard for **Hejje Guruthu**.

Host this on your home lab (Raspberry Pi, Proxmox, Unraid, TrueNAS, Synology, or any Linux/macOS/Windows machine) so multiple phones — for example **your phone** and **your dad's phone** — can connect together, store every trip, vehicle, OBD reading, place, tag and saved segment, and browse everything from a browser.

- **Zero external dependencies** (Python 3.10+ stdlib only)
- **First-run Initialization UI** to configure server name, access token, units (`km`/`mi`), and device registration rules right in your browser
- **Full Garage & Drive Browser**: browse every vehicle you own, see each trip's route coloured by speed, speed & elevation charts, OBD-II engine stats, notes, tags, and **which driver & phone recorded every drive**
- **Safe two-way sync** (identical SHA-1 content-hash diffing to Hejje's GitHub backup; deletions from another phone wait for confirmation)
- **Multi-arch Docker image** (`linux/amd64`, `linux/arm64`) published to GHCR on every new GitHub release

## Quick start (Docker Compose)

```sh
cd server
docker compose up -d --build
```

Then open `http://<your-homelab-ip>:8420` in your browser and complete the **Setup Wizard** (choose a server name, units, and generate or enter your access token).

Or pull the prebuilt image from a release:

```sh
docker run -d \
  --name hejje-server \
  --restart unless-stopped \
  -p 8420:8420 \
  -v $(pwd)/data:/data \
  ghcr.io/usr-canis/hejje-server:latest
```

### Headless setup (optional)

Set `HEJJE_TOKEN` (and optionally `HEJJE_SERVER_NAME`, `HEJJE_UNITS=km|mi`) in `.env` or environment variables to skip the first-run wizard and initialize immediately.

## Quick start (Python directly)

```sh
cd server
python3 server.py --port 8420 --data-dir ./data
```

## Connecting multiple phones (you + dad)

On **each** phone:

1. Open **Hejje → Settings → Backup → Storage & homelab**.
2. Select **Device + Homelab**.
3. Enter:
   - **Server URL**: e.g. `http://192.168.1.50:8420` (on home Wi-Fi) or your Tailscale/HTTPS URL (e.g. `https://hejje.home.arpa`).
   - **Access token**: the token you created in the setup wizard (or `HEJJE_TOKEN`).
   - **Driver name**: e.g. `Arjun` on your phone and `Dad` on his.
   - **This phone's name**: e.g. `Pixel 8` on yours and `Dad's S24` on his.
4. Tap **Save and connect**.
5. Use **Transfer & sync**:
   - **Device → Homelab** sends all local data from that phone to the server (without deleting another phone's data).
   - **Homelab → Device** downloads and merges trips, vehicles, places, tags, and segments from the homelab onto that phone.
   - **Sync both ways** brings changes from other phones and sends this phone's changes.

Every synced drive shows **which driver and phone recorded it** on both phones and in the web dashboard.

## Remote access & HTTPS

For connecting outside your home Wi-Fi, put this server behind:

- **Tailscale / WireGuard** (recommended — private encrypted mesh network, no port forwarding), or
- A reverse proxy with TLS (Caddy, Nginx Proxy Manager, Traefik, Cloudflare Tunnel).

## Backups

Everything lives in `data/`:

- `data/config.json` — server settings & access token (`chmod 600`)
- `data/hejje-homelab.db` — SQLite index (devices, file hashes, cached trip stats, sync activity)
- `data/files/meta.json.gz` — shared vehicles, OBD adapters, places, tags, saved segments
- `data/files/trips/<uuid>.json.gz` — one gzipped file per trip

You can also click **Download archive** in the web dashboard (**Files & Settings**) to grab a `.tar.gz` snapshot.

## iPhone & Android GPX / OwnTracks support

In addition to the native Hejje Android app sync, the server accepts drives from **any** iPhone or Android tracker:

### Web app on iPhone (PWA)
Open `http://<your-server-ip>:8420` (or your Tailscale/HTTPS URL) in Safari, optionally check **Remember token on this device**, then tap **Share → Add to Home Screen**. It opens fullscreen like an app.

### OwnTracks (iOS & Android — with offline garage buffering)
OwnTracks automatically queues points locally on the phone when you lose signal (underground garage, tunnel, rural roads) and uploads them in order with their original timestamps once back online:

1. Install **OwnTracks** from the App Store (iPhone) or Play Store (Android).
2. Set Mode to **HTTP**.
3. Set **URL** to:
   ```
   http://<your-server-ip>:8420/api/owntracks?driverName=YourName&deviceName=iPhone&vehicleId=1
   ```
4. Turn on **Authentication** and enter your server access token as the **Password** (any username works, e.g. `hejje`).
5. Drives auto-finalize into normal Hejje trips after 15 minutes parked (or immediately via `POST /api/owntracks/finalize`).

### GPX upload (iOS, Android, or Web UI)
Upload `.gpx` tracks from **Files & settings → Import GPX** in the web dashboard, or directly via HTTP:

```sh
curl -X POST "http://<your-server-ip>:8420/api/import/gpx?driverName=Arjun&deviceName=iPhone&vehicleId=1" \
  -H "Authorization: Bearer <TOKEN>" \
  -H "Content-Type: application/gpx+xml" \
  --data-binary @drive.gpx
```

Imported trips are saved in native Hejje format (`trips/<uuid>.json.gz`) and sync straight to every connected Android phone too.

## Running tests

```sh
python3 -m unittest discover -s server -p 'test_*.py' -v
```
