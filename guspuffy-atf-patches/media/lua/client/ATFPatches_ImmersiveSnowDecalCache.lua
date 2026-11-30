--[[
Immersive Snow (workshop 3810071828) draws every footprint, tire track and
path decal from Lua each frame. Buffer:render (ISnow_Decals.lua) walks its
8x8 cells, culls each entry against the level, the radius and the screen,
picks its fade texture and calls Render3DItem. About 900 decals on screen
cost 2 ms a frame, and more than half of that is the Lua walk, which gives
the same answer every frame while nothing changes.

This patch wraps Buffer.render on the metatable all decal buffers share, so
it covers footprints, tire tracks, paths, thaw patches and animal tracks, and
it leaves the mod's event callbacks registered as they are. When a buffer has
settled, the mod's own render runs once with Render3DItem and getRenderer
swapped for recorders. The draw list is therefore the mod's own, with its
culling, fade levels and blend calls. Later frames replay that list with one
Render3DItem per decal and one carrier item per texture. Render3DItem places
each decal from the live camera, so a replayed frame draws the same pixels.

A recording is dropped when
  - any Buffer method that changes entries runs (push, kill, age, trim, ...),
  - the view leaves the recorded window, or the level, radius or player
    changes,
  - the player moves further than the radius leaves room for.
While the view moves, the recording is made for a window movePad world units
wider than the screen on each side (the screen size the mod reads is padded
for that one call), so walking re-records every few tiles instead of every
frame. The extra decals are off screen. Once the view rests, the list is
recorded again without the pad.

Buffers that change every frame go to the mod untouched: lit buffers (texture
picked from the square's light), buffers with entries fading out, and the
Project Viewpoint export.

Every AUDIT_MS a resting recording is made again and compared with the old
one. A difference means the mod changed its drawing in a way this patch does
not track (an option that picks other textures, or a mod update). The new
list is used, and after MAX_AUDIT_FAILS differences the patch turns itself
off and the mod draws as before.

Switches (Options > Mods > "ATF Patches - Immersive Snow decals", or the
fields of ATFPatches_ISnowDecalCache):
  enabled       replay recordings (default on, draws the same pixels)
  cullUnseen    false, "los" or "cone". Hides decals on squares the player
                has no line of sight to, or cannot see right now. Visible
                change, default off.
  maxPerBuffer  draws only the nearest N decals of each buffer, 0 for all.
                Visible change, default 0.

ATFPatches_ISnowDecalCache also holds the originals, restore(), status() and
the counters.
]]

if not isClient() then
    return
end

local OPTIONS_ID = "ATFPatchesISnowDecals"
local CARRIER_ITEM = "ISnow.Decal"
local VALIDATED_VERSION = "0.5.2"

-- The mod culls 3 world units beyond the screen edge. A larger figure here only
-- shortens how far the player may move under one recording.
local MOD_MARGIN = 4
local MOVE_PAD = 3
local STILL_MS = 400
local AUDIT_MS = 3000
local UNSEEN_MS = 250
local MAX_CARRIERS = 4096
local MAX_BACKOFF = 64
local MAX_AUDIT_FAILS = 3
local GOOD_RUN = 6
local EPS = 1e-6
local SQUARE_KEY = 1048576
local NEVER = 1e300

-- Methods that leave what render draws unchanged. Every other Buffer method
-- bumps the buffer's stamp, so a method a mod update adds counts as a change.
local PURE = {
    render = true,
    exportVP = true,
    count = true,
    fading = true,
    ageOf = true,
    fadeTime = true,
    dropFaded = true,
    pruneCells = true,
}

local REQUIRED =
    { "render", "count", "fading", "fadeTime", "fadeOut", "push", "kill", "retexture", "dropFaded" }

local GLOBALS = {
    "Render3DItem",
    "getRenderer",
    "instanceItem",
    "getmetatable",
    "getSpecificPlayer",
    "getTimestampMs",
    "getCell",
    "isoToScreenX",
    "isoToScreenY",
    "getPlayerScreenLeft",
    "getPlayerScreenTop",
    "getPlayerScreenWidth",
    "getPlayerScreenHeight",
}

local function log(msg)
    print("[ATFPatches] ImmersiveSnow decal cache: " .. msg)
end

local previous = ATFPatches_ISnowDecalCache
if type(previous) == "table" and type(previous.restore) == "function" then
    previous.restore()
end

local P = {
    enabled = true,
    cullUnseen = false,
    maxPerBuffer = 0,
    movePad = MOVE_PAD,
    applied = false,
    replayed = 0,
    captured = 0,
    rejected = 0,
    passed = 0,
    decals = 0,
    considered = 0,
    audits = 0,
    auditFails = 0,
    buffers = {},
}
ATFPatches_ISnowDecalCache = P

local function syncOptions()
    local options = PZAPI
        and PZAPI.ModOptions
        and PZAPI.ModOptions.getOptions
        and PZAPI.ModOptions:getOptions(OPTIONS_ID)
    if not options then
        return
    end
    local cache, unseen, max =
        options:getOption("Cache"),
        options:getOption("HideUnseen"),
        options:getOption("MaxPerLayer")
    if cache then
        P.enabled = cache:getValue() ~= false
    end
    if unseen then
        P.cullUnseen = unseen:getValue() == true and "los" or false
    end
    if max then
        P.maxPerBuffer = math.max(0, math.floor(tonumber(max:getValue()) or 0))
    end
end

local function initOptions()
    if
        not (PZAPI and PZAPI.ModOptions and PZAPI.ModOptions.create and PZAPI.ModOptions.getOptions)
    then
        return
    end
    local options = PZAPI.ModOptions:getOptions(OPTIONS_ID)
    if not options then
        options = PZAPI.ModOptions:create(OPTIONS_ID, "ATF Patches - Immersive Snow decals")
        options:addTickBox(
            "Cache",
            "Reuse the decal draw list between frames",
            true,
            "Draws the same footprints and tracks with less work per frame. Turn off to let Immersive Snow draw them itself."
        )
        options:addTickBox(
            "HideUnseen",
            "Hide decals out of line of sight",
            false,
            "Skips footprints and tracks on squares your character has no line of sight to. Fewer decals to draw, and a visible change."
        )
        options:addSlider(
            "MaxPerLayer",
            "Most decals per layer (0 = no limit)",
            0,
            2000,
            50,
            0,
            "Draws only the nearest footprints or tracks of each layer. A visible change when the limit is below what is on screen."
        )
    end
    options.apply = syncOptions
end

local function modVersion()
    local info = getModInfoByID and getModInfoByID("ImmersiveSnow")
    return info and info:getModVersion() or nil
end

local function applyPatch()
    if P.applied then
        return true
    end
    if type(ISnow) ~= "table" or type(ISnow.Decals) ~= "table" then
        return false, "Immersive Snow not loaded"
    end
    local Decals = ISnow.Decals
    for i = 1, #GLOBALS do
        if type(_G[GLOBALS[i]]) ~= "function" then
            return false, GLOBALS[i] .. " missing"
        end
    end
    if
        type(Decals.newBuffer) ~= "function"
        or type(Decals.resetBlend) ~= "function"
        or type(Decals.viewBounds) ~= "function"
        or type(Decals.carrier) ~= "function"
    then
        return false, "ISnow.Decals changed shape"
    end
    local probe = Decals.newBuffer(function()
        return 1
    end)
    local Buffer = getmetatable(probe)
    if
        type(Buffer) ~= "table"
        or Buffer.__index ~= Buffer
        or probe.lit ~= false
        or probe.multiply ~= false
        or probe.drawn ~= 0
        or type(probe.head) ~= "number"
        or type(probe.tail) ~= "number"
        or type(probe.fadeNext) ~= "number"
    then
        return false, "decal buffer changed shape"
    end
    for i = 1, #REQUIRED do
        if type(Buffer[REQUIRED[i]]) ~= "function" then
            return false, "Buffer." .. REQUIRED[i] .. " missing"
        end
    end

    local originals = {}
    for name, fn in pairs(Buffer) do
        if type(fn) == "function" then
            originals[name] = fn
        end
    end
    local origRender = originals.render
    local origFadeOut = originals.fadeOut
    local realR3D = Render3DItem
    local realGetRenderer = getRenderer
    local realLeft, realTop = getPlayerScreenLeft, getPlayerScreenTop
    local realWidth, realHeight = getPlayerScreenWidth, getPlayerScreenHeight
    local resetBlend = Decals.resetBlend
    local gen = {}

    local carriers = {}
    local carrierCount = 0

    local function carrierFor(tex)
        local item = carriers[tex]
        if item then
            return item
        end
        if carrierCount >= MAX_CARRIERS then
            return nil
        end
        item = instanceItem(CARRIER_ITEM)
        if not item then
            return nil
        end
        item:setWorldTexture(tex)
        carriers[tex] = item
        carrierCount = carrierCount + 1
        return item
    end

    local function disable(why)
        P.enabled = false
        P.disabledWhy = why
        log(why .. ", patch off")
    end

    -- The recording in progress. While it is set the mod's render draws nothing.
    local rec = nil

    local function recordR3D(item, sq, x, y, z, rot)
        local c = rec
        if not c then
            return realR3D(item, sq, x, y, z, rot)
        end
        if item ~= c.item or rot ~= -1 or c.post then
            c.bad = true
            return
        end
        local n = c.n + 1
        c.n = n
        c.xs[n], c.ys[n], c.zs[n] = x, y, z
        c.texs[n] = item:getWorldTexture()
    end

    local rendererProxy = setmetatable({}, {
        __index = function(_, name)
            return function(_, ...)
                local c = rec
                if c and name == "glBlendFuncSeparate" then
                    local a, b, d, e, extra = ...
                    if extra ~= nil or type(e) ~= "number" then
                        c.bad = true
                    elseif c.n == 0 and not c.pre then
                        c.pre = { a, b, d, e }
                    elseif c.n > 0 and not c.post then
                        c.post = { a, b, d, e }
                    else
                        c.bad = true
                    end
                    return
                end
                if c then
                    c.bad = true
                end
                local r = realGetRenderer()
                return r[name](r, ...)
            end
        end,
    })

    local function recordGetRenderer()
        return rendererProxy
    end

    local padPlayer, padX, padY = nil, 0, 0

    local function paddedLeft(playerIndex)
        local v = realLeft(playerIndex)
        if playerIndex == padPlayer then
            return v - padX
        end
        return v
    end

    local function paddedTop(playerIndex)
        local v = realTop(playerIndex)
        if playerIndex == padPlayer then
            return v - padY
        end
        return v
    end

    local function paddedWidth(playerIndex)
        local v = realWidth(playerIndex)
        if playerIndex == padPlayer then
            return v + 2 * padX
        end
        return v
    end

    local function paddedHeight(playerIndex)
        local v = realHeight(playerIndex)
        if playerIndex == padPlayer then
            return v + 2 * padY
        end
        return v
    end

    local function padScreen(view, pad)
        padPlayer, padX, padY = view.playerIndex, pad * view.kx, pad * view.ky
        getPlayerScreenLeft, getPlayerScreenTop = paddedLeft, paddedTop
        getPlayerScreenWidth, getPlayerScreenHeight = paddedWidth, paddedHeight
    end

    local function unpadScreen()
        padPlayer = nil
        if getPlayerScreenLeft == paddedLeft then
            getPlayerScreenLeft = realLeft
        end
        if getPlayerScreenTop == paddedTop then
            getPlayerScreenTop = realTop
        end
        if getPlayerScreenWidth == paddedWidth then
            getPlayerScreenWidth = realWidth
        end
        if getPlayerScreenHeight == paddedHeight then
            getPlayerScreenHeight = realHeight
        end
    end

    -- Whether the mod's screen bounds widen by exactly the pad when the screen
    -- size it reads is padded. Checked once, on the first moving view.
    local padWorks = nil

    local function padUsable(view)
        if padWorks ~= nil then
            return padWorks
        end
        local pad = 2
        local a0, a1, b0, b1 = Decals.viewBounds(view.playerIndex, view.px, view.py, view.pz)
        padScreen(view, pad)
        local ok, c0, c1, d0, d1 =
            pcall(Decals.viewBounds, view.playerIndex, view.px, view.py, view.pz)
        unpadScreen()
        padWorks = ok
            and a0 ~= nil
            and c0 ~= nil
            and math.abs(a0 - c0 - pad) < EPS
            and math.abs(c1 - a1 - pad) < EPS
            and math.abs(b0 - d0 - pad) < EPS
            and math.abs(d1 - b1 - pad) < EPS
        if not padWorks then
            log(
                "the mod's screen bounds do not follow the screen size, recording only while the view rests"
            )
        end
        return padWorks
    end

    -- The player's screen as ranges of x - y (u) and x + y (v) on the player's
    -- level, worked out once a frame for all buffers.
    local views = {}

    local function frameView(playerIndex)
        local now = getTimestampMs()
        local view = views[playerIndex]
        if view and view.now == now then
            return view.ok and view or nil
        end
        if not view then
            view = { playerIndex = playerIndex, restSince = now }
            views[playerIndex] = view
        end
        view.now = now
        view.ok = false
        local player = getSpecificPlayer(playerIndex)
        if not player then
            return nil
        end
        local sq = player:getCurrentSquare()
        if not sq then
            return nil
        end
        local px, py, pz = player:getX(), player:getY(), math.floor(player:getZ())
        local sx0, sy0 =
            isoToScreenX(playerIndex, px, py, pz), isoToScreenY(playerIndex, px, py, pz)
        local kx = isoToScreenX(playerIndex, px + 1, py, pz) - sx0
        local ky = isoToScreenY(playerIndex, px + 1, py, pz) - sy0
        if not (kx > 0 and ky > 0) then
            return nil
        end
        local left, top = realLeft(playerIndex), realTop(playerIndex)
        local u, v = px - py, px + py
        local u0, u1 = u + (left - sx0) / kx, u + (left + realWidth(playerIndex) - sx0) / kx
        local v0, v1 = v + (top - sy0) / ky, v + (top + realHeight(playerIndex) - sy0) / ky
        if
            u0 ~= view.u0
            or u1 ~= view.u1
            or v0 ~= view.v0
            or v1 ~= view.v1
            or px ~= view.px
            or py ~= view.py
            or pz ~= view.pz
        then
            view.restSince = now
        end
        view.player, view.sq = player, sq
        view.px, view.py, view.pz = px, py, pz
        view.kx, view.ky = kx, ky
        view.u0, view.u1, view.v0, view.v1 = u0, u1, v0, v1
        view.still = now - view.restSince >= STILL_MS
        view.ok = true
        return view
    end

    -- 2: the view the recording was made for. 1: a view the recording covers. 0: neither.
    local function fits(st, view)
        if
            view.u0 == st.u0
            and view.u1 == st.u1
            and view.v0 == st.v0
            and view.v1 == st.v1
            and view.px == st.px
            and view.py == st.py
        then
            return 2
        end
        local pad = st.pad
        if pad > 0 then
            pad = pad - EPS
        end
        if
            view.u0 < st.u0 - pad
            or view.u1 > st.u1 + pad
            or view.v0 < st.v0 - pad
            or view.v1 > st.v1 + pad
        then
            return 0
        end
        local dx, dy = view.px - st.px, view.py - st.py
        if dx * dx + dy * dy > st.move2 then
            return 0
        end
        return 1
    end

    -- How far the player may move before the mod's radius could cut a decal in the recorded window.
    local function moveRoom(view, radius, pad)
        local m = pad + MOD_MARGIN
        local u0, u1, v0, v1 = view.u0 - m, view.u1 + m, view.v0 - m, view.v1 + m
        local px, py = view.px, view.py
        local far2 = 0
        local function corner(u, v)
            local dx, dy = (u + v) / 2 - px, (v - u) / 2 - py
            local d2 = dx * dx + dy * dy
            if d2 > far2 then
                far2 = d2
            end
        end
        corner(u0, v0)
        corner(u0, v1)
        corner(u1, v0)
        corner(u1, v1)
        local room = radius - math.sqrt(far2)
        return room > 0 and room or 0
    end

    -- A recording that died young doubles the settle time its buffer needs before the next one.
    local function retire(st)
        if not st.rawN then
            return
        end
        if st.run < GOOD_RUN then
            st.need = math.min(MAX_BACKOFF, st.need * 2)
        else
            st.need = 1
        end
        st.rawN = nil
    end

    local function passThrough(self, st, playerIndex, radius)
        retire(st)
        P.passed = P.passed + 1
        return origRender(self, playerIndex, radius)
    end

    local function capture(self, view, radius, pad)
        local c = { n = 0, xs = {}, ys = {}, zs = {}, texs = {}, item = Decals.carrier() }
        rec = c
        Render3DItem = recordR3D
        getRenderer = recordGetRenderer
        if pad > 0 then
            padScreen(view, pad)
        end
        local ok, err = pcall(origRender, self, view.playerIndex, radius)
        unpadScreen()
        if Render3DItem == recordR3D then
            Render3DItem = realR3D
        end
        if getRenderer == recordGetRenderer then
            getRenderer = realGetRenderer
        end
        rec = nil
        P.captured = P.captured + 1
        if not ok then
            error(err, 0)
        end
        local n = c.n
        if c.bad or n ~= self.drawn or (c.pre == nil) ~= (c.post == nil) or (n == 0 and c.pre) then
            return nil
        end
        local items, texs = {}, c.texs
        for i = 1, n do
            local tex = texs[i]
            local item = tex and carrierFor(tex)
            if not item then
                return nil
            end
            items[i] = item
        end
        c.items = items
        return c
    end

    local function sameList(st, c)
        local n = c.n
        if n ~= st.rawN then
            return false
        end
        local xs, ys, zs, items = st.rawXs, st.rawYs, st.rawZs, st.rawItems
        local cx, cy, cz, ci = c.xs, c.ys, c.zs, c.items
        for i = 1, n do
            if xs[i] ~= cx[i] or ys[i] ~= cy[i] or zs[i] ~= cz[i] or items[i] ~= ci[i] then
                return false
            end
        end
        return true
    end

    -- Builds the list replay draws from the recorded one, applying the switches.
    local function refine(st, view)
        local n = st.rawN
        local mode, cap = P.cullUnseen, P.maxPerBuffer
        local rx, ry, rz, ritems = st.rawXs, st.rawYs, st.rawZs, st.rawItems
        st.mode, st.cap = mode, cap
        st.refineAt = NEVER
        if not mode and not (cap > 0 and n > cap) then
            st.n, st.items, st.xs, st.ys, st.zs = n, ritems, rx, ry, rz
            return
        end
        local keep = {}
        local kept = n
        if mode then
            local cell = getCell()
            local playerIndex, pz = st.playerIndex, st.pz
            local cone = mode == "cone"
            local seen = {}
            for i = 1, n do
                local sx, sy = math.floor(rx[i]), math.floor(ry[i])
                local k = sx * SQUARE_KEY + sy
                local s = seen[k]
                if s == nil then
                    local sq = cell:getGridSquare(sx, sy, pz)
                    if not sq then
                        s = false
                    elseif cone then
                        s = sq:isCanSee(playerIndex) == true
                    else
                        s = sq:isCouldSee(playerIndex) == true
                    end
                    seen[k] = s
                end
                keep[i] = s
                if not s then
                    kept = kept - 1
                end
            end
            st.refineAt = view.now + UNSEEN_MS
        end
        if cap > 0 and kept > cap then
            local px, py = view.px, view.py
            local d2, sorted, m = {}, {}, 0
            for i = 1, n do
                if keep[i] ~= false then
                    local dx, dy = rx[i] - px, ry[i] - py
                    local d = dx * dx + dy * dy
                    d2[i] = d
                    m = m + 1
                    sorted[m] = d
                end
            end
            table.sort(sorted)
            local limit = sorted[cap]
            for i = 1, n do
                if keep[i] ~= false and d2[i] > limit then
                    keep[i] = false
                end
            end
        end
        local items, xs, ys, zs, m = {}, {}, {}, {}, 0
        for i = 1, n do
            if keep[i] ~= false then
                m = m + 1
                items[m], xs[m], ys[m], zs[m] = ritems[i], rx[i], ry[i], rz[i]
            end
        end
        st.n, st.items, st.xs, st.ys, st.zs = m, items, xs, ys, zs
    end

    local function drawList(r3d, sq, n, items, xs, ys, zs)
        for i = 1, n do
            r3d(items[i], sq, xs[i], ys[i], zs[i], -1)
        end
    end

    local function replay(self, st, view, blendReset)
        if view.now >= st.refineAt or st.mode ~= P.cullUnseen or st.cap ~= P.maxPerBuffer then
            refine(st, view)
        end
        local n = st.n
        self.drawn = st.rawN
        st.run = st.run + 1
        P.replayed = P.replayed + 1
        P.considered = P.considered + st.rawN
        if n == 0 then
            return
        end
        local pre = st.pre
        if not blendReset and not resetBlend(view.player) and pre then
            self.drawn = 0
            return
        end
        local renderer = pre and realGetRenderer()
        if pre then
            renderer:glBlendFuncSeparate(pre[1], pre[2], pre[3], pre[4])
        end
        local ok, err = pcall(drawList, realR3D, view.sq, n, st.items, st.xs, st.ys, st.zs)
        if pre then
            local post = st.post
            renderer:glBlendFuncSeparate(post[1], post[2], post[3], post[4])
        end
        P.decals = P.decals + n
        if not ok then
            disable("replay failed (" .. tostring(err) .. ")")
        end
    end

    local function render(self, playerIndex, radius)
        if not P.enabled or Decals.toViewpoint or self.lit == true or self:count() == 0 then
            return origRender(self, playerIndex, radius)
        end
        local view = frameView(playerIndex)
        if not view then
            return origRender(self, playerIndex, radius)
        end
        local st = self.atfCache
        if not st or st.gen ~= gen then
            st = { gen = gen, need = 1, stable = 0, run = 0 }
            self.atfCache = st
            P.buffers[#P.buffers + 1] = self
        end
        local stamp = self.atfStamp or 0
        local now = view.now
        local hot = self.atfFadeHot
        if self:fading() > 0 or (hot and now < hot) then
            st.seen, st.stable = stamp, 0
            return passThrough(self, st, playerIndex, radius)
        end

        local audit = false
        if
            st.rawN
            and st.stamp == stamp
            and st.pz == view.pz
            and st.radius == radius
            and st.playerIndex == playerIndex
        then
            local fit = fits(st, view)
            local loose = st.pad > 0 or fit == 1
            if fit == 2 and not loose and now >= st.auditAt then
                audit = true
            elseif fit > 0 and not (loose and view.still) then
                return replay(self, st, view)
            end
        end

        if st.seen == stamp then
            st.stable = st.stable + 1
        else
            st.stable = 0
        end
        st.seen = stamp
        if st.stable < st.need then
            return passThrough(self, st, playerIndex, radius)
        end

        local pad = 0
        if not view.still and P.movePad > 0 and padUsable(view) then
            pad = P.movePad
        end
        local c = capture(self, view, radius, pad)
        st.stable = 0
        -- With its blank texture missing the mod draws no multiply decal, which is not worth keeping.
        if c and c.n == 0 and self.multiply and not resetBlend(view.player) then
            c = nil
        end
        if not c then
            P.rejected = P.rejected + 1
            retire(st)
            st.need = math.min(MAX_BACKOFF, st.need * 2)
            return origRender(self, playerIndex, radius)
        end
        local stampAfter = self.atfStamp or 0
        if audit then
            P.audits = P.audits + 1
            if stampAfter == stamp and not sameList(st, c) then
                P.auditFails = P.auditFails + 1
                log(
                    "a recorded draw list went stale ("
                        .. st.rawN
                        .. " decals recorded, "
                        .. c.n
                        .. " now)"
                )
                if P.auditFails >= MAX_AUDIT_FAILS then
                    st.rawN = nil
                    disable("draw lists keep going stale")
                    return origRender(self, playerIndex, radius)
                end
            end
        else
            retire(st)
            st.run = 0
        end
        st.rawN, st.rawItems, st.rawXs, st.rawYs, st.rawZs = c.n, c.items, c.xs, c.ys, c.zs
        st.pre, st.post = c.pre, c.post
        -- the stamp after the mod's render, which retextures and kills entries itself
        st.stamp = stampAfter
        st.px, st.py, st.pz, st.radius, st.playerIndex =
            view.px, view.py, view.pz, radius, playerIndex
        st.u0, st.u1, st.v0, st.v1 = view.u0, view.u1, view.v0, view.v1
        st.pad = pad
        local room = moveRoom(view, radius, pad)
        st.move2 = room * room
        st.auditAt = now + AUDIT_MS
        refine(st, view)
        return replay(self, st, view, c.n > 0)
    end

    for name, fn in pairs(originals) do
        if not PURE[name] then
            if name == "fadeOut" then
                Buffer[name] = function(self, e, now)
                    self.atfStamp = (self.atfStamp or 0) + 1
                    local untilMs = (now or getTimestampMs()) + self:fadeTime(e) + 250
                    if not self.atfFadeHot or untilMs > self.atfFadeHot then
                        self.atfFadeHot = untilMs
                    end
                    return origFadeOut(self, e, now)
                end
            else
                Buffer[name] = function(self, ...)
                    self.atfStamp = (self.atfStamp or 0) + 1
                    return fn(self, ...)
                end
            end
        end
    end
    Buffer.render = render

    P.Buffer = Buffer
    P.originals = originals
    P.applied = true
    P.restore = function()
        if not P.applied then
            return
        end
        for name, fn in pairs(originals) do
            Buffer[name] = fn
        end
        rec = nil
        unpadScreen()
        if Render3DItem == recordR3D then
            Render3DItem = realR3D
        end
        if getRenderer == recordGetRenderer then
            getRenderer = realGetRenderer
        end
        P.applied = false
    end
    P.status = function()
        local parts = {}
        for i = 1, #P.buffers do
            local b = P.buffers[i]
            local st = b.atfCache
            parts[#parts + 1] = string.format(
                "[%d %s%s entries=%d recorded=%s drawn=%s pad=%s need=%d]",
                i,
                b.multiply and "multiply" or "alpha",
                b.lit and " lit" or "",
                b:count(),
                tostring(st.rawN),
                tostring(st.rawN and st.n),
                tostring(st.pad),
                st.need
            )
        end
        return string.format(
            "applied=%s enabled=%s off=%s unseen=%s max=%d pad=%s replays=%d considered=%d drawn=%d captured=%d rejected=%d passed=%d audits=%d auditFails=%d carriers=%d %s",
            tostring(P.applied),
            tostring(P.enabled),
            tostring(P.disabledWhy),
            tostring(P.cullUnseen),
            P.maxPerBuffer,
            tostring(P.movePad),
            P.replayed,
            P.considered,
            P.decals,
            P.captured,
            P.rejected,
            P.passed,
            P.audits,
            P.auditFails,
            carrierCount,
            table.concat(parts, " ")
        )
    end
    local version = modVersion()
    log(
        "applied to Immersive Snow "
            .. tostring(version)
            .. (
                version ~= VALIDATED_VERSION
                    and " (written against " .. VALIDATED_VERSION .. ")"
                or ""
            )
    )
    return true
end

pcall(initOptions)

local function onFirstTick()
    Events.OnTick.Remove(onFirstTick)
    if PZAPI and PZAPI.ModOptions and PZAPI.ModOptions.load then
        pcall(PZAPI.ModOptions.load, PZAPI.ModOptions)
    end
    pcall(syncOptions)
    local ok, done, why = pcall(applyPatch)
    if not ok then
        log("apply failed (" .. tostring(done) .. "), patch off")
    elseif not done then
        log(tostring(why) .. ", patch off")
    end
end

Events.OnTick.Add(onFirstTick)
