package com.subhashh.lumen.eval

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.os.Debug
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.subhashh.lumen.ai.AiModel
import com.subhashh.lumen.ai.FaceGrouping
import com.subhashh.lumen.ai.FaceModel
import com.subhashh.lumen.ai.FaceReader
import com.subhashh.lumen.ai.FaceStore
import com.subhashh.lumen.ai.LumenAiEngine
import com.subhashh.lumen.ai.ModelCatalog
import com.subhashh.lumen.ai.ModelDownloads
import com.subhashh.lumen.ai.ModelFile
import com.subhashh.lumen.ai.ModelPack
import com.subhashh.lumen.ai.Models
import com.subhashh.lumen.ai.NewFace
import com.subhashh.lumen.ai.Npu
import com.subhashh.lumen.ai.NpuFile
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlin.math.roundToInt

/** Fixed public fixtures only. Models are opened read-only and grouping uses fresh scratch databases. */
@OptIn(LumenAiEngine::class)
@RunWith(AndroidJUnit4::class)
class ModelDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val power = context.getSystemService(PowerManager::class.java)

    @Test fun accurateSearch() = search(ModelCatalog.Accurate)

    @Test fun fastSearch() = search(ModelCatalog.Fast)

    private fun search(model: AiModel) = fixtures { zip ->
        val recorded = Models.processor(context, ModelPack.Search)
        val active = ModelDownloads.installed(context)
        val npu = if (model == ModelCatalog.Accurate && recorded == "NPU") {
            Npu.imageFiles(context, model)?.firstOrNull()?.let { NpuFile(context, verify(model.dir(context), it)) }
        } else null
        val gpu = model == active && recorded == "GPU" && npu == null
        val dir = model.dir(context)
        for (file in model.files.filterNot { it.optional || (npu != null && it.name == model.spec.visualFile) }) {
            verify(dir, file)
        }
        val before = resources()
        val manifest = zip.json("search-manifest.json")
        val inputs = (0 until manifest.length()).map { manifest.getJSONObject(it) }
        val images = ArrayList<FloatArray>()
        val encodeMs = ArrayList<Long>()
        com.subhashh.lumen.ai.OnnxEmbedder(dir, model.spec, threads = 4, gpu = gpu, npu = npu).use { encoder ->
            for (row in inputs) {
                val image = zip.image("search/" + row.getString("file"), row.getString("sha256"), 320)
                try {
                    val start = SystemClock.elapsedRealtime()
                    images += encoder.embedImage(image)
                    encodeMs += SystemClock.elapsedRealtime() - start
                } finally {
                    image.recycle()
                }
            }
            val queries = zip.json("search-queries.json")
            val queryMs = ArrayList<Long>()
            var chineseTop = 0
            var englishTop = 0
            for (i in 0 until queries.length()) {
                val query = queries.getJSONObject(i)
                val label = query.getString("label")
                val relevant = inputs.indices.filter { inputs[it].getJSONArray("labels").toStringList().contains(label) }.toSet()
                for (lang in listOf("zh", "en")) {
                    val start = SystemClock.elapsedRealtime()
                    val vector = encoder.embedText(query.getString(lang))
                    val ranked = images.indices.sortedByDescending { dot(images[it], vector) }
                    val elapsed = SystemClock.elapsedRealtime() - start
                    queryMs += elapsed
                    val top = ranked.first() in relevant
                    if (top && lang == "zh") chineseTop++
                    if (top && lang == "en") englishTop++
                    report("search model=${model.id} label=$label lang=$lang top1=$top " +
                        "recall5=${ranked.take(5).count(relevant::contains)}/${relevant.size} " +
                        "recall10=${ranked.take(10).count(relevant::contains)}/${relevant.size} ms=$elapsed")
                }
            }
            report("search_summary model=${model.id} revision=${model.commit} active=${active?.id} " +
                "visual=${if (npu != null) "NPU" else if (gpu) "GPU" else "CPU"} text=CPU images=${images.size}/${inputs.size} " +
                "top1zh=$chineseTop/${queries.length()} top1en=$englishTop/${queries.length()} " +
                "firstImageMs=${encodeMs.first()} typicalImageMs=${encodeMs.drop(1).median()} " +
                "firstQueryMs=${queryMs.first()} typicalQueryMs=${queryMs.drop(1).median()} resourcesBefore=$before resourcesAfter=${resources()}")
            if (zip.getEntry("supplemental-search.json") != null) {
                val extra = zip.json("supplemental-search.json")
                for (i in 0 until extra.length()) {
                    val row = extra.getJSONObject(i)
                    val references = row.optJSONArray("positiveIds")?.toStringList().orEmpty()
                    val relevant = inputs.indices.filter { inputs[it].getString("id") in references }.toSet()
                    val file = row.optString("image").takeIf { it.isNotEmpty() }
                    val candidate = file?.let {
                        val bitmap = zip.image(it, row.getString("sha256"), 320)
                        try { encoder.embedImage(bitmap) } finally { bitmap.recycle() }
                    }
                    val trial = if (candidate == null) images else images + listOf(candidate)
                    for (lang in listOf("zh", "en")) {
                        val vector = encoder.embedText(row.getString(lang))
                        val top = trial.indices.maxBy { dot(trial[it], vector) }
                        val matches = top in relevant || (candidate != null && top == images.size)
                        report("search_supplemental model=${model.id} label=${row.getString("label")} lang=$lang top1=$matches")
                    }
                }
            }
        }
        assertEquals(64, images.size)
    }

    @Test fun adafaceRecognitionAndGrouping() = fixtures { zip ->
        val recognizer = checkNotNull(FaceModel.accurate(context))
        val dir = FaceModel.dir(context)
        val detector = FaceModel.files(context).first { it.name == "yunet.onnx" }
        verify(dir, detector)
        recognizer.files.forEach { verify(dir, it) }
        val rows = zip.json("face-manifest.json")
        val photos = ArrayList<List<FaceReader.Found>>()
        val targets = ArrayList<Target>()
        val reported = arrayOf("side", "distance", "group", "portrait").associateWith { IntArray(2) }
        val variants = arrayOf("low_light", "small_face").associateWith { IntArray(2) }
        val readMs = ArrayList<Long>()
        var originalTargets = 0
        var noFaceImages = 0
        var falsePositiveImages = 0
        var unusableVectors = 0
        val before = resources()
        FaceReader(context, dir, threads = 4, recognizer = recognizer).use { reader ->
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val original = zip.image("faces/" + row.getString("file"), row.getString("sha256"), FaceReader.ReadSide)
                val faces = try {
                    val start = SystemClock.elapsedRealtime()
                    reader.read(original).also {
                        readMs += SystemClock.elapsedRealtime() - start
                        if (row.optJSONArray("variants") != null) {
                            val anchor = row.getJSONArray("targets").getJSONObject(0).getJSONArray("anchor")
                            val x = anchor.getDouble(0)
                            val y = anchor.getDouble(1)
                            for ((key, counts) in variants) {
                                val far = key == "small_face"
                                val image = distorted(original, far)
                                val hit = try {
                                    val tx = if (far) x * 0.25 + 0.375 else x
                                    val ty = if (far) y * 0.25 + 0.375 else y
                                    reader.read(image).any { found ->
                                        tx in found.box[0].toDouble()..found.box[2].toDouble() &&
                                            ty in found.box[1].toDouble()..found.box[3].toDouble()
                                    }
                                } finally {
                                    image.recycle()
                                }
                                if (hit) counts[0]++
                                counts[1]++
                            }
                        }
                    }
                } finally {
                    original.recycle()
                }
                photos += faces
                val people = row.getJSONArray("targets")
                if (people.length() == 0) {
                    noFaceImages++
                    if (faces.isNotEmpty()) falsePositiveImages++
                }
                val claimed = HashSet<Int>()
                for (t in 0 until people.length()) {
                    originalTargets++
                    val person = people.getJSONObject(t)
                    val anchor = person.getJSONArray("anchor")
                    val x = anchor.getDouble(0)
                    val y = anchor.getDouble(1)
                    val detected = faces.indices.firstOrNull { f ->
                        val box = faces[f].box
                        f !in claimed && x in box[0].toDouble()..box[2].toDouble() && y in box[1].toDouble()..box[3].toDouble()
                    }
                    for (tag in row.optJSONArray("tags")?.toStringList().orEmpty()) {
                        reported[tag]?.also { counts -> counts[1]++; if (detected != null) counts[0]++ }
                    }
                    if (detected != null) {
                        claimed += detected
                        val v = faces[detected].vector
                        if (v.any { !it.isFinite() } || dot(v, v) < 0.9f) unusableVectors++
                        else targets += Target(i, detected, person.getString("person"), person.getInt("year"), v)
                    }
                }
            }
        }
        report("faces_model active=${FaceModel.recognizer(context).id} evaluator=${recognizer.id} " +
            "recorded=${Models.processor(context, ModelPack.Faces)} detector=CPU recognizer=NPU " +
            "detected=${targets.size + unusableVectors}/$originalTargets invalidVector=$unusableVectors negatives=$falsePositiveImages/$noFaceImages " +
            "firstMs=${readMs.first()} typicalMs=${readMs.drop(1).median()} resourcesBefore=$before resourcesAfter=${resources()}")
        for ((tag, counts) in reported) report("faces_detection $tag=${counts[0]}/${counts[1]}")
        for ((tag, counts) in variants) report("faces_synthetic $tag=${counts[0]}/${counts[1]}")
        val pairs = targets.indices.flatMap { a -> (a + 1 until targets.size).map { b -> targets[a] to targets[b] } }
        val same = pairs.filter { it.first.person == it.second.person }
        val different = pairs.filterNot { it.first.person == it.second.person }
        val crossYear = same.filter { kotlin.math.abs(it.first.year - it.second.year) >= 8 }
        for ((kind, subset) in listOf("same" to same, "crossYear" to crossYear, "different" to different)) {
            val scores = subset.map { (a, b) -> dot(a.vector, b.vector) }.sorted()
            if (scores.isNotEmpty()) report("faces_similarity kind=$kind pairs=${scores.size} " +
                "min=${scores.first()} median=${scores[scores.size / 2]} max=${scores.last()} " +
                "threshold=${recognizer.samePerson} above=${scores.count { it >= recognizer.samePerson }}")
        }
        for (incremental in listOf(false, true)) {
            scratchStore { store ->
                val start = SystemClock.elapsedRealtime()
                val ids = ArrayList<List<Long>>()
                var newest = 0L
                for ((i, faces) in photos.withIndex()) {
                    ids += store.put(i.toLong() + 1, 1L, faces.map { NewFace(it.box, it.vector, it.quality) }, recognizer.id)
                    if (incremental) newest = FaceGrouping.run(store, recognizer, newest)
                }
                if (!incremental) FaceGrouping.run(store, recognizer)
                val groups = photos.indices.flatMap { i -> store.facesIn(i.toLong() + 1) }.associate { it.id to it.person }
                fun group(t: Target) = groups[ids[t.photo][t.ordinal]]
                fun joins(a: Target, b: Target): Boolean = group(a)?.let { it == group(b) } == true
                report("faces_grouping incremental=$incremental sameSplit=${same.count { (a, b) -> !joins(a, b) }}/${same.size} " +
                    "mixed=${different.count { (a, b) -> joins(a, b) }}/${different.size} " +
                    "unassigned=${targets.count { group(it) == null }}/${targets.size} ms=${SystemClock.elapsedRealtime() - start}")
            }
        }
        assertTrue("Expected usable public face detections", targets.isNotEmpty())
    }

    private data class Target(val photo: Int, val ordinal: Int, val person: String, val year: Int, val vector: FloatArray)

    private fun distorted(original: Bitmap, far: Boolean): Bitmap {
        val result = Bitmap.createBitmap(original.width, original.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        if (far) {
            canvas.drawColor(Color.rgb(96, 96, 96))
            val left = original.width * 3 / 8
            val top = original.height * 3 / 8
            canvas.drawBitmap(original, null, Rect(left, top, original.width - left, original.height - top), paint)
        } else {
            paint.colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setScale(0.25f, 0.25f, 0.25f, 1f) })
            canvas.drawBitmap(original, 0f, 0f, paint)
        }
        return result
    }

    private fun fixtures(test: (ZipFile) -> Unit) {
        val path = File(context.cacheDir, "phase3-public-eval.zip")
        assumeTrue("Stage the Phase 3 public fixtures first", path.isFile)
        ZipFile(path).use(test)
    }

    private fun scratchStore(test: (FaceStore) -> Unit) {
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "phase3-eval-").toFile()
        try {
            val isolated = object : ContextWrapper(context) {
                override fun getNoBackupFilesDir(): File = dir
            }
            // Avoid the production singleton, which points at the user's real people database.
            val constructor = FaceStore::class.java.getDeclaredConstructor(Context::class.java).apply { isAccessible = true }
            constructor.newInstance(isolated).use(test)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun verify(dir: File, spec: ModelFile): File {
        val path = File(dir, spec.name)
        assertEquals(spec.name, spec.bytes, path.length())
        val digest = MessageDigest.getInstance("SHA-256")
        path.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                digest.update(buffer, 0, size)
            }
        }
        assertEquals(spec.name, spec.sha256, digest.digest().toHex())
        return path
    }

    private fun ZipFile.json(name: String) = JSONArray(getInputStream(getEntry(name)).bufferedReader().use { it.readText() })

    private fun ZipFile.image(name: String, sha256: String, maxSize: Int): Bitmap {
        val data = getInputStream(getEntry(name)).use { it.readBytes() }
        assertEquals(name, sha256, MessageDigest.getInstance("SHA-256").digest(data).toHex())
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val largest = maxOf(info.size.width, info.size.height)
            if (largest > maxSize) {
                val scale = maxSize.toDouble() / largest
                decoder.setTargetSize((info.size.width * scale).roundToInt(), (info.size.height * scale).roundToInt())
            }
        }
    }

    private fun JSONArray.toStringList() = List(length(), ::getString)
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
    private fun List<Long>.median() = sorted()[size / 2]
    private fun dot(a: FloatArray, b: FloatArray) = a.indices.sumOf { (a[it] * b[it]).toDouble() }.toFloat()

    private fun resources(): String {
        val memory = Debug.MemoryInfo().also(Debug::getMemoryInfo)
        return "pssKb=${memory.totalPss},thermal=${power.currentThermalStatus}"
    }

    private fun report(message: String) {
        Log.i("LumenPublicEval", message)
    }
}
