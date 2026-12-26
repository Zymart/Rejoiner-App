import com.roblox.cloner.ScriptLoader;
import java.nio.file.Files;
import java.nio.file.Path;

public class ScriptLoaderTest {
    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    public static void main(String[] args) throws Exception {
        String buang = ScriptLoader.build("buang", true, "sample-buang");
        String nousigi = ScriptLoader.build("nousigi", true, "sample-nousigi");
        check(buang.startsWith("getgenv().script_key = \"sample-buang\"\nloadstring("));
        check(buang.contains("/buanghub/main/BUANGHUB.lua"));
        check(nousigi.startsWith("getgenv().Key = \"sample-nousigi\"\nloadstring("));
        check(nousigi.contains("https://nousigi.com/loader.lua"));
        check(ScriptLoader.build("buang", true, "a\"b\\c").startsWith("getgenv().script_key = \"a\\\"b\\\\c\"\n"));
        for (String id : new String[]{"nousigi", "buang", "bigfroot", "hinahub"}) {
            check(ScriptLoader.build(id, false, "ignore") == null);
            check(ScriptLoader.build(id, true, "").startsWith("loadstring("));
            check(ScriptLoader.build(id, true, "bad\ninput").startsWith("loadstring("));
        }
        check(!ScriptLoader.build("bigfroot", true, "ignore").contains("ignore"));
        check(!ScriptLoader.build("hinahub", true, "ignore").contains("ignore"));
        check(ScriptLoader.build("none", true, "ignore") == null);
        check("print('ok')\n".equals(ScriptLoader.buildCustom(true, "  print('ok')\r\n")));
        check(ScriptLoader.buildCustom(false, "print('ok')") == null);
        check(ScriptLoader.buildCustom(true, "   \n  ") == null);
        check(ScriptLoader.buildCustom(true, "a\0b") == null);
        // Priority #1 Anti-Lag script: runs as 00_relife_antilag.lua, non-blocking, visual-only (zero :Destroy)
        String antilag = ScriptLoader.build("antilag", true, "");
        check(antilag != null && antilag.contains("task.spawn") && antilag.contains("ParticleEmitter"));
        check(antilag.contains("CastShadow") && !antilag.contains(":Destroy("));
        check("00_relife_antilag.lua".equals(ScriptLoader.fileName("antilag")));
        check("relife_buang.lua".equals(ScriptLoader.fileName("buang")));
        check(ScriptLoader.build("antilag", false, "") == null);
        Files.writeString(Path.of(args[0], "buang-keyed"), buang);
        Files.writeString(Path.of(args[0], "nousigi-keyed"), nousigi);
        Files.writeString(Path.of(args[0], "antilag-script"), antilag);
        System.out.println("Script loader key tests passed.");
    }
}
