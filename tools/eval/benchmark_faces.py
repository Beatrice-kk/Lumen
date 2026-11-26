"""Run pinned YuNet and EdgeFace-S on locally supplied, pre-labeled public photos."""

import argparse
from itertools import combinations
import json
from pathlib import Path
import statistics
import time

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageEnhance, ImageFilter, ImageOps

from benchmark_search import json_at, normalized, verified

DETECTOR = "ebafce4e3c118d6554634be5c27ab333b4c047a9a8c3faf1d7cf93101c22f0f0"
RECOGNIZER = "a33dd1563a9bed8f4e2ba1665cb22361e2b46c76014d11fd22eae53499195522"
SAME_PERSON = 0.55
TEMPLATE = np.float32([
    [38.2946, 51.6963], [73.5318, 51.5014], [56.0252, 71.7366],
    [41.5493, 92.3655], [70.7299, 92.2041],
])


def session(path, threads):
    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    return ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])


def overlap(a, b):
    start = np.maximum(a[:2], b[:2])
    end = np.minimum(a[2:], b[2:])
    common = np.maximum(0, end - start).prod()
    return common / ((a[2:] - a[:2]).prod() + (b[2:] - b[:2]).prod() - common + 1e-9)


def detect(image, detector):
    width, height = image.size
    pw, ph = (width + 31) // 32 * 32, (height + 31) // 32 * 32
    bgr = np.asarray(image, dtype=np.float32)[..., ::-1].transpose(2, 0, 1)
    padded = np.zeros((1, 3, ph, pw), dtype=np.float32)
    padded[0, :, :height, :width] = bgr
    names = [out.name for out in detector.get_outputs()]
    output = dict(zip(names, detector.run(names, {"input": padded})))
    candidates = []
    for stride in (8, 16, 32):
        cls = output[f"cls_{stride}"].ravel().clip(0, 1)
        obj = output[f"obj_{stride}"].ravel().clip(0, 1)
        bbox = output[f"bbox_{stride}"].reshape(-1, 4)
        points = output[f"kps_{stride}"].reshape(-1, 5, 2)
        scores = np.sqrt(cls * obj)
        for i in np.flatnonzero(scores >= 0.8):
            row, column = divmod(i, pw // stride)
            origin = np.float32([column, row])
            center = (origin + bbox[i, :2]) * stride
            size = np.exp(bbox[i, 2:]) * stride
            box = np.concatenate([center - size / 2, center + size / 2])
            landmarks = (points[i] + origin) * stride
            candidates.append((float(scores[i]), box, landmarks))
    kept = []
    for candidate in sorted(candidates, key=lambda result: -result[0]):
        if all(overlap(candidate[1], old[1]) <= 0.3 for old in kept):
            kept.append(candidate)
    return [result for result in kept if (result[1][2:] - result[1][:2]).min() >= 40]


def align(image, landmarks):
    center = landmarks.mean(axis=0)
    goal = TEMPLATE.mean(axis=0)
    local = landmarks - center
    target = TEMPLATE - goal
    norm = (local * local).sum()
    a = (local * target).sum() / norm
    b = (local[:, 0] * target[:, 1] - local[:, 1] * target[:, 0]).sum() / norm
    rotation = np.float32([[a, -b], [b, a]])
    translation = goal - rotation @ center
    reverse = np.linalg.inv(rotation)
    affine = np.column_stack((reverse, -(reverse @ translation))).ravel()
    return image.transform((112, 112), Image.Transform.AFFINE, affine, Image.Resampling.BILINEAR)


def variant(image, condition):
    if condition == "original":
        return image, (1.0, 1.0), (0.0, 0.0)
    if condition == "low_light":
        return ImageEnhance.Brightness(image).enhance(0.25), (1.0, 1.0), (0.0, 0.0)
    if condition == "blur":
        return image.filter(ImageFilter.GaussianBlur(radius=3.0)), (1.0, 1.0), (0.0, 0.0)
    if condition == "distance":
        width, height = image.size
        small = image.resize((width // 4, height // 4), Image.Resampling.BILINEAR)
        left, top = (width - small.width) // 2, (height - small.height) // 2
        result = Image.new("RGB", image.size, (96, 96, 96))
        result.paste(small, (left, top))
        return result, (small.width / width, small.height / height), (left / width, top / height)
    raise ValueError(condition)


def target_face(detections, image, target, scale, offset, used):
    width, height = image.size
    anchor = (np.array(target["anchor"]) * scale + offset) * [width, height]
    choices = [
        (float(np.linalg.norm((box[:2] + box[2:]) / 2 - anchor)), i, result)
        for i, result in enumerate(detections)
        for box in [result[1]]
        if i not in used and (box[:2] <= anchor).all() and (anchor <= box[2:]).all()
    ]
    if not choices:
        return None
    _, index, detection = min(choices, key=lambda candidate: candidate[0])
    used.add(index)
    return detection


def pair_metrics(rows):
    same, different, across_years = [], [], []
    for a, b in combinations(rows, 2):
        score = float(np.dot(a["vector"], b["vector"]))
        if a["person"] == b["person"]:
            same.append(score)
            if a["year"] is not None and b["year"] is not None and abs(a["year"] - b["year"]) >= 8:
                across_years.append(score)
        else:
            different.append(score)
    return {
        "same_person_pairs": len(same), "same_person_accepted": sum(x >= SAME_PERSON for x in same),
        "different_person_pairs": len(different), "different_person_accepted": sum(x >= SAME_PERSON for x in different),
        "cross_year_pairs": len(across_years), "cross_year_accepted": sum(x >= SAME_PERSON for x in across_years),
        "median_same_person": statistics.median(same) if same else None,
        "max_different_person": max(different) if different else None,
    }


def evaluate(args):
    ort.disable_telemetry_events()
    detector = session(verified(args.models / "yunet.onnx", DETECTOR), args.threads)
    recognizer = session(verified(args.models / "edgeface_s.onnx", RECOGNIZER), args.threads)
    input_name = recognizer.get_inputs()[0].name
    rows, images = [], []
    for sample in json_at(args.manifest):
        path = verified(args.image_root / sample["file"], sample["sha256"])
        with Image.open(path) as raw:
            source = ImageOps.exif_transpose(raw).convert("RGB")
        source.thumbnail((1280, 1280), Image.Resampling.BILINEAR)
        for condition in ["original"] + sample.get("variants", []):
            photo, scale, offset = variant(source, condition)
            start = time.perf_counter()
            found = detect(photo, detector)
            used = set()
            matches = []
            for target in sample["targets"]:
                result = target_face(found, photo, target, scale, offset, used)
                match = {"person": target["person"], "year": target.get("year"), "found": result is not None}
                if result is not None:
                    score, box, landmarks = result
                    face = np.float32(align(photo, landmarks)).transpose(2, 0, 1)[None].copy()
                    vector = recognizer.run(None, {input_name: face})[0].ravel()
                    match.update(
                        score=score, face_width=round(float(box[2] - box[0]), 2),
                        quality=float(np.linalg.norm(vector)),
                    )
                    rows.append({
                        "sample": sample["id"], "variant": condition, "person": target["person"],
                        "year": target.get("year"), "vector": normalized(vector).tolist(),
                    })
                matches.append(match)
            images.append({
                "sample": sample["id"], "variant": condition, "tags": sample.get("tags", []),
                "detected": len(found), "targets": matches,
                "time_ms": round((time.perf_counter() - start) * 1000, 3),
            })
    originals = [row for row in rows if row["variant"] == "original"]
    probes = {(row["sample"], row["person"]): row for row in originals}
    conditions = {}
    for name in sorted({img["variant"] for img in images}):
        sample_images = [img for img in images if img["variant"] == name]
        targets = [target for img in sample_images for target in img["targets"]]
        condition_rows = [row for row in rows if row["variant"] == name]
        scores = [
            float(np.dot(row["vector"], probes[(row["sample"], row["person"])]["vector"]))
            for row in condition_rows if name != "original" and (row["sample"], row["person"]) in probes
        ]
        conditions[name] = {
            "photos": len(sample_images), "targets": len(targets),
            "detected_targets": sum(target["found"] for target in targets),
            "median_ms": statistics.median(img["time_ms"] for img in sample_images),
            "same_photo_pairs_accepted": sum(x >= SAME_PERSON for x in scores),
            "same_photo_pairs": len(scores),
        }
    report = {
        "models": {"YuNet": DETECTOR, "EdgeFace-S": RECOGNIZER},
        "backend": "ONNX Runtime CPUExecutionProvider", "threads": args.threads,
        "ort_version": ort.__version__, "same_person_threshold": SAME_PERSON,
        "conditions": conditions, "original_pairs": pair_metrics(originals), "images": images,
    }
    args.vectors.write_text(json.dumps(originals, indent=1), encoding="utf-8")
    args.report.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    print(json.dumps({key: report[key] for key in ("conditions", "original_pairs")}, indent=2))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("models", type=Path)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("image_root", type=Path)
    parser.add_argument("report", type=Path)
    parser.add_argument("vectors", type=Path)
    parser.add_argument("--threads", type=int, default=4)
    evaluate(parser.parse_args())


if __name__ == "__main__":
    main()
