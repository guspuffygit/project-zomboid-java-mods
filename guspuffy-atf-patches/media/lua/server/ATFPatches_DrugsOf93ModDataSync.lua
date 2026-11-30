--[[
Drugs of '93 (workshop 3784734412) calls player:transmitModData() from its
timers. The overdose timer sends every game minute, and the addiction, drug
state and psychedelics updates send every ten, for every player, whether or
not they have ever used a drug. transmitModData has no per-key form. It sends
the whole modData table of every mod, and the receiver wipes its own copy and
loads the new one.

This patch keeps the timers and drops those sends. O.updatePlayer,
A.updatePlayer and D.updatePlayer run with transmitModData muted for the
player being updated. Dose handlers are not muted. They call the transmit
outside these functions, or pass force=true to D.updatePlayer.

The overdose, addiction, stimulant and trip values reach the client through
the mod's own commands. SYNC_KEYS are the values its moodle and overlay code
reads that no command carries. After an update the ones that changed go to
the owning client as one command. The dependence traits are sent the same way
because the client no longer runs the timer that repaired them.

ATFPatches_DrugsOf93ClientState.lua in lua/client is the receiving half, and
DrugStateUploadGuardPatch keeps a client upload from replacing DO93_ keys.
]]

if not isServer() then
    return
end

local VALIDATED_VERSION = "171"
local MODULE = "ATFPatchesDrugsOf93"
local KEY_PREFIX = "DO93_"
local SYNC_KEYS = {
    "StonedActive",
    "StonedPoints",
    "StonedVisualStrength",
    "CocaineHighActive",
    "CocaineVisualStrength",
    "CrackHighActive",
    "CrackVisualStrength",
    "MethHighActive",
    "MethVisualStrength",
    "EcstasyHighActive",
    "EcstasyVisualStrength",
    "RitalinActive",
    "RitalinVisualStrength",
    "PharmaSedatedPoints",
    "HeroinActive",
    "HeroinStage",
    "HeroinRawStrength",
    "HeroinVisualStrength",
    "HeroinEndTime",
    "HeroinForceSleepAt",
    "HeroinSleepNonce",
    "HeroinUnconsciousUntil",
    "TripBadWaveUntil",
}
local TRAIT_KEYS = {
    "COCAINE_DEPENDENT",
    "METH_DEPENDENT",
    "HEROIN_DEPENDENT",
    "EX_ADDICT",
}

local state = { suppressed = 0, passed = 0, commands = 0 }
ATFPatches_DrugsOf93ModDataSync = state

local function log(msg)
    print("[ATFPatches] Drugs of '93 modData sync: " .. msg)
end

local function modVersion()
    local info = getModInfoByID and getModInfoByID("DrugsOf93")
    return info and info:getModVersion() or nil
end

local function applyPatch()
    local overdose = DO93 and DO93.OverdoseServer
    local addiction = DO93 and DO93.Addiction
    local drugState = DO93 and DO93.DrugStateServer
    if not overdose or not addiction or not drugState then
        log("mod not loaded, skipped")
        return
    end
    if overdose.__atfModDataSyncApplied then
        return
    end
    local metatable = __classmetatables and __classmetatables[IsoPlayer.class]
    local methods = metatable and metatable.__index
    if
        type(overdose.updatePlayer) ~= "function"
        or type(addiction.updatePlayer) ~= "function"
        or type(drugState.updatePlayer) ~= "function"
        or type(methods) ~= "table"
        or not methods.transmitModData
    then
        log("mod or player class changed shape, patch not applied")
        return
    end
    overdose.__atfModDataSyncApplied = true

    local muted = nil
    local sent = {}
    local transmitModData = methods.transmitModData

    methods.transmitModData = function(object)
        if muted and object == muted then
            state.suppressed = state.suppressed + 1
            return
        end
        state.passed = state.passed + 1
        return transmitModData(object)
    end

    local function sync(player, full)
        local onlineId = player:getOnlineID()
        local last = sent[onlineId]
        if not last or last.player ~= player then
            last = { player = player, values = {}, traits = {} }
            sent[onlineId] = last
        end

        local md = player:getModData()
        local args = { onlineID = onlineId, values = {}, cleared = {}, traits = {} }
        local changed = full
        for _, name in ipairs(SYNC_KEYS) do
            local key = KEY_PREFIX .. name
            local value = md[key]
            if full or value ~= last.values[key] then
                last.values[key] = value
                changed = true
                if value == nil then
                    table.insert(args.cleared, key)
                else
                    args.values[key] = value
                end
            end
        end
        for _, name in ipairs(TRAIT_KEYS) do
            local trait = addiction[name]
            local has = trait ~= nil and player:hasTrait(trait)
            if full or has ~= (last.traits[name] or false) then
                last.traits[name] = has
                args.traits[name] = has
                changed = true
            end
        end

        if changed then
            state.commands = state.commands + 1
            sendServerCommand(player, MODULE, "State", args)
        end
    end

    local function runMuted(original, player, force, now)
        local previous = muted
        muted = player
        local ok, first, second, third = pcall(original, player, force, now)
        muted = previous
        if not ok then
            error(first)
        end
        if player and not previous then
            sync(player, false)
        end
        return first, second, third
    end

    local function wrap(owner)
        local original = owner.updatePlayer
        owner.updatePlayer = function(player, force, now)
            if force == true then
                return original(player, force, now)
            end
            return runMuted(original, player, force, now)
        end
    end

    wrap(overdose)
    wrap(addiction)
    wrap(drugState)

    Events.OnClientCommand.Add(function(module, command, player)
        if module ~= MODULE or command ~= "RequestState" or not player then
            return
        end
        sync(player, true)
    end)

    local version = modVersion()
    log(
        "applied to DrugsOf93 "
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
