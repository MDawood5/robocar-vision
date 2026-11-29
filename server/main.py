"""RoboCar Vision server.

Reads the ESP32-CAM MJPEG stream, then:
  * detects objects (YOLOv8n)
  * detects + recognises faces (OpenCV YuNet + SFace) and counts repeat visits
  * estimates how much of the room has been covered
and exposes everything to the Android app through a small JSON API.

Run:  uvicorn main:app --host 0.0.0.0 --port 8000
"""
import json
import os
import threading
import time
import urllib.request
from pathlib import Path

import cv2
import numpy as np
from fastapi import FastAPI, HTTPException
from fastapi.responses import Response, StreamingResponse
from pydantic import BaseModel

STREAM_URL = os.environ.get("CAR_STREAM_URL", "http://192.168.4.1:81/stream")
DATA = Path(os.environ.get("DATA_DIR", "data"))
THUMBS = DATA / "thumbs"
MODELS = Path("models")
FACE_MATCH = float(os.environ.get("FACE_MATCH", "0.363"))  # SFace cosine threshold
VISIT_GAP = float(os.environ.get("VISIT_GAP_SECONDS", "60"))  # absent this long = new visit
YOLO_EVERY = int(os.environ.get("YOLO_EVERY", "3"))  # run object detection every N frames
YOLO_CONF = float(os.environ.get("YOLO_CONF", "0.4"))
CELL_CM = 20.0  # coverage grid cell size
NEW_PLACE_DIST = 0.45  # histogram distance that counts as "a new place"

MODEL_URLS = {
    "face_detection_yunet_2023mar.onnx": "https://github.com/opencv/opencv_zoo/raw/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx",
    "face_recognition_sface_2021dec.onnx": "https://github.com/opencv/opencv_zoo/raw/main/models/face_recognition_sface/face_recognition_sface_2021dec.onnx",
}


def ensure_models():
    MODELS.mkdir(exist_ok=True)
    for name, url in MODEL_URLS.items():
        path = MODELS / name
        if not path.exists():
            print(f"Downloading {name} ...")
            urllib.request.urlretrieve(url, path)


class Vision:
    def __init__(self):
        DATA.mkdir(exist_ok=True)
        THUMBS.mkdir(parents=True, exist_ok=True)
        ensure_models()
        self.detector = cv2.FaceDetectorYN.create(
            str(MODELS / "face_detection_yunet_2023mar.onnx"), "", (320, 320), 0.8, 0.3, 5000
        )
        self.recognizer = cv2.FaceRecognizerSF.create(
            str(MODELS / "face_recognition_sface_2021dec.onnx"), ""
        )
        from ultralytics import YOLO

        self.yolo = YOLO("yolov8n.pt")

        self.lock = threading.Lock()
        self.jpeg = None
        self.connected = False
        self.fps = 0.0
        self.started = time.time()

        self.people = {}  # id -> dict
        self.objects = {}  # name -> dict
        self.objects_now = {}
        self.yolo_boxes = []
        self.places = []  # colour-histogram signatures of distinct views
        self.cells = set()  # grid cells reported by car telemetry
        self._last_place_check = 0.0
        self._last_save = time.time()
        self.load()

    # ---------- persistence ----------
    def load(self):
        f = DATA / "state.json"
        if not f.exists():
            return
        try:
            s = json.loads(f.read_text())
            for p in s.get("people", []):
                p["feats"] = [np.array(x, dtype=np.float32).reshape(1, -1) for x in p["feats"]]
                self.people[p["id"]] = p
            self.objects = s.get("objects", {})
        except Exception as e:  # corrupt file: start fresh
            print("Could not load state:", e)

    def save(self):
        with self.lock:
            people = []
            for p in self.people.values():
                q = dict(p)
                q["feats"] = [x.flatten().tolist() for x in p["feats"]]
                people.append(q)
            data = {"people": people, "objects": self.objects}
        (DATA / "state.json").write_text(json.dumps(data))

    def reset(self):
        with self.lock:
            self.people.clear()
            self.objects.clear()
            self.places.clear()
            self.cells.clear()
        for f in THUMBS.glob("*.jpg"):
            f.unlink()
        self.save()

    # ---------- faces ----------
    def _match(self, feat):
        best_id, best = None, 0.0
        for pid, p in self.people.items():
            for pf in p["feats"]:
                s = self.recognizer.match(feat, pf, cv2.FaceRecognizerSF_FR_COSINE)
                if s > best:
                    best_id, best = pid, s
        return best_id if best >= FACE_MATCH else None

    def _faces(self, frame, now):
        h, w = frame.shape[:2]
        self.detector.setInputSize((w, h))
        _, faces = self.detector.detect(frame)
        if faces is None:
            return
        for f in faces:
            x, y, bw, bh = [int(v) for v in f[:4]]
            score = float(f[-1])
            if bw < 40 or bh < 40:
                continue  # too small to recognise reliably
            feat = self.recognizer.feature(self.recognizer.alignCrop(frame, f))
            with self.lock:
                pid = self._match(feat)
                if pid is None:
                    pid = (max(self.people) + 1) if self.people else 1
                    self.people[pid] = {
                        "id": pid, "name": f"Person {pid}", "visits": 1,
                        "first_seen": now, "last_seen": now,
                        "feats": [feat.copy()], "thumb_v": 0, "best": 0.0,
                    }
                p = self.people[pid]
                if now - p["last_seen"] > VISIT_GAP:
                    p["visits"] += 1
                p["last_seen"] = now
                if len(p["feats"]) < 8 and len(p["feats"]) and \
                        self.recognizer.match(feat, p["feats"][-1], cv2.FaceRecognizerSF_FR_COSINE) < 0.6:
                    p["feats"].append(feat.copy())  # keep varied angles
                if score > p["best"] + 0.03 or p["thumb_v"] == 0:
                    pad = int(0.25 * max(bw, bh))
                    crop = frame[max(0, y - pad): y + bh + pad, max(0, x - pad): x + bw + pad]
                    if crop.size:
                        cv2.imwrite(str(THUMBS / f"{pid}.jpg"), crop)
                        p["best"] = score
                        p["thumb_v"] += 1
                label = p["name"]
            cv2.rectangle(frame, (x, y), (x + bw, y + bh), (255, 120, 0), 2)
            cv2.putText(frame, label, (x, max(15, y - 6)), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 120, 0), 2)

    # ---------- objects ----------
    def _objects(self, frame, now):
        res = self.yolo(frame, verbose=False, conf=YOLO_CONF)[0]
        boxes, counts = [], {}
        for b in res.boxes:
            name = res.names[int(b.cls[0])]
            x1, y1, x2, y2 = [int(v) for v in b.xyxy[0]]
            boxes.append((name, x1, y1, x2, y2))
            counts[name] = counts.get(name, 0) + 1
        with self.lock:
            self.yolo_boxes = boxes
            self.objects_now = counts
            for name, c in counts.items():
                o = self.objects.setdefault(name, {"name": name, "max_in_view": 0, "frames": 0, "last_seen": now})
                o["max_in_view"] = max(o["max_in_view"], c)
                o["frames"] += 1
                o["last_seen"] = now

    # ---------- coverage ----------
    def _place(self, frame, now):
        if now - self._last_place_check < 1.0:
            return
        self._last_place_check = now
        hsv = cv2.cvtColor(cv2.resize(frame, (64, 48)), cv2.COLOR_BGR2HSV)
        hist = cv2.calcHist([hsv], [0, 1], None, [12, 8], [0, 180, 0, 256])
        cv2.normalize(hist, hist, 1, 0, cv2.NORM_L1)
        hist = hist.astype(np.float32)
        with self.lock:
            if len(self.places) < 500 and all(
                cv2.compareHist(hist, h, cv2.HISTCMP_BHATTACHARYYA) > NEW_PLACE_DIST for h in self.places
            ):
                self.places.append(hist)

    def add_pose(self, x_cm, y_cm):
        with self.lock:
            self.cells.add((int(x_cm // CELL_CM), int(y_cm // CELL_CM)))

    # ---------- main loop ----------
    def run(self):
        while True:
            cap = cv2.VideoCapture(STREAM_URL)
            if not cap.isOpened():
                self.connected = False
                time.sleep(2)
                continue
            self.connected = True
            n, t0 = 0, time.time()
            while True:
                ok, frame = cap.read()
                if not ok:
                    break
                n += 1
                now = time.time()
                try:
                    self._faces(frame, now)
                    if n % YOLO_EVERY == 0:
                        self._objects(frame, now)
                    self._place(frame, now)
                except Exception as e:
                    print("processing error:", e)
                for name, x1, y1, x2, y2 in self.yolo_boxes:
                    cv2.rectangle(frame, (x1, y1), (x2, y2), (0, 200, 0), 2)
                    cv2.putText(frame, name, (x1, max(15, y1 - 6)), cv2.FONT_HERSHEY_SIMPLEX, 0.55, (0, 200, 0), 2)
                ok, buf = cv2.imencode(".jpg", frame, [cv2.IMWRITE_JPEG_QUALITY, 75])
                if ok:
                    with self.lock:
                        self.jpeg = buf.tobytes()
                if now - t0 >= 2:
                    self.fps = n / (now - t0)
                    n, t0 = 0, now
                if now - self._last_save > 10:
                    self._last_save = now
                    self.save()
            cap.release()
            self.connected = False
            time.sleep(1)


vision = Vision()
threading.Thread(target=vision.run, daemon=True).start()
app = FastAPI(title="RoboCar Vision")


@app.get("/stream")
def stream():
    def gen():
        last = None
        while True:
            with vision.lock:
                jpg = vision.jpeg
            if jpg is not None and jpg is not last:
                last = jpg
                yield b"--frame\r\nContent-Type: image/jpeg\r\n\r\n" + jpg + b"\r\n"
            time.sleep(0.03)

    return StreamingResponse(gen(), media_type="multipart/x-mixed-replace; boundary=frame")


@app.get("/api/stats")
def stats():
    now = time.time()
    with vision.lock:
        return {
            "connected": vision.connected,
            "fps": round(vision.fps, 1),
            "uptime_s": int(now - vision.started),
            "people_total": len(vision.people),
            "people_in_view": sum(1 for p in vision.people.values() if now - p["last_seen"] < 3),
            "visits_total": sum(p["visits"] for p in vision.people.values()),
            "object_types": len(vision.objects),
            "objects_in_view": sum(vision.objects_now.values()),
            "places_visited": len(vision.places),
            "cells_covered": len(vision.cells),
            "area_m2": round(len(vision.cells) * (CELL_CM / 100) ** 2, 2),
        }


@app.get("/api/people")
def people():
    with vision.lock:
        out = [
            {k: p[k] for k in ("id", "name", "visits", "first_seen", "last_seen", "thumb_v")}
            for p in vision.people.values()
        ]
    return sorted(out, key=lambda p: -p["visits"])


@app.get("/api/people/{pid}/thumb")
def thumb(pid: int):
    f = THUMBS / f"{pid}.jpg"
    if not f.exists():
        raise HTTPException(404)
    return Response(f.read_bytes(), media_type="image/jpeg")


class Name(BaseModel):
    name: str


@app.post("/api/people/{pid}/name")
def rename(pid: int, body: Name):
    with vision.lock:
        if pid not in vision.people:
            raise HTTPException(404)
        vision.people[pid]["name"] = body.name.strip()[:40] or f"Person {pid}"
    vision.save()
    return {"ok": True}


@app.delete("/api/people/{pid}")
def forget(pid: int):
    with vision.lock:
        vision.people.pop(pid, None)
    (THUMBS / f"{pid}.jpg").unlink(missing_ok=True)
    vision.save()
    return {"ok": True}


@app.get("/api/objects")
def objects():
    with vision.lock:
        return sorted(vision.objects.values(), key=lambda o: -o["max_in_view"])


class Pose(BaseModel):
    x_cm: float
    y_cm: float


@app.post("/api/telemetry")
def telemetry(p: Pose):
    """Optional: the car (or its controller) posts its position to measure real area covered."""
    vision.add_pose(p.x_cm, p.y_cm)
    return {"ok": True}


@app.post("/api/reset")
def reset():
    vision.reset()
    return {"ok": True}
