package com.tracelab.app.scene

import com.pico.spatial.core.ecs.CollisionComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.InteractableComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.PhysicsMaterialResource
import com.pico.spatial.core.ecs.resource.ShapeResource
import com.pico.spatial.core.ecs.simulation.CollisionCastHitMode
import com.pico.spatial.core.ecs.simulation.CollisionFilter
import com.pico.spatial.core.ecs.simulation.CollisionGroup
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import com.tracelab.app.session.ProbeReport
import com.tracelab.app.session.SceneModel
import com.tracelab.app.session.ThermalView
import com.tracelab.engine.board.Board
import com.tracelab.engine.board.Track
import com.tracelab.engine.geom.Rect
import com.tracelab.engine.geom.Vec2
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.FitResult
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.Footprint2D
import com.tracelab.engine.mech.PackageProxies
import com.tracelab.engine.mech.Ray3
import com.tracelab.engine.mech.RayCast
import com.tracelab.engine.mech.Solid
import com.tracelab.engine.mech.SolidKind
import com.tracelab.engine.scenario.HeroScenario
import com.tracelab.engine.scenario.Pose
import kotlin.math.abs
import kotlin.math.sqrt

class BoardScene(private val board: Board, val frame: Entity, val c3: Entity, val c3Handle: Entity) {
    private val frameRect: Rect = board.outlineBounds
    private val cx = frameRect.center.x
    private val cy = frameRect.center.y
    private val editable = board.footprint(HeroScenario.EDITABLE_REF)

    private val groups = COPPER_ORDER.associateWith { name -> Entity().apply { setName(name) } }
    private val parts = Entity().apply { setName("parts") }
    private val lid = Entity().apply { setName("lid-cutaway") }
    private val core = ModelEntity(
        MeshResource.createBox(Vector3((frameRect.width * S).toFloat(), (frameRect.height * S).toFloat(), (BOARD_T * S).toFloat()), (1.0 * S).toFloat()),
        Look.pbr(Look.FR4, 0f, 0.8f),
    ).apply {
        setName("fr4-core")
        transform.setPosition(local(cx, cy, BOARD_T / 2))
    }
    private val sheets = groups.keys.filter { it.startsWith("In") }.associateWith {
        ModelEntity(MeshResource.createBox(Vector3((frameRect.width * S).toFloat(), (frameRect.height * S).toFloat(), 0.0004f), (1.0 * S).toFloat()), Look.pbr(Look.FR4, 0f, 0.9f, alpha = 0.16f))
    }
    private val copperMat = Look.pbr(Look.COPPER, 0.85f, 0.38f, emissive = 0.12f)
    private val newCopperMat = Look.unlit(Look.NEW_COPPER)
    private val placeholder = MeshResource.createBox(Vector3(0.001f, 0.001f, 0.001f), 0f)
    private val tracksTop = ModelEntity(placeholder, copperMat)
    private val tracksBottom = ModelEntity(placeholder, copperMat)
    private val newCopper = ModelEntity(placeholder, newCopperMat)
    private val goldMat = Look.pbr(Look.GOLD, 1f, 0.26f, emissive = 0.08f)
    private val holeMat = Look.unlit(Look.HOLE)
    private val pointerMesh = MeshResource.createBox(Vector3(1f, 1f, 1f))
    private val pointerClash = Look.unlit(Look.CLASH)
    private val pointerClear = Look.unlit(Look.CLEAR)
    private val pointer = ModelEntity(pointerMesh, pointerClash)
    private val readoutMesh = MeshResource.createPlane((READOUT_W_MM * S).toFloat(), (READOUT_W_MM / READOUT_ASPECT * S).toFloat())
    private val readout = ModelEntity(readoutMesh, Look.label(" ", Look.INK))
    private val readoutCache = HashMap<String, Material>()
    private val ribVisual = HashMap<String, Pair<ModelEntity, MeshResource>>()
    private val ribMaterials = mapOf(
        FitStatus.CLASH to Look.unlit(Look.CLASH, alpha = 0.9f),
        FitStatus.AT_RISK to Look.unlit(Look.AT_RISK, alpha = 0.9f),
        FitStatus.CLEAR to Look.unlit(Look.CLEAR, alpha = 0.9f),
    )
    private val thermalMesh = MeshResource.createPlane((frameRect.width * S).toFloat(), (frameRect.height * S).toFloat())
    private val thermalPlane = ModelEntity(thermalMesh, Look.unlit(0x000000, 0f))
    private val legend = ModelEntity(MeshResource.createPlane((48.0 * S).toFloat(), (10.0 * S).toFloat()), Look.texture(Overlays.legend("Example load · 5 V 1.5 A · 88 % buck efficiency assumed")))
    private val layerLabels = HashMap<String, ModelEntity>()
    private val bodyMeshes = HashMap<String, MeshResource>()
    private var lidSolids: List<Pair<Solid, Entity>> = emptyList()
    private var lidVariant = ""
    private var appliedVersion = -1
    private var tracksKey: List<Track>? = null
    private var explode = 0f
    private var geometry: BoardGeometry? = null
    val attached get() = geometry != null

    init {
        frame.transform.setEulerAngles(EulerAngles(pitch = TILT_DEGREES, yaw = 0f, roll = 0f))
        frame.addChild(core)
        groups.values.forEach { frame.addChild(it) }
        frame.addChild(parts)
        frame.addChild(lid)
        sheets.forEach { (name, sheet) -> groups.getValue(name).addChild(sheet) }
        buildParts()
        buildC3()
        groups.getValue("F.Cu").addChild(thermalPlane)
        thermalPlane.transform.setPosition(local(cx, cy, Z_THERMAL))
        thermalPlane.enabled = false
        frame.addChild(legend)
        legend.transform.setPosition(local(cx, frameRect.maxY + LEGEND_Y_MM, BOARD_T))
        legend.enabled = false
        frame.addChild(pointer)
        frame.addChild(readout)
        layoutLayers()
    }

    fun local(x: Double, y: Double, zMm: Double = 0.0) = Vector3(((x - cx) * S).toFloat(), (-(y - cy) * S).toFloat(), (zMm * S).toFloat())

    private fun addMesh(parent: Entity, prep: MeshPrep?, name: String, material: Material) {
        prep ?: return
        ModelEntity(Look.mesh(prep, name), material).also {
            it.setName(name)
            parent.addChild(it)
        }
    }

    fun attach(geometry: BoardGeometry) {
        buildStaticCopper(geometry)
        buildSilk(geometry)
        geometry.c3Pads?.let { c3.addChild(ModelEntity(Look.mesh(it, "C3 pads"), goldMat)) }
        val silkFrame = BoardGeometry.C3_SILK_FRAME
        c3.addChild(ModelEntity(MeshResource.createPlane((silkFrame.width * S).toFloat(), (silkFrame.height * S).toFloat()), Look.texture(geometry.c3Silk)).apply {
            transform.setPosition(Vector3(0f, 0f, ((BOARD_T + Z_SILK) * S).toFloat()))
        })
        geometry.recycleBitmaps()
        this.geometry = geometry
        layoutLayers()
    }

    private fun buildStaticCopper(geometry: BoardGeometry) {
        val maskMesh = MeshResource.createBox(Vector3((frameRect.width * S).toFloat(), (frameRect.height * S).toFloat(), (0.03 * S).toFloat()), (1.0 * S).toFloat())
        val maskMat = Look.pbr(Look.MASK, 0.05f, 0.32f, alpha = 0.84f, emissive = 0.35f)
        val labelMesh = MeshResource.createPlane((26.0 * S).toFloat(), (4.0 * S).toFloat())
        for (layer in geometry.layers) {
            val group = groups.getValue(layer.name)
            addMesh(group, layer.copper, "${layer.name} copper", copperMat)
            addMesh(group, layer.pads, "${layer.name} pads", goldMat)
            addMesh(group, layer.holes, "${layer.name} holes", holeMat)
            if (layer.name == "F.Cu" || layer.name == "B.Cu") {
                val sign = if (layer.name == "B.Cu") -1.0 else 1.0
                ModelEntity(maskMesh, maskMat).apply {
                    setName("${layer.name} solder mask")
                    transform.setPosition(local(cx, cy, sign * Z_MASK))
                    group.addChild(this)
                }
            }
            ModelEntity(labelMesh, Look.label(layer.label, Look.INK)).apply {
                transform.setPosition(local(frameRect.maxX + 34.0, frameRect.center.y, 0.2))
                enabled = false
                group.addChild(this)
                layerLabels[layer.name] = this
            }
        }
        groups.getValue("F.Cu").addChild(tracksTop)
        groups.getValue("B.Cu").addChild(tracksBottom)
        groups.getValue("F.Cu").addChild(newCopper)
    }

    private fun buildSilk(geometry: BoardGeometry) {
        ModelEntity(MeshResource.createPlane((frameRect.width * S).toFloat(), (frameRect.height * S).toFloat()), Look.texture(geometry.silk)).apply {
            setName("F.SilkS")
            transform.setPosition(local(cx, cy, Z_SILK))
            groups.getValue("F.Cu").addChild(this)
        }
    }

    private fun buildParts() {
        val cache = HashMap<String, Material>()
        fun mat(rgb: Int, metallic: Float, rough: Float, alpha: Float = 1f) = cache.getOrPut("$rgb/$metallic/$rough/$alpha") { Look.pbr(rgb, metallic, rough, alpha) }
        for (fp in board.footprints) {
            if (fp === editable || fp.isBack) continue
            val proxy = PackageProxies.proxy(fp) ?: continue
            val known = proxy.height != null
            val h = proxy.height?.nominal ?: UNKNOWN_HEIGHT_MM
            val material = when {
                !known -> mat(Look.UNKNOWN, 0f, 0.6f, 0.45f)
                fp.lib.contains("ESP32") -> mat(Look.SHIELD, 0.8f, 0.5f)
                fp.lib.contains("C_Elec") -> mat(Look.CAN, 0.85f, 0.4f)
                fp.lib.contains("WS2812") -> mat(0xF4F4F0, 0f, 0.4f)
                else -> mat(Look.EPOXY, 0.1f, 0.55f)
            }
            body(proxy.plan, h, material).also {
                it.setName("${fp.ref} body")
                parts.addChild(it)
            }
        }
    }

    private fun body(plan: Footprint2D, h: Double, material: Material): Entity = when (plan) {
        is Footprint2D.Box -> ModelEntity(bodyMeshes.getOrPut("box ${plan.half.x} ${plan.half.y} $h") { MeshResource.createBox(Vector3((plan.half.x * 2 * S).toFloat(), (plan.half.y * 2 * S).toFloat(), (h * S).toFloat()), (0.15 * S).toFloat()) }, material).apply {
            transform.setPosition(local(plan.center.x, plan.center.y, BOARD_T + h / 2))
            transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = 0f, roll = plan.angleDeg.toFloat()))
        }
        is Footprint2D.Circle -> ModelEntity(bodyMeshes.getOrPut("cylinder ${plan.radius} $h") { MeshResource.createCylinder((h * S).toFloat(), (plan.radius * S).toFloat()) }, material).apply {
            transform.setPosition(local(plan.center.x, plan.center.y, BOARD_T + h / 2))
            transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
        }
    }

    private fun buildC3() {
        val can = ModelEntity(MeshResource.createCylinder((C3_HEIGHT * S).toFloat(), (C3_RADIUS * S).toFloat()), Look.pbr(Look.CAN, 0.95f, 0.22f)).apply {
            setName("C3 can")
            transform.setPosition(Vector3(0f, 0f, ((BOARD_T + C3_HEIGHT / 2) * S).toFloat()))
            transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
        }
        val sleeve = ModelEntity(MeshResource.createCylinder((0.6 * S).toFloat(), ((C3_RADIUS + 0.02) * S).toFloat()), Look.pbr(Look.CAN_SLEEVE, 0.2f, 0.4f)).apply {
            transform.setPosition(Vector3(0f, 0f, ((BOARD_T + C3_HEIGHT - 0.3) * S).toFloat()))
            transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
        }
        c3.addChild(can)
        c3.addChild(sleeve)
        c3Handle.components.set(
            CollisionComponent(
                collisionShape = listOf(ShapeResource.createBox(Vector3((9.0 * S).toFloat(), (9.0 * S).toFloat(), (C3_HEIGHT * S).toFloat()))),
                physicsMaterial = PhysicsMaterialResource(),
            ),
        )
        c3Handle.components.set(InteractableComponent())
        c3Handle.transform.setPosition(Vector3(0f, 0f, ((BOARD_T + C3_HEIGHT / 2) * S).toFloat()))
        c3.addChild(c3Handle)
        parts.addChild(c3)
    }

    fun buildLid(enclosure: Enclosure) {
        if (lidVariant == enclosure.variant.id) return
        lidSolids.forEach { (_, e) -> lid.removeChild(e) }
        ribVisual.clear()
        lidVariant = enclosure.variant.id
        val plate = Look.pbr(Look.ALUMINIUM, 0.3f, 0.6f, alpha = 0.2f)
        val section = Look.pbr(Look.ALUMINIUM, 0.85f, 0.3f, emissive = 0.15f)
        val wall = Look.pbr(Look.ALUMINIUM, 0.6f, 0.45f, alpha = 0.26f)
        val boss = Look.pbr(Look.ALUMINIUM, 0.6f, 0.45f, alpha = 0.4f)
        val cutY = frameRect.minY + frameRect.height * CUTAWAY_FRACTION
        lidSolids = enclosure.lid.map { s ->
            val e = Entity().apply { setName(s.id) }
            val height = s.zMax - s.zMin
            val shape: ShapeResource
            when (val p = s.plan) {
                is Footprint2D.Box -> {
                    e.transform.setPosition(local(p.center.x, p.center.y, (s.zMin + s.zMax) / 2))
                    val size = Vector3((p.half.x * 2 * S).toFloat(), (p.half.y * 2 * S).toFloat(), (height * S).toFloat())
                    shape = ShapeResource.createBox(size)
                    if (s.kind == SolidKind.LID_PLATE) {
                        cutawayPlate(e, p, s.zMax - s.zMin, cutY, plate, section)
                    } else if (!(s.kind == SolidKind.LID_WALL && s.id.endsWith("south"))) {
                        val material = if (s.kind == SolidKind.LID_RIB) ribMaterials.getValue(FitStatus.CLASH) else wall
                        val mesh = MeshResource.createBox(size, (if (s.kind == SolidKind.LID_RIB) Enclosure.TOOL_RADIUS * 0.3 * S else 0.0).toFloat())
                        val model = ModelEntity(mesh, material)
                        e.addChild(model)
                        if (s.kind == SolidKind.LID_RIB) ribVisual[s.id] = model to mesh
                    }
                }
                is Footprint2D.Circle -> {
                    e.transform.setPosition(local(p.center.x, p.center.y, (s.zMin + s.zMax) / 2))
                    e.transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
                    val mesh = MeshResource.createCylinder((height * S).toFloat(), (p.radius * S).toFloat())
                    shape = ShapeResource.createConvexMesh(Look.mesh(Look.cylinder((height * S).toFloat(), (p.radius * S).toFloat(), COLLISION_SEGMENTS), "${s.id} collision"))
                    e.addChild(ModelEntity(mesh, boss))
                }
            }
            e.components.set(CollisionComponent(collisionShape = listOf(shape), physicsMaterial = PhysicsMaterialResource(), collisionFilter = CollisionFilter(CollisionGroup(LID_LAYER), CollisionGroup(LID_LAYER))))
            lid.addChild(e)
            s to e
        }
    }

    private fun cutawayPlate(parent: Entity, tile: Footprint2D.Box, thickness: Double, cutY: Double, plate: Material, section: Material) {
        val minY = tile.center.y - tile.half.y
        val maxY = minOf(tile.center.y + tile.half.y, cutY)
        if (maxY <= minY) return
        fun slab(y0: Double, y1: Double, material: Material) = ModelEntity(
            MeshResource.createBox(Vector3((tile.half.x * 2 * S).toFloat(), ((y1 - y0) * S).toFloat(), (thickness * S).toFloat())),
            material,
        ).apply {
            transform.setPosition(Vector3(0f, (-((y0 + y1) / 2 - tile.center.y) * S).toFloat(), 0f))
            parent.addChild(this)
        }
        slab(minY, maxY, plate)
        if (tile.center.y + tile.half.y > cutY) slab(cutY - SECTION_MM, cutY, section)
    }

    fun apply(model: SceneModel, explodeFraction: Float, fit: FitResult?, enclosure: Enclosure, thermal: ThermalView, version: Int) {
        buildLid(enclosure)
        if (tracksKey !== model.tracks) {
            tracksKey = model.tracks
            val t = checkNotNull(geometry).initialTracks.takeIf { it.tracks === model.tracks && model.proposalTracks.isEmpty() }
                ?: BoardGeometry.tracks(frameRect, model.tracks, model.proposalTracks)
            setMesh(tracksTop, t.top, "F.Cu tracks", copperMat)
            setMesh(tracksBottom, t.bottom, "B.Cu tracks", copperMat)
            setMesh(newCopper, t.fresh, "rerouted copper", newCopperMat)
        }
        placeC3(model.pose)
        if (explode != explodeFraction || appliedVersion < 0) {
            explode = explodeFraction
            layoutLayers()
        }
        showFit(model.pose, fit, enclosure)
        showThermal(thermal)
        appliedVersion = version
    }

    private fun setMesh(entity: ModelEntity, prep: MeshPrep?, name: String, material: Material) {
        entity.enabled = prep != null
        if (prep != null) entity.components.set(ModelComponent(Look.mesh(prep, name), material))
    }

    fun placeC3(p: Pose) {
        c3.transform.setPosition(local(p.x, p.y, 0.0))
        c3.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = 0f, roll = p.rotation.toFloat()))
    }

    private fun layerZ(index: Int) = BOARD_T * index / 3 + explode * GAP_MM * index

    private fun layoutLayers() {
        COPPER_ORDER.forEachIndexed { i, name -> groups.getValue(name).transform.setPosition(Vector3(0f, 0f, (layerZ(i) * S).toFloat())) }
        sheets.forEach { (name, sheet) ->
            sheet.enabled = explode > 0.02f
            sheet.transform.setPosition(local(cx, cy, 0.0))
            sheet.setName("$name dielectric")
        }
        core.enabled = explode <= 0.02f
        parts.transform.setPosition(Vector3(0f, 0f, (explode * GAP_MM * 3 * S).toFloat()))
        lid.transform.setPosition(Vector3(0f, 0f, (lidOffsetMm() * S).toFloat()))
        layerLabels.values.forEach { it.enabled = explode > 0.1f }
    }

    fun lidOffsetMm() = explode * GAP_MM * 3.6

    private fun showFit(pose: Pose, fit: FitResult?, enclosure: Enclosure) {
        val status = when (fit?.status) {
            FitStatus.CLASH, FitStatus.TOUCHING -> FitStatus.CLASH
            FitStatus.AT_RISK -> FitStatus.AT_RISK
            else -> FitStatus.CLEAR
        }
        val underRib = fit?.governing?.kind == SolidKind.LID_RIB
        ribVisual.values.forEach { (entity, mesh) -> entity.components.set(ModelComponent(mesh, ribMaterials.getValue(if (underRib) status else FitStatus.CLEAR))) }
        val rib = enclosure.plannedRib
        val ribBox = rib.plan.bounds
        val ribBottom = rib.zMin
        val top = BOARD_T + C3_HEIGHT
        val text = when {
            fit == null -> " "
            underRib && fit.worstCaseMargin != null -> "Rib ${enclosure.variant.id} · ${signedMm(fit.worstCaseMargin!!)} worst case · ${signedMm(fit.nominalMargin!!)} nominal"
            else -> "Rib ${enclosure.variant.id} · clear in plan by ${"%.2f".format(java.util.Locale.US, fit.lateralGapToNearestRib ?: 0.0)} mm"
        }
        val rgb = when {
            !underRib -> Look.CLEAR
            status == FitStatus.CLASH -> Look.CLASH
            status == FitStatus.AT_RISK -> Look.AT_RISK
            else -> Look.CLEAR
        }
        readout.components.set(ModelComponent(readoutMesh, readoutCache.getOrPut("$text/$rgb") { Look.label(text, rgb, READOUT_PX, (READOUT_PX / READOUT_ASPECT).toInt()) }))
        readout.transform.setPosition(local(cx, frameRect.maxY + READOUT_Y_MM, BOARD_T))
        pointer.enabled = underRib
        if (underRib) {
            val y = pose.y.coerceIn(ribBox.minY, ribBox.maxY)
            val z0 = minOf(top + explode * GAP_MM * 3, ribBottom + lidOffsetMm())
            val z1 = maxOf(top + explode * GAP_MM * 3, ribBottom + lidOffsetMm())
            pointer.transform.setPosition(local(pose.x, y, (z0 + z1) / 2))
            pointer.transform.setScaleVector(Vector3((0.35 * S).toFloat(), (0.35 * S).toFloat(), (maxOf(z1 - z0, 0.05) * S).toFloat()))
            pointer.components.set(ModelComponent(pointerMesh, if (status == FitStatus.CLEAR) pointerClear else pointerClash))
        }
    }

    private var thermalShown: FloatArray? = null

    private fun showThermal(view: ThermalView) {
        thermalPlane.enabled = view.enabled && view.field != null
        legend.enabled = thermalPlane.enabled
        if (!thermalPlane.enabled || thermalShown === view.field) return
        thermalShown = view.field
        val bitmap = Overlays.thermal(view.field!!, view.inside!!, view.nx, view.ny)
        try {
            thermalPlane.components.set(ModelComponent(thermalMesh, Look.texture(bitmap)))
        } finally {
            bitmap.recycle()
        }
    }

    fun probes(enclosure: Enclosure, pose: Pose): ProbeReport {
        val scene = checkNotNull(frame.scene)
        val rib = enclosure.variant
        val ribX = rib.ribStartX + 4.0
        val hole = enclosure.mountingHoles.first()
        val window = enclosure.rfWindow!!
        val opening = enclosure.lidOpenings.first()
        val pads = editable.pads.map { it.center(Vec2(pose.x, pose.y), pose.rotation) }
        val up = Triple(0.0, 0.0, 1.0)
        val rays = listOf(
            Triple(pose.x, pose.y, BOARD_T) to up,
            Triple(pads[0].x, pads[0].y, BOARD_T) to up,
            Triple(pads[1].x, pads[1].y, BOARD_T) to up,
            Triple(ribX, rib.ribCenterY, BOARD_T) to up,
            Triple(ribX, rib.ribCenterY - rib.ribWidth / 2 + 0.05, BOARD_T) to up,
            Triple(ribX, rib.ribCenterY - rib.ribWidth / 2 - 0.05, BOARD_T) to up,
            Triple(rib.ribStartX - 0.2, rib.ribCenterY, BOARD_T) to up,
            Triple(frameRect.center.x, frameRect.center.y + 10.0, BOARD_T) to up,
            Triple(hole.x - 6.0, hole.y, BOARD_T + 4.0) to Triple(1.0, 0.0, 0.0),
            Triple(window.center.x, window.center.y, BOARD_T) to up,
            Triple(opening.center.x, opening.center.y, BOARD_T) to up,
            Triple(rib.ribStartX + 1.0, rib.ribCenterY + 5.0, BOARD_T) to Triple(0.0, -1.0 / sqrt(2.0), 1.0 / sqrt(2.0)),
        )
        val offset = lidOffsetMm()
        var agreed = 0
        var worst = 0.0
        for ((o, d) in rays) {
            val kotlin = RayCast.nearest(Ray3(o.first, o.second, o.third, d.first, d.second, d.third), enclosure.lid)?.second?.takeIf { it <= MAX_RAY_MM }
            val origin = local(o.first, o.second, o.third + offset)
            val dir = Vector3(d.first.toFloat(), (-d.second).toFloat(), d.third.toFloat())
            val hit = scene.rayCast(origin, dir, (MAX_RAY_MM * S).toFloat(), CollisionCastHitMode.NEAREST, CollisionGroup(LID_LAYER), frame).results.minByOrNull { it.distance }
            val picoMm = hit?.let { it.distance / S }
            val ok = when {
                kotlin == null && picoMm == null -> true
                kotlin != null && picoMm != null -> abs(kotlin - picoMm).also { worst = maxOf(worst, it) } <= PROBE_TOLERANCE_MM
                else -> false
            }
            if (ok) agreed++
        }
        return ProbeReport(agreed, rays.size, worst)
    }

    companion object {
        const val S = 0.008
        const val BOARD_T = 1.6
        const val GAP_MM = 6.5
        const val TILT_DEGREES = -50f
        const val Z_MASK = 0.04
        const val Z_PADS = 0.07
        const val Z_NEW = 0.16
        const val Z_SILK = 0.09
        const val Z_HOLES = 0.1
        const val Z_THERMAL = 0.14
        const val C3_RADIUS = 3.15
        const val C3_HEIGHT = 5.8
        const val UNKNOWN_HEIGHT_MM = 3.0
        const val SILK_PX_PER_MM = 24f
        const val MAX_RAY_MM = 40.0
        const val CUTAWAY_FRACTION = 0.42
        const val COLLISION_SEGMENTS = 120
        const val READOUT_W_MM = 52.0
        const val READOUT_ASPECT = 6.5
        const val READOUT_PX = 1040
        const val READOUT_Y_MM = 6.0
        const val LEGEND_Y_MM = 15.5
        const val SECTION_MM = 0.6
        const val PROBE_TOLERANCE_MM = 0.02
        const val LID_LAYER = 0x80u
        val COPPER_ORDER = listOf("B.Cu", "In2.Cu", "In1.Cu", "F.Cu")

        fun signedMm(v: Double) = (if (v < 0) "−" else "+") + "%.2f mm".format(java.util.Locale.US, abs(v))
    }
}
