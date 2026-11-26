# Lumen CN desktop model evaluation

The search fixture uses 64 visually reviewed [Open Images validation photos](https://storage.googleapis.com/openimages/web/download_v7.html). Each manifest row carries the original Flickr source, creator, CC BY 2.0 license, primary download URL, SHA-256 and judged labels. Only the manifest is kept here. The image and model files live in the local benchmark folder.

Relevant images were selected against the queries before either model was run. The labels describe a prominent visible subject or scene. Photos of teams lining up, parked cars, similar foods and street scenes help distinguish broad object queries from specific scene queries. The set is small and hand-curated.

## Reproduce the search run

Download each `search-manifest.json` entry's `download` into the relative `file` path beneath an image directory. The script verifies every SHA‑256. For the models use the revisions and file digests in `benchmark_search.py`, which match the pinned `ModelCatalog` entries in lumen-ai. Use the corresponding Fast and Accurate model directories. The desktop run used Python 3.12, NumPy 2.3.5, Pillow 12.0.0, ONNX Runtime 1.28.0, LiteRT 2.3.0 and flatbuffers 25.12.19.

After the normal Debug build, set `$tokenizerCp` to the composite build's lumen-ai runtime `classes.jar`, Kotlin stdlib 2.4.21 and a JVM `org.json` jar, joined with the platform classpath separator. On Windows run the following from this directory for each tier, with `$tier` set to `fast` or `accurate`.

```powershell
java -cp $tokenizerCp SearchTokens.java $tier $modelDir search-queries.json "$work/tokens-$tier.json"
python benchmark_search.py $tier $modelDir search-manifest.json search-queries.json "$work/tokens-$tier.json" "$work/search-$tier.json" --image-root $imageDir
```

`SearchTokens.java` calls the compiled app-library tokenizer. The desktop harness uses the same encoder files, 320-pixel thumbnail target, 224-pixel tensor layout, model normalization, approximate Android resizing with Pillow, per-vector 8-bit search storage and the app's relative score cutoff. It measures semantic retrieval without OCR, names, captions or the people ranking pass. Android camera decoders and device GPU/NPU runtimes are outside this run.

## November 27, 2026 result

Windows Core i7-13700H, four CPU threads. Both tiers embedded 64 of 64 images. Numbers are macro averages across 19 main queries in each language. The separate English `soccer` query appears in the raw results.

| Tier | Query | Top-1 hit | Recall@5 | Recall@10 | Precision@5 | Precision@10 | Median query |
| --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Fast, OpenCLIP | Chinese | 5.3% | 14.9% | 21.2% | 9.5% | 7.4% | 8.9 ms |
| Fast, OpenCLIP | English | 73.7% | 79.9% | 94.3% | 62.1% | 38.4% | 8.7 ms |
| Accurate, SigLIP 2 | Chinese | 89.5% | 81.4% | 95.5% | 63.2% | 39.0% | 18.9 ms |
| Accurate, SigLIP 2 | English | 94.7% | 90.4% | 100% | 69.5% | 41.1% | 19.6 ms |

Median thumbnail decode plus image inference was 19.5 ms for Fast and 181.9 ms for Accurate. With the app-style cutoff Fast's Chinese precision was 6.3% and Accurate's was 67.2%. Fast ranked noodle bowls ahead of soccer results for `足球`. Accurate retrieved the soccer photos first and ranked a noodle photo first for `下雨天的街道`. The latter was one of two Accurate Chinese queries with an irrelevant top hit. Both tokenizers produced non-padding Chinese input. The gap is in retrieval on this set.

The app uses the existing Accurate embeddings for Chinese. For Fast, unquoted Han queries without Latin text use the available exact lookup channels and show guidance on the Accurate tier. Mixed queries with Latin content still use semantic search. This dispatch and guidance use the existing model files, scoring thresholds and indexes.
