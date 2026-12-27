package com.roblox.cloner;

/** Only a selected loader may receive its own user-supplied key. */
public final class ScriptLoader {
    private ScriptLoader() {}

    /**
     * Real client-side anti-lag: actually destroys map scenery, Terrain voxels,
     * VFX, textures, lighting effects, and other players' characters to free
     * real RAM/GPU/CPU while keeping LocalPlayer, interactive portals, GUIs,
     * and farm-script remotes/rigs intact.
     */
    private static final String ANTILAG_LUA = """
        -- ReLife Real Anti-Lag (00_relife_antilag.lua)
        pcall(function()
            local env = (type(getgenv) == "function" and getgenv()) or _G
            if env._RELIFE_ANTILAG_ACTIVE then return end
            env._RELIFE_ANTILAG_ACTIVE = true

            local Players = game:GetService("Players")
            local Lighting = game:GetService("Lighting")
            local Workspace = game:GetService("Workspace")
            local SoundService = game:GetService("SoundService")

            local FLOOR_NAME = "_ReLifeAntiLagFloor"
            local floorPart = nil

            local VFX_CLASSES = {
                ParticleEmitter = true, Trail = true, Beam = true,
                Fire = true, Smoke = true, Sparkles = true, Explosion = true,
                Highlight = true, SelectionBox = true, SelectionSphere = true,
                PointLight = true, SpotLight = true, SurfaceLight = true,
                Atmosphere = true, Clouds = true, Sky = true,
                Decal = true, Texture = true, SurfaceAppearance = true,
                Accessory = true, Clothing = true, Shirt = true, Pants = true,
                ShirtGraphic = true, CharacterMesh = true,
            }

            local function isProtectedScriptOrUi(obj)
                return obj:IsA("LuaSourceContainer")
                    or obj:IsA("RemoteEvent") or obj:IsA("RemoteFunction")
                    or obj:IsA("BindableEvent") or obj:IsA("BindableFunction")
                    or obj:IsA("ValueBase") or obj:IsA("Configuration")
                    or obj:IsA("LayerCollector") or obj:IsA("Camera")
                    or obj:IsA("TouchTransmitter") or obj:IsA("ProximityPrompt")
                    or obj:IsA("ClickDetector")
            end

            local function hasProtectedChild(part)
                for _, ch in ipairs(part:GetChildren()) do
                    if isProtectedScriptOrUi(ch) then return true end
                end
                return false
            end

            local function isLocalCharDescendant(obj)
                local lp = Players.LocalPlayer
                local ch = lp and lp.Character
                return ch ~= nil and (obj == ch or obj:IsDescendantOf(ch))
            end

            local function getOtherPlayerChar(obj)
                local lp = Players.LocalPlayer
                local cur = obj
                while cur and cur ~= Workspace do
                    if cur:IsA("Model") then
                        local plr = Players:GetPlayerFromCharacter(cur)
                        if plr ~= nil then
                            if plr ~= lp then return cur end
                            return nil
                        end
                    end
                    cur = cur.Parent
                end
                return nil
            end

            local function ensureSafetyFloor()
                pcall(function()
                    local lp = Players.LocalPlayer
                    local ch = lp and lp.Character
                    local hrp = ch and (ch:FindFirstChild("HumanoidRootPart") or ch.PrimaryPart)
                    if not hrp or not hrp:IsA("BasePart") then return end
                    if not floorPart or not floorPart.Parent then
                        local existing = Workspace:FindFirstChild(FLOOR_NAME)
                        if existing and existing:IsA("BasePart") then
                            floorPart = existing
                        else
                            local p = Instance.new("Part")
                            p.Name = FLOOR_NAME
                            p.Size = Vector3.new(36, 2, 36)
                            p.Anchored = true
                            p.CanCollide = true
                            p.Transparency = 1
                            p.CastShadow = false
                            p.Material = Enum.Material.SmoothPlastic
                            p.Parent = Workspace
                            floorPart = p
                        end
                    end
                    local pos = hrp.Position
                    local fp = floorPart.Position
                    if math.abs(pos.X - fp.X) > 12 or math.abs(pos.Z - fp.Z) > 12 or (pos.Y - fp.Y) > 16 or (pos.Y - fp.Y) < 1 then
                        floorPart.CFrame = CFrame.new(pos.X, pos.Y - 4.2, pos.Z)
                    end
                end)
            end

            local function destroyOtherPlayer(plr)
                if not plr or plr == Players.LocalPlayer then return end
                local function nukeChar(ch)
                    if not ch or plr == Players.LocalPlayer then return end
                    task.defer(function()
                        pcall(function()
                            if ch.Parent and plr ~= Players.LocalPlayer then
                                ch:Destroy()
                            end
                        end)
                    end)
                end
                if plr.Character then nukeChar(plr.Character) end
                pcall(function() plr.CharacterAdded:Connect(nukeChar) end)
            end

            local function isRigModel(part, rigs)
                local parent = part.Parent
                while parent and parent ~= Workspace do
                    if parent:IsA("Camera") or parent:IsA("Tool") or parent:IsA("LayerCollector") then
                        return true
                    end
                    if parent:IsA("Model") then
                        if rigs[parent] == nil then
                            rigs[parent] = (parent:FindFirstChildOfClass("Humanoid")
                                or parent:FindFirstChildOfClass("AnimationController")) ~= nil
                        end
                        if rigs[parent] then return true end
                    end
                    parent = parent.Parent
                end
                return false
            end

            local function purge(obj, rigs)
                if not obj or not obj.Parent then return end
                if obj == floorPart or obj.Name == FLOOR_NAME then return end
                if isLocalCharDescendant(obj) then return end
                if isProtectedScriptOrUi(obj) then return end
                if obj:FindFirstAncestorWhichIsA("LayerCollector") then return end

                local otherChar = getOtherPlayerChar(obj)
                if otherChar then
                    otherChar:Destroy()
                    return
                end

                local cls = obj.ClassName
                if cls == "Terrain" then
                    pcall(function() obj:Clear() end)
                    pcall(function()
                        obj.WaterWaveSize = 0
                        obj.WaterWaveSpeed = 0
                        obj.WaterReflectance = 0
                        obj.WaterTransparency = 1
                    end)
                    return
                end

                if VFX_CLASSES[cls] or obj:IsA("PostEffect") then
                    obj:Destroy()
                    return
                end

                if cls == "Sound" and (obj:IsDescendantOf(Workspace) or obj:IsDescendantOf(Lighting) or obj:IsDescendantOf(SoundService)) then
                    pcall(function() obj:Stop() end)
                    obj:Destroy()
                    return
                end

                if obj:IsA("DataModelMesh") then
                    if not isLocalCharDescendant(obj) then
                        obj:Destroy()
                    end
                    return
                end

                if obj:IsA("BasePart") and obj:IsDescendantOf(Workspace) then
                    if isRigModel(obj, rigs) then
                        pcall(function()
                            obj.CastShadow = false
                            obj.Material = Enum.Material.SmoothPlastic
                            obj.Reflectance = 0
                            if obj:IsA("MeshPart") then obj.TextureID = "" end
                        end)
                        return
                    end
                    if obj.Anchored and not hasProtectedChild(obj) then
                        obj:Destroy()
                    else
                        pcall(function()
                            obj.CastShadow = false
                            obj.Material = Enum.Material.SmoothPlastic
                            obj.Reflectance = 0
                            obj.Transparency = 1
                            if obj:IsA("MeshPart") then obj.TextureID = "" end
                        end)
                    end
                end
            end

            local function worker()
                local rigs, budget = {}, 128
                return function(obj)
                    pcall(purge, obj, rigs)
                    budget = budget - 1
                    if budget == 0 then
                        table.clear(rigs)
                        task.wait()
                        budget = 128
                    end
                end
            end

            local function scan(parent, process)
                for _, obj in ipairs(parent:GetChildren()) do
                    process(obj)
                    if obj.Parent == parent and not obj:IsA("LayerCollector") and obj ~= floorPart then
                        scan(obj, process)
                    end
                end
            end

            local pending, queued, busy = {}, {}, false
            local function drain()
                local process = worker()
                while #pending > 0 do
                    local batch = pending
                    pending = {}
                    for _, obj in ipairs(batch) do
                        queued[obj] = nil
                        process(obj)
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
            Players.PlayerAdded:Connect(destroyOtherPlayer)

            task.defer(function()
                pcall(function()
                    Lighting.GlobalShadows = false
                    Lighting.FogEnd = 9e9
                    Lighting.FogStart = 9e9
                    Lighting.Brightness = 1
                    Lighting.EnvironmentDiffuseScale = 0
                    Lighting.EnvironmentSpecularScale = 0
                end)
                pcall(function() Lighting.Technology = Enum.Technology.Compatibility end)
                pcall(function() settings().Rendering.QualityLevel = Enum.QualityLevel.Level01 end)

                ensureSafetyFloor()
                for _, plr in ipairs(Players:GetPlayers()) do
                    destroyOtherPlayer(plr)
                end

                local process = worker()
                pcall(scan, Lighting, process)
                pcall(scan, Workspace, process)

                local lp = Players.LocalPlayer
                if lp then
                    pcall(function()
                        lp.CharacterAdded:Connect(function()
                            task.wait(0.5)
                            ensureSafetyFloor()
                        end)
                    end)
                end

                task.spawn(function()
                    while true do
                        ensureSafetyFloor()
                        for _, plr in ipairs(Players:GetPlayers()) do
                            if plr ~= Players.LocalPlayer and plr.Character then
                                pcall(function() plr.Character:Destroy() end)
                            end
                        end
                        task.wait(2)
                    end
                end)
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
