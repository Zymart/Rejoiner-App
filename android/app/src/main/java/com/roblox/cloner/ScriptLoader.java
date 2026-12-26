package com.roblox.cloner;

/** Only a selected loader may receive its own user-supplied key. */
public final class ScriptLoader {
    private ScriptLoader() {}

    /**
     * ReLife Anti-Lag (`00_relife_antilag.lua`) runs 1st alphabetically in Delta Autoexecute.
     * - Wrapped in `task.spawn` + `pcall` so it returns immediately (<1ms) and NEVER blocks or
     *   interferes with other Autoexecute scripts (Nousigi, Buang, BigFroot, HinaHub, custom).
     * - Strictly visual-only (NEVER calls `:Destroy()` on map parts/colliders) so raycasts,
     *   unit placement, waypoints, and auto-farm scripts keep working 100% normally while cutting
     *   GPU/RAM lag dramatically on cloud phones.
     */
    private static final String ANTILAG_LUA =
        "-- ReLife Priority #1 Anti-Lag & VFX Stripper (00_relife_antilag.lua)\n" +
        "-- Non-blocking, visual-only (preserves all map collisions, raycasts & other Autoexecute scripts)\n" +
        "pcall(function()\n" +
        "    local env = (type(getgenv) == \"function\" and getgenv()) or _G\n" +
        "    if env._RELIFE_ANTILAG_ACTIVE then return end\n" +
        "    env._RELIFE_ANTILAG_ACTIVE = true\n" +
        "\n" +
        "    task.spawn(function()\n" +
        "        pcall(function()\n" +
        "            if not game:IsLoaded() then game.Loaded:Wait() end\n" +
        "            local Players = game:GetService(\"Players\")\n" +
        "            local Lighting = game:GetService(\"Lighting\")\n" +
        "            local Workspace = game:GetService(\"Workspace\")\n" +
        "\n" +
        "            -- 1. Force lowest rendering quality & disable heavy lighting/shadows/post-FX\n" +
        "            pcall(function()\n" +
        "                settings().Rendering.QualityLevel = Enum.QualityLevel.Level01\n" +
        "            end)\n" +
        "            pcall(function()\n" +
        "                Lighting.GlobalShadows = false\n" +
        "                Lighting.FogEnd = 9e9\n" +
        "                Lighting.FogStart = 9e9\n" +
        "                Lighting.EnvironmentDiffuseScale = 0\n" +
        "                Lighting.EnvironmentSpecularScale = 0\n" +
        "            end)\n" +
        "            for _, fx in ipairs(Lighting:GetChildren()) do\n" +
        "                pcall(function()\n" +
        "                    if fx:IsA(\"PostEffect\") then\n" +
        "                        fx.Enabled = false\n" +
        "                    elseif fx:IsA(\"Atmosphere\") then\n" +
        "                        fx.Density = 0\n" +
        "                        fx.Glare = 0\n" +
        "                        fx.Haze = 0\n" +
        "                    elseif fx:IsA(\"Clouds\") then\n" +
        "                        fx.Enabled = false\n" +
        "                    elseif fx:IsA(\"Sky\") then\n" +
        "                        fx.StarCount = 0\n" +
        "                        fx.CelestialBodiesShown = false\n" +
        "                    end\n" +
        "                end)\n" +
        "            end\n" +
        "\n" +
        "            -- 2. Strip Terrain water animation & grass decoration\n" +
        "            pcall(function()\n" +
        "                local t = Workspace:FindFirstChildOfClass(\"Terrain\")\n" +
        "                if t then\n" +
        "                    t.WaterWaveSize = 0\n" +
        "                    t.WaterWaveSpeed = 0\n" +
        "                    t.WaterReflectance = 0\n" +
        "                    t.WaterTransparency = 0\n" +
        "                    pcall(function() t.Decoration = false end)\n" +
        "                end\n" +
        "            end)\n" +
        "\n" +
        "            local function isCharacterPart(inst)\n" +
        "                local p = inst.Parent\n" +
        "                while p and p ~= Workspace do\n" +
        "                    if p:FindFirstChildOfClass(\"Humanoid\") then return true end\n" +
        "                    if Players:GetPlayerFromCharacter(p) then return true end\n" +
        "                    p = p.Parent\n" +
        "                end\n" +
        "                return false\n" +
        "            end\n" +
        "\n" +
        "            local function stripVisual(obj)\n" +
        "                if not obj or not obj.Parent then return end\n" +
        "                local ok, cls = pcall(function() return obj.ClassName end)\n" +
        "                if not ok then return end\n" +
        "                -- Disable ALL combat/skill/ambient VFX\n" +
        "                if cls == \"ParticleEmitter\" or cls == \"Trail\" or cls == \"Beam\"\n" +
        "                    or cls == \"Fire\" or cls == \"Smoke\" or cls == \"Sparkles\"\n" +
        "                    or cls == \"Highlight\" then\n" +
        "                    pcall(function() obj.Enabled = false end)\n" +
        "                elseif cls == \"Explosion\" then\n" +
        "                    pcall(function() obj.Visible = false end)\n" +
        "                elseif cls == \"PointLight\" or cls == \"SpotLight\" or cls == \"SurfaceLight\" then\n" +
        "                    pcall(function() obj.Enabled = false end)\n" +
        "                elseif cls == \"Decal\" or cls == \"Texture\" then\n" +
        "                    pcall(function() obj.Transparency = 1 end)\n" +
        "                elseif cls == \"SpecialMesh\" then\n" +
        "                    pcall(function() obj.TextureId = \"\" end)\n" +
        "                elseif obj:IsA(\"BasePart\") then\n" +
        "                    pcall(function()\n" +
        "                        obj.CastShadow = false\n" +
        "                        obj.Material = Enum.Material.SmoothPlastic\n" +
        "                        obj.Reflectance = 0\n" +
        "                        if obj:IsA(\"MeshPart\") then\n" +
        "                            obj.TextureID = \"\"\n" +
        "                        end\n" +
        "                        -- Hide non-collidable background map props visually without breaking physics/raycasts\n" +
        "                        if not obj.CanCollide and obj.Transparency < 1 and not isCharacterPart(obj) then\n" +
        "                            obj.LocalTransparencyModifier = 1\n" +
        "                        end\n" +
        "                    end)\n" +
        "                end\n" +
        "            end\n" +
        "\n" +
        "            -- 3. Batched initial sweep (never freezes game loading)\n" +
        "            local list = Workspace:GetDescendants()\n" +
        "            for i = 1, #list do\n" +
        "                stripVisual(list[i])\n" +
        "                if i % 250 == 0 then task.wait() end\n" +
        "            end\n" +
        "\n" +
        "            -- 4. Real-time VFX stripper for newly spawned unit skills & wave effects\n" +
        "            Workspace.DescendantAdded:Connect(function(obj)\n" +
        "                task.defer(stripVisual, obj)\n" +
        "            end)\n" +
        "        end)\n" +
        "    end)\n" +
        "end)\n";

    public static boolean acceptsKey(String id) {
        return "buang".equals(id) || "nousigi".equals(id);
    }

    public static boolean validKey(String key) {
        return key != null && key.matches("[!-~]{1,256}");
    }

    public static String fileName(String id) {
        if ("antilag".equals(id)) return "00_relife_antilag.lua";
        return "relife_" + id + ".lua";
    }

    public static String build(String id, boolean autoExecute, String key) {
        if (!autoExecute) return null;
        if ("antilag".equals(id)) {
            return ANTILAG_LUA;
        }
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
