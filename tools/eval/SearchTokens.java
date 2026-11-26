import com.subhashh.lumen.ai.ClipTokenizer;
import com.subhashh.lumen.ai.GemmaBpeTokenizer;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.json.JSONArray;
import org.json.JSONObject;

/** Dumps the production tokenizer's exact input tensors for the desktop evaluation. */
class SearchTokens {
    public static void main(String[] args) throws Exception {
        if (args.length != 4 || !(args[0].equals("fast") || args[0].equals("accurate"))) {
            throw new IllegalArgumentException("Usage: SearchTokens.java fast|accurate MODELS QUERIES OUT");
        }
        File models = new File(args[1]);
        var queryGroups = new JSONArray(Files.readString(Path.of(args[2]), StandardCharsets.UTF_8));
        boolean fast = args[0].equals("fast");
        var clip = fast ? new ClipTokenizer(new File(models, "vocab.json"), new File(models, "merges.txt")) : null;
        var gemma = fast ? null : new GemmaBpeTokenizer(new File(models, "gemma_bpe.bin"));
        var result = new JSONObject();
        for (int i = 0; i < queryGroups.length(); i++) {
            var group = queryGroups.getJSONObject(i);
            for (String language : new String[] {"zh", "en", "en_alt"}) {
                if (!group.has(language)) continue;
                String query = group.getString(language);
                int[] ids = fast ? clip.tokenize(query, 77) : gemma.tokenize(query, 64);
                result.put(query, new JSONArray(ids));
            }
        }
        Files.writeString(Path.of(args[3]), result.toString(2), StandardCharsets.UTF_8);
    }
}
