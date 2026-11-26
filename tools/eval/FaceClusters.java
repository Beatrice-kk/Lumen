import com.subhashh.lumen.ai.FaceGroupingKt;
import com.subhashh.lumen.ai.FaceRows;
import com.subhashh.lumen.ai.FaceSet;
import com.subhashh.lumen.ai.Rules;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Random;
import org.json.JSONArray;
import org.json.JSONObject;

/** Exercises the production first-pass grouping rule on the desktop encoder's vectors. */
class FaceClusters {
    private static JSONObject group(List<JSONObject> inputs) {
        int count = inputs.size();
        int dim = inputs.getFirst().getJSONArray("vector").length();
        var rows = new FaceRows(count, dim, ByteBuffer::allocateDirect);
        long[] ids = new long[count], media = new long[count], person = new long[count];
        boolean[] clear = new boolean[count];
        Arrays.fill(clear, true); // EdgeFace's minQuality is 0.
        var files = new HashMap<String, Long>();
        for (int i = 0; i < count; i++) {
            var values = inputs.get(i).getJSONArray("vector");
            var vector = new float[dim];
            for (int j = 0; j < dim; j++) vector[j] = values.getFloat(j);
            rows.put(i, vector);
            ids[i] = i + 1;
            media[i] = files.computeIfAbsent(inputs.get(i).getString("sample"), key -> files.size() + 1L);
        }
        var set = new FaceSet(ids, media, person, new long[count], clear, rows);
        var result = FaceGroupingKt.assignFaces(set, new Rules(0.55f, 0.70f, 0f, 3), null);
        int genuine = 0, split = 0, impostor = 0, merged = 0, unassigned = 0;
        var groups = new JSONArray();
        for (var group : result.getNewPeople()) {
            var members = new JSONArray();
            for (long id : group) {
                var row = inputs.get((int) id - 1);
                members.put(new JSONObject().put("sample", row.getString("sample")).put("person", row.getString("person")));
            }
            groups.put(members);
        }
        for (int i = 0; i < count; i++) {
            if (person[i] == 0) unassigned++;
            for (int j = i + 1; j < count; j++) {
                boolean same = inputs.get(i).getString("person").equals(inputs.get(j).getString("person"));
                boolean together = person[i] != 0 && person[i] == person[j];
                if (same) {
                    genuine++;
                    if (!together) split++;
                } else {
                    impostor++;
                    if (together) merged++;
                }
            }
        }
        return new JSONObject().put("groups", groups).put("unassigned", unassigned)
            .put("same_person_pairs", genuine).put("split_pairs", split)
            .put("different_person_pairs", impostor).put("merged_pairs", merged);
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Usage: FaceClusters.java VECTORS OUTPUT");
        var inputs = new JSONArray(Files.readString(Path.of(args[0]), StandardCharsets.UTF_8));
        var rows = new ArrayList<JSONObject>();
        for (int i = 0; i < inputs.length(); i++) rows.add(inputs.getJSONObject(i));
        var result = group(rows);
        var shuffled = new JSONArray();
        var random = new Random(127);
        for (int i = 0; i < 20; i++) {
            var order = new ArrayList<>(rows);
            Collections.shuffle(order, random);
            var sample = group(order);
            sample.remove("groups");
            shuffled.put(sample);
        }
        result.put("seeded_order_checks", shuffled);
        Files.writeString(Path.of(args[1]), result.toString(2), StandardCharsets.UTF_8);
    }
}
