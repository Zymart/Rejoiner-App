package com.roblox.cloner;

/** Only a selected loader may receive its own user-supplied key. */
public final class ScriptLoader {
    private ScriptLoader() {}

    public static boolean acceptsKey(String id) {
        return "buang".equals(id) || "nousigi".equals(id);
    }

    public static boolean validKey(String key) {
        return key != null && key.matches("[!-~]{1,256}");
    }

    public static String build(String id, boolean autoExecute, String key) {
        if (!autoExecute) return null;
        String url;
        switch (id) {
            case "buang":
                url = "https://raw.githubusercontent.com/buang5516/buanghub/main/BUANGHUB.lua";
                break;
            case "nousigi":
                url = "https://nousigi.com/loader.lua";
                break;
            case "bigfroot":
                url = "https://raw.githubusercontent.com/hanniii1/Loader/refs/heads/main/BFLoader.lua";
                break;
            case "hinahub":
                url = "https://raw.githubusercontent.com/Threeeps/acc/refs/heads/main/HINAHUB";
                break;
            default:
                return null;
        }
        String prefix = "";
        if (acceptsKey(id) && validKey(key)) {
            String field = id.equals("buang") ? "script_key" : "Key";
            String escaped = key.replace("\\", "\\\\").replace("\"", "\\\"");
            prefix = "getgenv()." + field + " = \"" + escaped + "\"\n";
        }
        return prefix + "loadstring(game:HttpGet(\"" + url + "\"))()\n";
    }

    public static String buildCustom(boolean autoExecute, String source) {
        if (!autoExecute || source == null) return null;
        if (source.indexOf('\0') >= 0) return null;
        String normalized = source.replace("\r\n", "\n").replace('\r', '\n').trim();
        if (normalized.isEmpty() || normalized.length() > 65536) return null;
        return normalized + "\n";
    }
}
