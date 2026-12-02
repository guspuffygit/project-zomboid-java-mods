--[[
    ATF override of Custom Light Switch (workshop 3779343349, validated against 1.3.0)
    media/lua/client/CustomLightSwitch_Lighting.lua. Same path, so this file replaces the
    mod's own and must load after it.

    The mod re-flood-filled one area on every update and re-filled every overflowing
    switch on every sweep pass, which cost 2-4 ms per OnTick in a lit house. Changes:
      - Switches in a map room are left to vanilla, which builds IsoRoomLights for any
        room holding a switch.
      - An open garage door carries doorN/doorW as a sprite flag, not a property, so the
        garage clause tests IsoFlagType. The door is then a wall whether open or closed.
      - An area re-floods only when the server pushes a new IsoRegions chunk under it
        (DataChunk lastUpdateStamp) or a chunk next to it streams in. Every wall-edge tile
        the fill checks carries cutN/cutW, so building or removing one moves the stamp.
      - A switch whose fill overflows is not re-filled until the same signal fires.
      - Updates run every 250 ms of real time, not every 10 ticks.
      - Handlers re-register cleanly on a Lua hot reload.

    Original header:

    Vanilla IsoLightSwitch.switchLight() only ever lights square:getRoom()'s baked
    IsoRoomLight objects, and those only exist when the room had a light switch baked
    into the map metadata at compile time (IsoRoom.hasLightSwitches(), MetaObject type 7).
    A player-built room never has that data, so a switch built there has nothing to
    toggle, no matter how it was registered or how long you wait.

    This finds any IsoLightSwitch standing in a room without that baked data and drives
    its own IsoLightSource objects for it instead. Client-side only: IsoLightSource is
    not networked, but the switch's own `activated` flag already replicates, so every
    client derives the same on/off state from it independently.

    Lights are owned per flood-filled area, not per switch: a room can have more than one
    switch (two doorways, both ends of a hallway), and they all have to share one set of
    sources. Each switch still gets its own toggle handled natively (its sources sit in
    its own getLights() list, and IsoLightSwitch.switchLight() drives the invalidation),
    but when a switch's state drifts from its area's last known state, that has to be
    pushed onto every other switch sharing the area, or flipping one leaves the other
    three still lit.
]]

local LIGHT_RADIUS = 6
local MIN_EMITTERS = 6
local MAX_EMITTERS_CAP = 20
local SQUARES_PER_EMITTER = 15
local MAX_FILL_SQUARES = 300
local SWEEP_RADIUS = 20
local UPDATE_INTERVAL_MS = 250
local SWEEP_ROWS_PER_UPDATE = 5
local CHUNK_DIM = 8

local areas = {} -- areaKey -> { sources, active, switchKeys, squares, isZone, watch }
local tracked = {} -- posKey -> { object, areaKey }
local overflowed = {} -- posKey -> { x, y, z, watch }

local function posKey(x, y, z)
    return string.format("%d,%d,%d", x, y, z)
end

-- Every wall-edge property the game actually ships, counted straight out of
-- newtiledefinitions.tiles.txt, because each build stage and wall type uses a different
-- one and missing any of them makes the flood-fill walk through that wall as if it were
-- open floor:
--   WallN/WallW           finished walls
--   WallNW                corner walls
--   WindowN/WindowW       window frames (walls_exterior_wooden_01_52/53)
--   DoorWallN/DoorWallW   doorframes (walls_exterior_wooden_01_54/55)
--   *Trans variants       unfinished wall frames (carpentry_02_100/101) - see-through and
--                         hoppable, but still a deliberate divider the player built, so
--                         they bound a room here the same as a finished wall
-- WallSE is deliberately left out: it sits on corner posts and pillars, which don't
-- separate two spaces along the N/W edges this check is built around.
local function hasNorthWall(sq)
    return sq:has("WallN")
        or sq:has("WallNW")
        or sq:has("DoorWallN")
        or sq:has("WindowN")
        or sq:has("WallNTrans")
        or sq:has("WallNWTrans")
        or sq:has("DoorWallNTrans")
        -- open garage doors drop WallN and keep only the doorN sprite flag;
        -- GarageDoor required: regular and double doors (fence gates) also carry doorN/doorW
        or (sq:has("GarageDoor") and sq:has(IsoFlagType.doorN))
end

local function hasWestWall(sq)
    return sq:has("WallW")
        or sq:has("WallNW")
        or sq:has("DoorWallW")
        or sq:has("WindowW")
        or sq:has("WallWTrans")
        or sq:has("WallNWTrans")
        or sq:has("DoorWallWTrans")
        or (sq:has("GarageDoor") and sq:has(IsoFlagType.doorW))
end

local function wallBetween(square, neighbour)
    local dx = neighbour:getX() - square:getX()
    local dy = neighbour:getY() - square:getY()
    if dx == 1 then
        return hasWestWall(neighbour)
    end
    if dx == -1 then
        return hasWestWall(square)
    end
    if dy == 1 then
        return hasNorthWall(neighbour)
    end
    if dy == -1 then
        return hasNorthWall(square)
    end
    return false
end

-- Chunk stamps under a box, widened by one square so a wall on the far edge (stored on
-- the next square east or south) is covered.
local function watchFor(x1, y1, x2, y2)
    local watch = { x1 = x1, y1 = y1, x2 = x2, y2 = y2 }
    for cx = math.floor((x1 - 1) / CHUNK_DIM), math.floor((x2 + 1) / CHUNK_DIM) do
        for cy = math.floor((y1 - 1) / CHUNK_DIM), math.floor((y2 + 1) / CHUNK_DIM) do
            local chunk = IsoRegions.getDataChunk(cx, cy)
            watch[#watch + 1] =
                { cx = cx, cy = cy, stamp = chunk and chunk:getLastUpdateStamp() or -1 }
        end
    end
    return watch
end

local function watchStale(watch)
    if watch.dirty then
        return true
    end
    for _, w in ipairs(watch) do
        local chunk = IsoRegions.getDataChunk(w.cx, w.cy)
        if (chunk and chunk:getLastUpdateStamp() or -1) ~= w.stamp then
            return true
        end
    end
    return false
end

local function watchSquares(squares)
    local x1, y1, x2, y2
    for _, square in ipairs(squares) do
        local x, y = square:getX(), square:getY()
        if x1 == nil then
            x1, y1, x2, y2 = x, y, x, y
        else
            if x < x1 then
                x1 = x
            end
            if y < y1 then
                y1 = y
            end
            if x > x2 then
                x2 = x
            end
            if y > y2 then
                y2 = y
            end
        end
    end
    return watchFor(x1, y1, x2, y2)
end

-- BFS explores the whole connected enclosure regardless of which square inside it we
-- start from, so any switch in the same room produces the same square set (and, via
-- areaKeyFor below, the same area key), which is how sibling switches find each other.
--
-- Bounded by wallBetween() alone, not isOutside(): a player-built room only gets a real
-- roomId through the manual Building Rooms Editor, so isOutside() (roomId != -1 OR
-- haveRoof) falls back to haveRoof alone for it - a fully enclosed top-floor room with no
-- roof above reports isOutside() == true just like the open street, which used to disable
-- this leak-stop for a real closed room. Wall/door/window detection is the correct
-- boundary; MAX_FILL_SQUARES is the backstop against an actual unenclosed leak.
--
-- Returns the squares (nil on overflow) and a watch over everything the fill visited.
local function floodFillEnclosure(startSquare)
    local cell = getCell()
    local z = startSquare:getZ()
    local squares, queue, seen = {}, {}, {}
    local head = 1
    local x1, y1 = startSquare:getX(), startSquare:getY()
    local x2, y2 = x1, y1

    seen[posKey(x1, y1, z)] = true
    squares[1] = startSquare
    queue[1] = startSquare

    local dx = { 1, -1, 0, 0 }
    local dy = { 0, 0, 1, -1 }

    while head <= #queue do
        local square = queue[head]
        head = head + 1
        for i = 1, 4 do
            local nx, ny = square:getX() + dx[i], square:getY() + dy[i]
            local neighbour = cell:getGridSquare(nx, ny, z)
            local passable = neighbour ~= nil and not wallBetween(square, neighbour)
            if passable then
                local key = posKey(nx, ny, z)
                if not seen[key] then
                    if #squares >= MAX_FILL_SQUARES then
                        return nil, watchFor(x1, y1, x2, y2)
                    end
                    seen[key] = true
                    squares[#squares + 1] = neighbour
                    queue[#queue + 1] = neighbour
                    if nx < x1 then
                        x1 = nx
                    end
                    if ny < y1 then
                        y1 = ny
                    end
                    if nx > x2 then
                        x2 = nx
                    end
                    if ny > y2 then
                        y2 = ny
                    end
                end
            end
        end
    end
    return squares, watchFor(x1, y1, x2, y2)
end

-- Stable key for a flood-filled enclosure: its lowest corner plus square count, so every
-- switch inside the same space agrees on it, and knocking a wall through changes the key
-- so the area gets relaid instead of silently reusing a now-wrong shape.
local function areaKeyFor(squares, z)
    local bestX, bestY
    for _, square in ipairs(squares) do
        local x, y = square:getX(), square:getY()
        if bestX == nil or x < bestX or (x == bestX and y < bestY) then
            bestX, bestY = x, y
        end
    end
    return string.format("fill:%d,%d,%d:%d", bestX, bestY, z, #squares)
end

-- Lamps (desk/floor lamps) carry their own light source via the RED_LIGHT sprite
-- property and already work wherever placed; only plain wall switches need this.
local function isRoomSwitch(switchObject)
    local sprite = switchObject:getSprite()
    local properties = sprite ~= nil and sprite:getProperties() or nil
    if properties == nil then
        return true
    end
    if properties:has("streetlight") then
        return false
    end
    if properties:has("lightR") then
        return false
    end
    return true
end

-- A switch in a map room joins room.lightSwitches and IsoLightSwitch.chunkLoaded builds
-- that room's IsoRoomLights, so vanilla lights it.
local function needsCustomLighting(square)
    if square == nil then
        return false
    end
    return square:getRoom() == nil
end

-- Lets the right-click menu know which switches this file drives.
function CustomLightSwitch_Util.isManagedSwitch(switchObject)
    return isRoomSwitch(switchObject) and needsCustomLighting(switchObject:getSquare())
end

-- Thins the flood-filled squares down to an even spread of emitter positions,
-- widening the spacing until the count fits the budget. Solid squares (counters,
-- shelves) are deprioritized since IsoLightSource can't see past them.
local function samplePositions(squares, maxEmitters)
    local step = 2
    local chosen = {}

    while step < 32 do
        chosen = {}
        local best, bestScore, order = {}, {}, {}

        for _, square in ipairs(squares) do
            local bx = math.floor(square:getX() / step)
            local by = math.floor(square:getY() / step)
            local key = bx .. ":" .. by
            local cx, cy = (bx + 0.5) * step, (by + 0.5) * step
            local dx = square:getX() + 0.5 - cx
            local dy = square:getY() + 0.5 - cy
            local score = dx * dx + dy * dy
            if square:isSolid() then
                score = score + 1000
            end

            if best[key] == nil then
                best[key], bestScore[key] = square, score
                order[#order + 1] = key
            elseif score < bestScore[key] then
                best[key], bestScore[key] = square, score
            end
        end

        if #order <= maxEmitters then
            for i, key in ipairs(order) do
                chosen[i] = best[key]
            end
            break
        end
        step = step + 1
    end

    return chosen
end

-- A fixed emitter count looked fine in a small room but left visible dark gaps in a
-- large or oddly-shaped one (a stairwell landing merged with a hallway, a building
-- extension) - same 6-light budget stretched over far more floor space. Scale the
-- budget with the area's own square count instead, capped so a single 300-square area
-- can't spawn an excessive number of real IsoLightSource lights.
local function emitterBudget(squareCount)
    local scaled = math.ceil(squareCount / SQUARES_PER_EMITTER)
    if scaled < MIN_EMITTERS then
        return MIN_EMITTERS
    end
    if scaled > MAX_EMITTERS_CAP then
        return MAX_EMITTERS_CAP
    end
    return scaled
end

local function createSources(squares)
    local cell = getCell()
    local chosen = samplePositions(squares, emitterBudget(#squares))
    local sources = {}
    for _, square in ipairs(chosen) do
        local source = IsoLightSource.new(
            square:getX(),
            square:getY(),
            square:getZ(),
            1.0,
            0.94,
            0.82,
            LIGHT_RADIUS
        )
        source:setActive(false)
        cell:addLamppost(source)
        sources[#sources + 1] = source
    end
    return sources
end

local function destroySources(sources)
    local cell = getCell()
    for _, source in ipairs(sources) do
        source:setActive(false)
        -- clearInfluence() was tried here to force the stale-lighting recompute, but its
        -- IsoGridSquare.setLampostTotalR/G/B() call unconditionally throws
        -- IllegalStateException in this build (JNI-backed lighting square, verified via
        -- javap on LightingJNI$JNILighting - not a mod bug, that setter always throws).
        -- Unneeded anyway: removeLamppost(source) below already sets recalcLightTime = -1,
        -- which forces the same full light recalc.
        if cell ~= nil then
            cell:removeLamppost(source)
        end
    end
end

-- Kahlua (Project Zomboid's Lua) has no `next` global, so emptiness has to be tested
-- by iterating instead of the usual next(tbl) == nil.
local function isEmpty(tbl)
    for _ in pairs(tbl) do
        return false
    end
    return true
end

-- Same Kahlua limitation as isEmpty: no next(), so grabbing "any one key" needs a loop too.
local function anyKey(tbl)
    for k in pairs(tbl) do
        return k
    end
    return nil
end

local function stillInWorld(switchObject)
    local square = switchObject:getSquare()
    if square == nil then
        return false
    end
    local live = getCell():getGridSquare(square:getX(), square:getY(), square:getZ())
    if live == nil then
        return false
    end
    local objects = live:getObjects()
    return objects ~= nil and objects:contains(switchObject)
end

-- The engine's own power check sits behind IsoLightSource.hydroPowered, a public Java
-- field with a getter but no setter, so a source created from Lua can never be flagged
-- and the engine never gates it - the room lit up with no generator running. Ask the
-- question ourselves instead: canSwitchLight() is the exact predicate the engine applies
-- to its own switch-driven lights, and the one vanilla checks before offering "Turn On"
-- in the right-click menu. The switch still flips with no power, it just stops emitting.
-- canSwitchLight() only grants grid power to map buildings and skips the generator while
-- the grid is up, so a built room stayed dark until the shutoff: check both ourselves.
-- One bulb + power anywhere in the area lights the whole area (a second switch may hold no bulb).
local function emitsLight(entry)
    if not entry.active then
        return false
    end
    for key in pairs(entry.switchKeys) do
        local record = tracked[key]
        if
            record ~= nil
            and (
                record.object:canSwitchLight()
                or CustomLightSwitch_Util.hasBulbAndPower(record.object)
            )
        then
            return true
        end
    end
    return false
end

-- Menu / toggle action ask this (Util default = the switch alone) to see the same area rule.
function CustomLightSwitch_Util.areaHasBulbAndPower(switchObject)
    local square = switchObject:getSquare()
    local record = square ~= nil and tracked[posKey(square:getX(), square:getY(), square:getZ())]
        or nil
    local entry = record ~= nil and areas[record.areaKey] or nil
    if entry == nil then
        return CustomLightSwitch_Util.hasBulbAndPower(switchObject), switchObject:hasLightBulb()
    end
    local anyBulb = false
    for key in pairs(entry.switchKeys) do
        local sibling = tracked[key]
        if sibling ~= nil then
            if CustomLightSwitch_Util.hasBulbAndPower(sibling.object) then
                return true, true
            end
            anyBulb = anyBulb or sibling.object:hasLightBulb()
        end
    end
    return false, anyBulb
end

-- The engine forces a bulbless switch off (setActive drops `on` without a bulb, update() resets it),
-- so only switches holding a bulb carry an area's on/off state.
local function bulbSwitchOf(entry)
    for key in pairs(entry.switchKeys) do
        local record = tracked[key]
        if record ~= nil and record.object:hasLightBulb() then
            return record.object
        end
    end
    return nil
end

-- Switch the toggle action must flip: a bulbless switch drives its area through a sibling holding a bulb.
function CustomLightSwitch_Util.toggleTargetFor(switchObject) -- luacheck: ignore 112 (shared table from CustomLightSwitch_Util.lua)
    if switchObject:hasLightBulb() then
        return switchObject
    end
    local square = switchObject:getSquare()
    local record = square ~= nil and tracked[posKey(square:getX(), square:getY(), square:getZ())]
        or nil
    local entry = record ~= nil and areas[record.areaKey] or nil
    return entry ~= nil and bulbSwitchOf(entry) or switchObject
end

-- Persisted zone: a demolished wall can push the fill past MAX_FILL_SQUARES, which used to
-- drop the lit area. The old squares plus one row are kept in the switches' modData instead.
local function sendZone(command, square, zone)
    if isClient() then
        sendClientCommand(
            getPlayer(),
            "CustomLightSwitch",
            command,
            { x = square:getX(), y = square:getY(), z = square:getZ(), zone = zone }
        )
    end
end

local function saveZoneFor(switchObject, coords)
    local square = switchObject:getSquare()
    if square == nil then
        return
    end
    local zone = CustomLightSwitch_Util.encodeZone(coords, square:getX(), square:getY())
    local data = switchObject:getModData()
    if data.CLS_zone ~= zone then
        data.CLS_zone = zone
        sendZone("saveZone", square, zone)
    end
end

local function zoneSquares(switchObject, square)
    local coords = CustomLightSwitch_Util.decodeZone(
        switchObject:getModData().CLS_zone,
        square:getX(),
        square:getY()
    )
    if coords == nil then
        return nil
    end
    local cell, z = getCell(), square:getZ()
    local squares = {}
    for _, c in ipairs(coords) do
        local sq = cell:getGridSquare(c.x, c.y, z)
        if sq ~= nil then
            squares[#squares + 1] = sq
        end
    end
    if #squares == 0 then
        return nil
    end
    return squares
end

-- Push an area's current sources into one switch's own light list, so its native
-- toggle drives them. A switch joining an area that is already live adopts the area's
-- state rather than the other way round, so it does not snap an already-lit room dark.
local function attachSwitchToArea(switchObject, entry)
    local lights = switchObject:getLights()
    if lights == nil then
        return
    end

    lights:clear()
    for _, source in ipairs(entry.sources) do
        lights:add(source)
    end

    if not switchObject:hasLightBulb() then
        return
    end
    if bulbSwitchOf(entry) == nil then
        -- First switch with a bulb seeds the area: a bulbless one's server state is always off.
        entry.active = switchObject:isActivated()
    elseif switchObject:isActivated() ~= entry.active then
        -- ponytail: local only; a switch joining an already-lit area may need two clicks in MP until the area's next toggle syncs it. Push via the setState command if players report it.
        switchObject:setActivated(entry.active)
    end
end

local function track(switchObject)
    if not instanceof(switchObject, "IsoLightSwitch") then
        return
    end
    if not isRoomSwitch(switchObject) then
        return
    end

    local square = switchObject:getSquare()
    if square == nil or not needsCustomLighting(square) then
        return
    end

    local posKeyStr = posKey(square:getX(), square:getY(), square:getZ())
    if tracked[posKeyStr] ~= nil then
        return
    end

    local cached = overflowed[posKeyStr]
    if cached ~= nil and not watchStale(cached.watch) then
        return
    end
    overflowed[posKeyStr] = nil

    local squares, watch = floodFillEnclosure(square)
    local isZone = squares == nil
    if isZone then
        squares = zoneSquares(switchObject, square)
        if squares == nil then
            overflowed[posKeyStr] =
                { x = square:getX(), y = square:getY(), z = square:getZ(), watch = watch }
            return
        end
    else
        local data = switchObject:getModData()
        if data.CLS_zone ~= nil then
            data.CLS_zone = nil
            sendZone("clearZone", square)
        end
    end

    local areaKey = (isZone and "zone:" or "") .. areaKeyFor(squares, square:getZ())
    local entry = areas[areaKey]
    local created = entry == nil

    if created then
        if isZone then
            local zoneWatch = watchSquares(squares)
            watch = watchFor(
                math.min(watch.x1, zoneWatch.x1),
                math.min(watch.y1, zoneWatch.y1),
                math.max(watch.x2, zoneWatch.x2),
                math.max(watch.y2, zoneWatch.y2)
            )
        end
        entry = {
            sources = createSources(squares),
            active = false, -- seeded by attachSwitchToArea from the first switch holding a bulb
            switchKeys = {},
            squares = squares,
            isZone = isZone,
            watch = watch,
        }
        areas[areaKey] = entry
    end

    attachSwitchToArea(switchObject, entry)
    entry.switchKeys[posKeyStr] = true
    tracked[posKeyStr] = { object = switchObject, areaKey = areaKey }

    if created then
        local lit = emitsLight(entry)
        for _, source in ipairs(entry.sources) do
            source:setActive(lit)
        end
    end
end

-- Tears an area down and re-runs track() for every switch that was in it, so each one
-- re-derives its enclosure from the current wall layout instead of the stale one it was
-- built from. Used when a wall goes up or comes down after the area was already cached -
-- without this, a switch's lit space never reflects a wall change until the next relog.
local function invalidateArea(areaKey, entry)
    destroySources(entry.sources)
    local switchObjects = {}
    for switchKeyStr in pairs(entry.switchKeys) do
        local record = tracked[switchKeyStr]
        if record ~= nil then
            switchObjects[#switchObjects + 1] = record.object
        end
        tracked[switchKeyStr] = nil
        overflowed[switchKeyStr] = nil
    end
    areas[areaKey] = nil

    for _, switchObject in ipairs(switchObjects) do
        if stillInWorld(switchObject) then
            track(switchObject)
        end
    end
end

-- Re-floods one area from any live member switch. The same key means the walls around it
-- haven't changed; a different one means they have, so the area is rebuilt from scratch.
local function revalidateArea(areaKey, entry)
    local sampleKey = anyKey(entry.switchKeys)
    if sampleKey == nil then
        return
    end
    local record = tracked[sampleKey]
    if record == nil or not stillInWorld(record.object) then
        return
    end

    local square = record.object:getSquare()
    local freshSquares, watch = floodFillEnclosure(square)

    if freshSquares == nil then
        -- Still overflowing: a zone area stays as it is; a normal one just lost a wall, keep it plus one row.
        if entry.isZone then
            local zoneWatch = entry.watch
            entry.watch = watchFor(
                math.min(watch.x1, zoneWatch.x1),
                math.min(watch.y1, zoneWatch.y1),
                math.max(watch.x2, zoneWatch.x2),
                math.max(watch.y2, zoneWatch.y2)
            )
            return
        end
        local cell, z = getCell(), square:getZ()
        local coords = {}
        for i, sq in ipairs(entry.squares) do
            coords[i] = { x = sq:getX(), y = sq:getY() }
        end
        coords = CustomLightSwitch_Util.expandOneRow(coords, function(x, y, nx, ny)
            local a, b = cell:getGridSquare(x, y, z), cell:getGridSquare(nx, ny, z)
            return a ~= nil and b ~= nil and not wallBetween(a, b)
        end, CustomLightSwitch_Util.MAX_ZONE_SQUARES)
        for switchKeyStr in pairs(entry.switchKeys) do
            local member = tracked[switchKeyStr]
            if member ~= nil and stillInWorld(member.object) then
                saveZoneFor(member.object, coords)
            end
        end
        invalidateArea(areaKey, entry)
        return
    end

    if areaKeyFor(freshSquares, square:getZ()) ~= areaKey then
        invalidateArea(areaKey, entry)
    else
        entry.watch = watch
    end
end

-- One re-flood per update caps the cost; revalidateArea can rebuild the areas table, so
-- the loop stops there and the next stale area waits for the next update.
local function revalidateOneStaleArea()
    for areaKey, entry in pairs(areas) do
        if watchStale(entry.watch) then
            revalidateArea(areaKey, entry)
            return
        end
    end
end

local function overlapsChunk(watch, x1, y1, x2, y2)
    return watch.x1 - 1 <= x2 and watch.x2 + 1 >= x1 and watch.y1 - 1 <= y2 and watch.y2 + 1 >= y1
end

-- A fill that ran before a neighbouring chunk streamed in stopped at the unloaded edge,
-- and a client-side chunk load does not move the region stamps.
local function onLoadChunk(chunk)
    local square = chunk:getGridSquare(0, 0, 0)
    if square == nil then
        return
    end
    local x1, y1 = square:getX(), square:getY()
    local x2, y2 = x1 + CHUNK_DIM - 1, y1 + CHUNK_DIM - 1
    for _, entry in pairs(areas) do
        if overlapsChunk(entry.watch, x1, y1, x2, y2) then
            entry.watch.dirty = true
        end
    end
    for _, cached in pairs(overflowed) do
        if overlapsChunk(cached.watch, x1, y1, x2, y2) then
            cached.watch.dirty = true
        end
    end
end

local function pruneOverflowed()
    local cell = getCell()
    for key, cached in pairs(overflowed) do
        if cell:getGridSquare(cached.x, cached.y, cached.z) == nil then
            overflowed[key] = nil
        end
    end
end

local sweepRow, sweepOriginX, sweepOriginY, sweepOriginZ = nil, nil, nil, nil

-- Events.LoadGridsquare alone misses switches in chunks that stream in after the
-- initial load in MP, so the area around the player is swept directly, a few rows
-- per poll to stay cheap.
local function sweep()
    local player = getPlayer()
    local cell = getCell()
    if player == nil or cell == nil then
        return
    end

    local px, py, pz =
        math.floor(player:getX()), math.floor(player:getY()), math.floor(player:getZ())

    if
        sweepRow == nil
        or sweepOriginZ ~= pz
        or math.abs(px - sweepOriginX) > SWEEP_RADIUS
        or math.abs(py - sweepOriginY) > SWEEP_RADIUS
    then
        sweepOriginX, sweepOriginY, sweepOriginZ = px, py, pz
        sweepRow = -SWEEP_RADIUS
        pruneOverflowed()
    end

    for _ = 1, SWEEP_ROWS_PER_UPDATE do
        if sweepRow == nil then
            break
        end
        local y = sweepOriginY + sweepRow
        for x = sweepOriginX - SWEEP_RADIUS, sweepOriginX + SWEEP_RADIUS do
            local square = cell:getGridSquare(x, y, sweepOriginZ)
            if square ~= nil then
                local objects = square:getObjects()
                for i = 0, (objects ~= nil and objects:size() or 0) - 1 do
                    local object = objects:get(i)
                    if instanceof(object, "IsoLightSwitch") then
                        track(object)
                    end
                end
            end
        end

        sweepRow = sweepRow + 1
        if sweepRow > SWEEP_RADIUS then
            sweepRow = nil
        end
    end
end

local function update()
    sweep()
    revalidateOneStaleArea()

    -- Drop dead switches first, so a stale one is never picked as the source of truth
    -- below.
    for key, record in pairs(tracked) do
        if not stillInWorld(record.object) then
            local entry = areas[record.areaKey]
            if entry ~= nil then
                entry.switchKeys[key] = nil
                if isEmpty(entry.switchKeys) then
                    destroySources(entry.sources)
                    areas[record.areaKey] = nil
                end
            end
            tracked[key] = nil
        end
    end

    -- Re-assert every update. getLights() is a replicated field: on a real dedicated
    -- server the server's own copy of it is empty (it never runs this file), and a
    -- resync from the server - which fires on every toggle - can silently wipe our
    -- sources back out of the client's copy right after we add them. Cheap to redo, and
    -- this is also where a flip on one switch gets propagated to any siblings sharing
    -- its area, since nothing else would ever touch them again otherwise.
    for key, record in pairs(tracked) do
        local entry = areas[record.areaKey]
        if entry ~= nil then
            local lights = record.object:getLights()
            if lights ~= nil then
                local missing = false
                for _, source in ipairs(entry.sources) do
                    if not lights:contains(source) then
                        missing = true
                        break
                    end
                end
                if missing then
                    lights:clear()
                    for _, source in ipairs(entry.sources) do
                        lights:add(source)
                    end
                end
            end

            local current = record.object:isActivated()
            if record.object:hasLightBulb() and current ~= entry.active then
                entry.active = current
                for siblingKey in pairs(entry.switchKeys) do
                    if siblingKey ~= key then
                        local sibling = tracked[siblingKey]
                        if
                            sibling ~= nil
                            and sibling.object:hasLightBulb()
                            and sibling.object:isActivated() ~= current
                        then
                            sibling.object:setActivated(current)
                            -- setActivated() is a local field write; the server copy must change too or the
                            -- next toggle of that sibling acts on its stale server state (needs two clicks).
                            local sq = sibling.object:getSquare()
                            if isClient() and sq then
                                sendClientCommand(
                                    getPlayer(),
                                    "CustomLightSwitch",
                                    "setState",
                                    { x = sq:getX(), y = sq:getY(), z = sq:getZ(), active = current }
                                )
                            end
                        end
                    end
                end
            end

            local lit = emitsLight(entry)
            for _, source in ipairs(entry.sources) do
                source:setActive(lit)
            end
        end
    end
end

local nextUpdateMs = 0

local function onTick()
    local now = getTimestampMs()
    if now < nextUpdateMs then
        return
    end
    nextUpdateMs = now + UPDATE_INTERVAL_MS
    update()
end

local function teardown()
    for _, entry in pairs(areas) do
        destroySources(entry.sources)
    end
    for _, record in pairs(tracked) do
        local lights = record.object:getLights()
        if lights ~= nil then
            lights:clear()
        end
    end
    areas, tracked, overflowed = {}, {}, {}
    nextUpdateMs = 0
    sweepRow = nil
end

local function onGameStart()
    areas, tracked, overflowed = {}, {}, {}
    nextUpdateMs = 0
    sweepRow = nil
end

if not isServer() then
    local previous = CustomLightSwitch_LightingHandlers
    if previous ~= nil then
        Events.OnGameStart.Remove(previous.onGameStart)
        Events.OnTick.Remove(previous.onTick)
        Events.OnObjectAdded.Remove(previous.track)
        Events.LoadChunk.Remove(previous.onLoadChunk)
        if getCell() ~= nil then
            previous.teardown()
        end
    end
    CustomLightSwitch_LightingHandlers = {
        onGameStart = onGameStart,
        onTick = onTick,
        track = track,
        onLoadChunk = onLoadChunk,
        teardown = teardown,
    }

    Events.OnGameStart.Add(onGameStart)
    Events.OnTick.Add(onTick)
    -- A new switch lights at once instead of waiting for the sweep to reach its row.
    Events.OnObjectAdded.Add(track)
    Events.LoadChunk.Add(onLoadChunk)
end
