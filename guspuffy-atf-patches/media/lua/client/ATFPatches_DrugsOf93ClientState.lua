--[[
Drugs of '93 (workshop 3784734412) keeps its simulation in lua/server, which
multiplayer clients also load. Its timers fall back to the local player when
they are not on the server, so every client ran the overdose, addiction and
drug state updates itself and uploaded its whole modData about 14 times a
minute. Each upload replaces the server's copy, so it undid changes other mods
had just made on the server.

The server runs the same updates for every online player. This patch empties
the client copies of the three update functions and the physiology tick, and
applies the values the server sends in their place. Single-player never
reaches this file.
]]

if not isClient() then
    return
end

local MODULE = "ATFPatchesDrugsOf93"

local function log(msg)
    print("[ATFPatches] Drugs of '93 modData sync: " .. msg)
end

local function noop() end

local applied = false

local function findLocalPlayer(onlineId)
    for index = 0, getNumActivePlayers() - 1 do
        local player = getSpecificPlayer(index)
        if player and player:getOnlineID() == onlineId then
            return player
        end
    end
    return nil
end

local function applyTraits(player, traits)
    for name, wanted in pairs(traits) do
        local trait = DO93.Addiction[name]
        if trait and player:hasTrait(trait) ~= wanted then
            local owned = player:getCharacterTraits()
            if wanted then
                owned:add(trait)
            else
                owned:remove(trait)
            end
        end
    end
end

local function onServerCommand(module, command, args)
    if module ~= MODULE or command ~= "State" or not applied then
        return
    end
    local player = findLocalPlayer(args.onlineID)
    if not player then
        return
    end

    local md = player:getModData()
    for key, value in pairs(args.values or {}) do
        md[key] = value
    end
    for _, key in pairs(args.cleared or {}) do
        md[key] = nil
    end
    applyTraits(player, args.traits or {})

    local visuals = DO93.VisualEffects and DO93.VisualEffects.Client
    if visuals then
        visuals.VisualsAwake = true
    end
    if DO93.Moodles and DO93.Moodles.refreshPlayerObject then
        DO93.Moodles.refreshPlayerObject(player)
    end
end

local function applyPatch()
    if applied then
        return
    end
    local overdose = DO93 and DO93.OverdoseServer
    local addiction = DO93 and DO93.Addiction
    local drugState = DO93 and DO93.DrugStateServer
    if not overdose or not addiction or not drugState then
        return
    end
    applied = true
    overdose.updatePlayer = noop
    addiction.updatePlayer = noop
    addiction.maintainPhysiology = noop
    drugState.updatePlayer = noop
    log("client timers off, server state on")
end

local function requestState()
    Events.OnTick.Remove(requestState)
    if not applied then
        return
    end
    for index = 0, getNumActivePlayers() - 1 do
        local player = getSpecificPlayer(index)
        if player then
            sendClientCommand(player, MODULE, "RequestState", {})
        end
    end
end

local function onCreatePlayer()
    Events.OnTick.Remove(requestState)
    Events.OnTick.Add(requestState)
end

Events.OnInitWorld.Add(applyPatch)
Events.OnServerCommand.Add(onServerCommand)
Events.OnCreatePlayer.Add(onCreatePlayer)
