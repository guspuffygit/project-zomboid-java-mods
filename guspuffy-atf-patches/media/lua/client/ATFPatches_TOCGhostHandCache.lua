--[[
The Only Cure+ (workshop 3818733381) mirrors one-handed action animations for
amputees. TOC/Plus/GhostHand.lua sets TOC_NoHandL / TOC_NoHandR on every
online player each 30 ticks, and GhostHand.Missing(player) decides the value
by walking that player's worn items. Each item builds six strings and three
tables and runs a string.match, which cost 0.6-0.9 ms a sweep with 24 players
online and up to 2 ms in a single firing.

Missing also reads only the worn list. A remote player's worn list stays empty
until the first SyncClothingPacket for that player arrives, so an amputee who
joined earlier and has not changed clothes since is treated as two-handed.
The item visuals of a remote player are filled at connect and carry the same
item types.

This patch replaces the GhostHand.Missing field. Both callers in the mod look
the field up at call time, so the mod's tick handler and its hand-model
redirect stay registered as they are and pick the replacement up.
  - Each item type is classified once (cut side, gripping side) with the mod's
    own StaticData calls.
  - A player with an empty worn list is read from the item visuals.
  - The answer for a remote player is cached. OnClothingUpdated drops that
    player's entry, and every path that changes a remote player's visuals
    fires it. Entries also expire after REFRESH_MS plus a random spread, so a
    missed event heals and the recomputes do not land in one frame.
  - Local players are computed on every call, because the mod wears stump
    items through setWornItem without firing the event.

Any error falls through to the mod's own Missing. After MAX_FAILS errors the
patch puts the original back. ATFPatches_TOCGhostHand holds the original,
restore() and the counters.
]]

if not isClient() then
    return
end

local VALIDATED_VERSION = "3.3.9"
local REFRESH_MS = 10000
local PRUNE_MS = 30000
local MAX_FAILS = 5
local ARM_LEVELS = { "Hand", "ForeArm", "UpperArm" }
local SIDES = { "L", "R" }

local function log(msg)
    print("[ATFPatches] TOC GhostHand cache: " .. msg)
end

local function modVersion()
    local info = getModInfoByID and getModInfoByID("TheOnlyCurePlus")
    return info and info:getModVersion() or nil
end

local function applyPatch()
    local okGhost, GhostHand = pcall(require, "TOC/Plus/GhostHand")
    local okStatic, StaticData = pcall(require, "TOC/StaticData")
    if not okGhost or not okStatic or type(GhostHand) ~= "table" or type(StaticData) ~= "table" then
        return
    end
    if GhostHand.__atfMissingCacheApplied then
        return
    end
    if
        type(GhostHand.Missing) ~= "function"
        or type(StaticData.AMPUTATION_CLOTHING_ITEM_BASE) ~= "string"
        or type(StaticData.GetProsthesisBase) ~= "function"
        or type(StaticData.PROSTHESIS_TIERS) ~= "table"
    then
        log("GhostHand or StaticData changed shape, patch not applied")
        return
    end
    GhostHand.__atfMissingCacheApplied = true

    local original = GhostHand.Missing
    local state = { original = original, hits = 0, computes = 0, fails = 0, active = true }
    ATFPatches_TOCGhostHand = state

    local kinds = {}
    local entries = {}
    local nextPrune = 0

    local function classify(fullType)
        local kind = kinds[fullType]
        if kind ~= nil then
            return kind
        end
        local cut, grip
        for _, level in ipairs(ARM_LEVELS) do
            for _, side in ipairs(SIDES) do
                if fullType == StaticData.AMPUTATION_CLOTHING_ITEM_BASE .. level .. "_" .. side then
                    cut = side
                end
            end
        end
        local base, side = StaticData.GetProsthesisBase(fullType)
        local tier = base and StaticData.PROSTHESIS_TIERS[base]
        if tier and tier.group == "Top" and not tier.hookLike and not tier.modular then
            grip = side
        end
        local head = base and StaticData.PROSTHESIS_HEADS and StaticData.PROSTHESIS_HEADS[base]
        if head and not head.hookLike then
            grip = side
        end
        kind = (cut or grip) and { cut = cut, grip = grip } or false
        kinds[fullType] = kind
        return kind
    end

    local function compute(player)
        local cutL, cutR, gripL, gripR = false, false, false, false
        local function add(fullType)
            local kind = fullType and classify(fullType)
            if not kind then
                return
            end
            if kind.cut == "L" then
                cutL = true
            elseif kind.cut == "R" then
                cutR = true
            end
            if kind.grip == "L" then
                gripL = true
            elseif kind.grip == "R" then
                gripR = true
            end
        end

        local worn = player:getWornItems()
        if worn and worn:size() > 0 then
            for i = 0, worn:size() - 1 do
                local item = worn:get(i):getItem()
                add(item and item:getFullType())
            end
        else
            local visuals = player:getItemVisuals()
            for i = 0, (visuals and visuals:size() or 0) - 1 do
                add(visuals:get(i):getItemType())
            end
        end

        state.computes = state.computes + 1
        local left = not cutL or gripL
        local right = not cutR or gripR
        if left and not right then
            return "R"
        end
        if right and not left then
            return "L"
        end
        return nil
    end

    local function prune(now)
        local kept = {}
        for player, entry in pairs(entries) do
            if entry.expires > now then
                kept[player] = entry
            end
        end
        entries = kept
        nextPrune = now + PRUNE_MS
    end

    local function missing(player)
        if player:isLocalPlayer() then
            return compute(player)
        end
        local now = getTimestampMs()
        local entry = entries[player]
        if entry and entry.expires > now then
            state.hits = state.hits + 1
            return entry.miss
        end
        if now > nextPrune then
            prune(now)
        end
        local miss = compute(player)
        entries[player] = { miss = miss, expires = now + REFRESH_MS + ZombRand(REFRESH_MS) }
        return miss
    end

    local function onClothingUpdated(player)
        if player then
            entries[player] = nil
        end
    end

    function state.restore()
        if not state.active then
            return
        end
        state.active = false
        GhostHand.Missing = original
        Events.OnClothingUpdated.Remove(onClothingUpdated)
        entries = {}
    end

    GhostHand.Missing = function(player)
        local ok, miss = pcall(missing, player)
        if ok then
            return miss
        end
        state.fails = state.fails + 1
        if state.fails >= MAX_FAILS then
            state.restore()
            log("turned off after " .. state.fails .. " errors, last: " .. tostring(miss))
        end
        return original(player)
    end

    Events.OnClothingUpdated.Add(onClothingUpdated)

    local version = modVersion()
    log(
        "applied to TheOnlyCurePlus "
            .. tostring(version)
            .. (
                version ~= VALIDATED_VERSION
                    and " (written against " .. VALIDATED_VERSION .. ")"
                or ""
            )
    )
end

local function onFirstTick()
    Events.OnTick.Remove(onFirstTick)
    local ok, err = pcall(applyPatch)
    if not ok then
        log("apply failed: " .. tostring(err))
    end
end

Events.OnTick.Add(onFirstTick)
