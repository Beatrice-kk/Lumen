"""Measure the production Lumen encoder pairs on a fixed, labeled local image library."""

import argparse
import hashlib
import json
from pathlib import Path
import statistics
import time

import numpy as np
import onnxruntime as ort
from PIL import Image, ImageOps

MODELS = {
    "fast": {
        "revision": "5eca4f3a8eb045c138d7dbadc9a478735a279fbd",
        "visual_int8.onnx": "17755a1228aee44f4274eadac14a600a5e45ab9f6325b6ad070b5d0d75e05073",
        "textual_int8.onnx": "e1631f9b00b2a14e5b268a9c73000b1eec3c79bd7d4876ce10fe4f0de1a03b1e",
        "vocab.json": "5047b556ce86ccaf6aa22b3ffccfc52d391ea4accdab9c2f2407da5b742d4363",
        "merges.txt": "9fd691f7c8039210e0fced15865466c65820d09b63988b0174bfe25de299051a",
    },
    "accurate": {
        "revision": "a04c26dcc208923ac1c0c4e7126be041ff65ce49",
        "visual.tflite": "b358184561275f176135257853e9927dd5fa0ca6e9cd3f52c63572d5a9740951",
        "textual_int8.onnx": "6fdbedc85c54262bcbf380cfb048f03e10cf07237333fe4ca1e204a8f954d608",
        "gemma_bpe.bin": "e9163029a76e66dadb07afd9373531a24687e25d7a027f65d13a2977331f53c2",
    },
}


def verified(path, digest):
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != digest:
            raise ValueError(f"Unexpected SHA-256: {path.name}")
    return path


def normalized(vector):
    vector = np.asarray(vector, dtype=np.float32).ravel()
    length = np.linalg.norm(vector)
    if not (np.isfinite(length) and length > 0):
        raise ValueError("Invalid encoder embedding")
    return vector / length


def pixels(path, fast):
    size = 224
    with Image.open(path) as image:
        image = ImageOps.exif_transpose(image).convert("RGB")
        image.thumbnail((320, 320), Image.Resampling.BILINEAR)
        if fast:
            scale = size / min(image.size)
            width, height = (max(size, int(axis * scale + 0.5)) for axis in image.size)
            image = image.resize((width, height), Image.Resampling.BILINEAR)
            left, top = (width - size) // 2, (height - size) // 2
            image = image.crop((left, top, left + size, top + size))
        else:
            image = image.resize((size, size), Image.Resampling.BILINEAR)
        rgb = np.asarray(image, dtype=np.float32) / 255
    mean = np.float32([0.48145466, 0.4578275, 0.40821073] if fast else [0.5] * 3)
    std = np.float32([0.26862954, 0.26130258, 0.27577711] if fast else [0.5] * 3)
    return ((rgb - mean) / std).transpose(2, 0, 1)[None].copy()


def onnx_encoder(path, threads):
    options = ort.SessionOptions()
    options.intra_op_num_threads = threads
    options.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
    session = ort.InferenceSession(str(path), options, providers=["CPUExecutionProvider"])
    name, kind = session.get_inputs()[0].name, session.get_inputs()[0].type
    types = {"tensor(float)": np.float32, "tensor(int64)": np.int64, "tensor(int32)": np.int32}
    return lambda value: normalized(session.run(None, {name: np.asarray(value, dtype=types[kind])})[0])


def tflite_encoder(path, threads):
    from ai_edge_litert.interpreter import Interpreter

    runtime = Interpreter(model_path=str(path), num_threads=threads)
    runtime.allocate_tensors()
    source = runtime.get_input_details()[0]
    target = runtime.get_output_details()[0]

    def encode(value):
        runtime.set_tensor(source["index"], value.reshape(source["shape"]))
        runtime.invoke()
        return normalized(runtime.get_tensor(target["index"]))

    return encode


def json_at(path):
    return json.loads(path.read_text(encoding="utf-8"))


def evaluate(tier, model_dir, manifest, image_root, query_groups, tokens, threads):
    ort.disable_telemetry_events()
    spec = MODELS[tier]
    for name, digest in spec.items():
        if name != "revision":
            verified(model_dir / name, digest)
    samples = json_at(manifest)
    paths = [verified(image_root / row["file"], row["sha256"]) for row in samples]
    fast = tier == "fast"
    visual = (
        onnx_encoder(model_dir / "visual_int8.onnx", threads)
        if fast else tflite_encoder(model_dir / "visual.tflite", threads)
    )
    textual = onnx_encoder(model_dir / "textual_int8.onnx", threads)

    visual(pixels(paths[0], fast))
    vectors, image_ms = [], []
    for path in paths:
        start = time.perf_counter()
        vectors.append(visual(pixels(path, fast)))
        image_ms.append((time.perf_counter() - start) * 1000)
    database = np.stack(vectors)
    # Embeddings.append packs each normalized row into signed 8-bit codes plus one scale.
    scales = np.max(np.abs(database), axis=1) / 127
    database = np.clip(np.floor(database / scales[:, None] + 0.5), -127, 127)
    textual([next(iter(tokens.values()))])
    by_query = []
    for group in query_groups:
        relevant = np.asarray([group["label"] in sample["labels"] for sample in samples], dtype=bool)
        if not relevant.any() or relevant.all():
            raise ValueError(f"Query needs positive and negative examples: {group['label']}")
        for language in ("zh", "en", "en_alt"):
            if language not in group:
                continue
            query = group[language]
            before = time.perf_counter()
            text = textual([tokens[query]])
            scores = (database @ text) * scales
            order = np.lexsort((-np.arange(len(scores)), -scores))
            ordered = scores[order]
            cutoff = ordered[0] - 0.5 * (ordered[0] - ordered[len(order) // 2])
            kept = order[ordered >= cutoff][:500]
            duration = (time.perf_counter() - before) * 1000
            row = {
                "label": group["label"], "language": language, "query": query,
                "relevant": int(relevant.sum()), "time_ms": round(duration, 3),
                "top1": bool(relevant[order[0]]),
                "recall_at_5": float(relevant[order[:5]].sum() / relevant.sum()),
                "recall_at_10": float(relevant[order[:10]].sum() / relevant.sum()),
                "precision_at_5": float(relevant[order[:5]].mean()),
                "precision_at_10": float(relevant[order[:10]].mean()),
                "cutoff_hits": len(kept),
                "cutoff_precision": float(relevant[kept].mean()),
                "top10": [
                    {"id": samples[i]["id"], "score": round(float(scores[i]), 6), "relevant": bool(relevant[i])}
                    for i in order[:10]
                ],
            }
            by_query.append(row)
    summary = {}
    for language in ("zh", "en"):
        rows = [row for row in by_query if row["language"] == language]
        metrics = ("top1", "recall_at_5", "recall_at_10", "precision_at_5", "precision_at_10", "cutoff_precision")
        summary[language] = {
            "queries": len(rows),
            **{key: round(statistics.mean(row[key] for row in rows), 4) for key in metrics},
            "median_time_ms": round(statistics.median(row["time_ms"] for row in rows), 3),
        }
    return {
        "tier": tier, "revision": spec["revision"], "samples": len(samples), "embedded": len(database),
        "backend": "Windows CPU, ORT" if fast else "Windows CPU, LiteRT image + ORT text",
        "ort_version": ort.__version__, "threads": threads,
        "image_median_ms": round(statistics.median(image_ms), 3),
        "summary": summary, "queries": by_query,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("tier", choices=MODELS)
    parser.add_argument("models", type=Path)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("queries", type=Path)
    parser.add_argument("tokens", type=Path)
    parser.add_argument("output", type=Path)
    parser.add_argument("--image-root", type=Path)
    parser.add_argument("--threads", type=int, default=4)
    args = parser.parse_args()
    result = evaluate(
        args.tier, args.models, args.manifest, args.image_root or args.manifest.parent,
        json_at(args.queries), json_at(args.tokens), args.threads,
    )
    args.output.write_text(json.dumps(result, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result["summary"], indent=2))


if __name__ == "__main__":
    main()
