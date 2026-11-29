# RoboCar Vision

Your ESP32-CAM car streams video. A PC server analyses it (objects, faces, coverage), and an Android app shows the results live.

```
ESP32-CAM car --MJPEG over WiFi--> PC server (Python) --JSON + annotated video--> Android app
```

## 1. Run the server (on a PC on the same WiFi as the car and phone)

```bash
cd server
pip install -r requirements.txt
set CAR_STREAM_URL=http://<car-ip>:81/stream      # Windows
export CAR_STREAM_URL=http://<car-ip>:81/stream   # Linux/Mac
uvicorn main:app --host 0.0.0.0 --port 8000
```

First start downloads the face models (~40 MB) and YOLOv8n automatically.
Open `http://localhost:8000/stream` in a browser to check the annotated video, and
`http://localhost:8000/api/stats` to check the numbers.

Optional settings (environment variables): `FACE_MATCH` (default 0.363, raise if different
people get merged... lower if the same person is split), `VISIT_GAP_SECONDS` (60), `YOLO_EVERY` (3),
`YOLO_CONF` (0.4), `DATA_DIR` (data).

## 2. Get the APK

**Option A - GitHub (no Android Studio needed):** create a GitHub repo, push this whole folder,
open the Actions tab, run "Build APK", and download `robocar-vision-apk` (contains `app-debug.apk`).

**Option B - Android Studio:** open the `android/` folder, wait for the Gradle sync,
then Build > Build APK(s). Output: `android/app/build/outputs/apk/debug/app-debug.apk`.

Copy the APK to your phone and install it (allow "install unknown apps").

## 3. Use the app

Open it, tap **Server**, and enter `<pc-ip>:8000` (find the PC IP with `ipconfig` / `ip a`).
You get live annotated video, people with visit counts (tap one to rename or forget it),
objects seen, and coverage numbers.

## What the numbers mean

- **Unique people / visits**: each face gets an embedding. A new person is created when no stored
  face matches. A *visit* is counted when someone reappears after being gone for `VISIT_GAP_SECONDS`.
- **Objects**: YOLOv8n (80 everyday classes). "x3 (max at once)" is the most of that object seen in a
  single frame, a safe estimate of how many exist, since the car may see the same chair many times.
- **Distinct places (rough)**: counts visually different views the car has seen. It is a proxy, not a map.
- **Area covered**: accurate only if the car reports its position. POST `{"x_cm": 120, "y_cm": 40}`
  to `http://<pc-ip>:8000/api/telemetry` (from wheel encoders or dead-reckoning). The server marks
  20 cm grid cells as visited.

## Privacy

Face data is biometric. Only store faces of people who know and agree. Data lives in `server/data/`.
"Forget this face" and "Reset" in the app delete it, and nothing leaves your own network.
