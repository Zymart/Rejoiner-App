package com.roblox.cloner;

/** Only a selected loader may receive its own user-supplied key. */
public final class ScriptLoader {
    private ScriptLoader() {}

    /**
     * Use local visual overrides only. A game can stream a rig's parts before
     * its Humanoid, so keep the old visibility until its role is known.
     */
    private static final String ANTILAG_LUA = """
        -- ReLife Anti-Lag (00_relife_antilag.lua)
        pcall(function()
            local env = (type(getgenv) == "function" and getgenv()) or _G
            if env._RELIFE_ANTILAG_ACTIVE then return end
            local Players = game:GetService("Players")
            local Lighting = game:GetService("Lighting")
            local Workspace = game:GetService("Workspace")
            local hidden = setmetatable({}, {__mode = "k"})

            local function isScenery(part, rigs)
                if not part or not part:IsA("BasePart") or not part.Anchored then return false end
                local parent = part.Parent
                while parent and parent ~= Workspace do
                    if parent:IsA("Camera") or parent:IsA("Tool") or parent:IsA("Accessory")
                        or parent:IsA("LayerCollector") then return false end
                    if parent:IsA("Model") then
                        if rigs[parent] == nil then
                            rigs[parent] = (parent:FindFirstChildOfClass("Humanoid")
                                or parent:FindFirstChildOfClass("AnimationController")
                                or Players:GetPlayerFromCharacter(parent)) ~= nil
                        end
                        if rigs[parent] then return false end
                    end
                    parent = parent.Parent
                end
                return parent == Workspace
            end

            local function filter(obj, rigs)
                if not (obj:IsDescendantOf(Workspace) or obj:IsDescendantOf(Lighting)) then return end
                local cls = obj.ClassName
                if cls == "Terrain" then
                    obj.WaterWaveSize = 0
                    obj.WaterWaveSpeed = 0
                    obj.WaterReflectance = 0
                    obj.WaterTransparency = 1
                elseif obj:IsA("BasePart") or obj:IsA("Decal") then
                    local part = obj:IsA("Decal") and obj.Parent or obj
                    if isScenery(part, rigs) then
                        if hidden[obj] == nil then hidden[obj] = obj.LocalTransparencyModifier end
                        obj.LocalTransparencyModifier = 1
                    elseif hidden[obj] ~= nil then
                        if obj.LocalTransparencyModifier == 1 then obj.LocalTransparencyModifier = hidden[obj] end
                        hidden[obj] = nil
                    end
                elseif obj:FindFirstAncestorWhichIsA("LayerCollector") then
                    return
                elseif cls == "ParticleEmitter" or cls == "Trail" or cls == "Beam" then
                    obj.Enabled = false
                    obj.LocalTransparencyModifier = 1
                elseif cls == "Fire" or cls == "Smoke" or cls == "Sparkles" or cls == "Highlight"
                    or cls == "Clouds" or obj:IsA("Light") or obj:IsA("PostEffect") then
                    obj.Enabled = false
                elseif cls == "Explosion" then
                    obj.Visible = false
                elseif cls == "Atmosphere" then
                    obj.Density = 0
                    obj.Glare = 0
                    obj.Haze = 0
                elseif cls == "Sky" then
                    obj.StarCount = 0
                    obj.CelestialBodiesShown = false
                end
            end

            -- Large map models only need one rig check per batch. Forget the
            -- result after a yield because more children may have arrived.
            local function worker()
                local rigs, budget = {}, 128
                return function(obj)
                    pcall(filter, obj, rigs)
                    budget = budget - 1
                    if budget == 0 then
                        table.clear(rigs)
                        task.wait()
                        budget = 128
                    end
                end
            end

            -- Walk one branch at a time, without a full GetDescendants snapshot.
            local function scan(parent, process)
                for _, obj in ipairs(parent:GetChildren()) do
                    process(obj)
                    if obj.Parent == parent and not obj:IsA("LayerCollector") then scan(obj, process) end
                end
            end

            -- Bursts of streamed objects share one worker. Late rig markers
            -- trigger a check of just that model, never the entire world.
            local pending, queued, busy = {}, {}, false
            local function drain()
                local process = worker()
                while #pending > 0 do
                    local batch = pending
                    pending = {}
                    for _, obj in ipairs(batch) do
                        queued[obj] = nil
                        process(obj)
                        if obj.Parent and (obj:IsA("Humanoid") or obj:IsA("AnimationController"))
                            and obj.Parent:IsA("Model") then
                            pcall(scan, obj.Parent, process)
                        end
                    end
                end
                queued, busy = {}, false
            end
            local function added(obj)
                if queued[obj] then return end
                queued[obj] = true
                pending[#pending + 1] = obj
                if not busy then
                    busy = true
                    task.defer(drain)
                end
            end

            Workspace.DescendantAdded:Connect(added)
            Lighting.DescendantAdded:Connect(added)
            env._RELIFE_ANTILAG_ACTIVE = true
            task.defer(function()
                pcall(function() Lighting.GlobalShadows = false end)
                local process = worker()
                pcall(scan, Lighting, process)
                pcall(scan, Workspace, process)
            end)
        end)
        """;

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
