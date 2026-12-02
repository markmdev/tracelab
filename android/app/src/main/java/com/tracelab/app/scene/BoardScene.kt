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
import com.tracelab.engine.mech.BodyProxy
import com.tracelab.engine.mech.Enclosure
import com.tracelab.engine.mech.FitResult
import com.tracelab.engine.mech.FitStatus
import com.tracelab.engine.mech.Footprint2D
import com.tracelab.engine.mech.PackageProxies
import com.tracelab.engine.mech.Ray3
import com.tracelab.engine.mech.RayCast
import com.tracelab.engine.mech.Solid
import com.tracelab.engine.mech.SolidKind
import com.tracelab.engine.scenario.BoardScenario
import com.tracelab.engine.scenario.Pose
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class BoardScene(private val board: Board, scenario: BoardScenario, val s: Double, val root: Entity) {
    private val startPose = scenario.startPose
    private val frameRect: Rect = board.outlineBounds
    private val cx = frameRect.center.x
    private val cy = frameRect.center.y
    private val t = board.thickness
    private val editable = board.footprint(scenario.editable)
    private val editableBody: BodyProxy = scenario.bodies().first { it.ref == scenario.editable }
    val partHeightMm = editableBody.height?.nominal ?: UNKNOWN_HEIGHT_MM
    private val gapMm = EXPLODE_GAP_M / s
    private val order = board.copperLayers.reversed()

    private val groups = order.associateWith { name -> Entity().apply { setName(name) } }
    private val parts = Entity().apply { setName("parts") }
    private val lid = Entity().apply { setName("lid-cutaway") }
    val part = Entity().apply { setName("${scenario.editable} part") }
    val grab = Entity().apply { setName("${scenario.editable} grab") }
    private val ghost = Entity().apply { setName("${scenario.editable} original pose") }
    private val core = ModelEntity(
        MeshResource.createBox(Vector3((frameRect.width * s).toFloat(), (frameRect.height * s).toFloat(), (t * s).toFloat()), (1.0 * s).toFloat()),
        Look.pbr(Look.FR4, 0f, 0.8f),
    ).apply {
        setName("fr4-core")
        transform.setPosition(local(cx, cy, t / 2))
    }
    private val sheets = order.drop(1).dropLast(1).associateWith {
        ModelEntity(MeshResource.createBox(Vector3((frameRect.width * s).toFloat(), (frameRect.height * s).toFloat(), 0.0004f), (1.0 * s).toFloat()), Look.pbr(Look.FR4, 0f, 0.9f, alpha = 0.16f))
    }
    private val copperMat = Look.pbr(Look.COPPER, 0.85f, 0.38f, emissive = 0.12f)
    private val newCopperMat = Look.unlit(Look.NEW_COPPER)
    private val placeholder = MeshResource.createBox(Vector3(0.001f, 0.001f, 0.001f), 0f)
    private val trackEntities = order.associateWith { ModelEntity(placeholder, copperMat).apply { enabled = false } }
    private val freshEntities = order.associateWith { ModelEntity(placeholder, newCopperMat).apply { enabled = false } }
    private val designMeshes = IdentityHashMap<MeshPrep, MeshResource>()
    private val goldMat = Look.pbr(Look.GOLD, 1f, 0.26f, emissive = 0.08f)
    private val holeMat = Look.unlit(Look.HOLE)
    private val pointerMesh = MeshResource.createBox(Vector3(1f, 1f, 1f))
    private val pointerClash = Look.unlit(Look.CLASH)
    private val pointerClear = Look.unlit(Look.CLEAR)
    private val pointer = ModelEntity(pointerMesh, pointerClash)
    private val ribVisual = HashMap<String, Pair<ModelEntity, MeshResource>>()
    private val ribMaterials = mapOf(
        FitStatus.CLASH to Look.unlit(Look.CLASH, alpha = 0.9f),
        FitStatus.AT_RISK to Look.unlit(Look.AT_RISK, alpha = 0.9f),
        FitStatus.CLEAR to Look.unlit(Look.CLEAR, alpha = 0.9f),
    )
    private var ribShown: FitStatus? = null
    private val thermalMesh = MeshResource.createPlane((frameRect.width * s).toFloat(), (frameRect.height * s).toFloat())
    private val thermalPlane = ModelEntity(thermalMesh, Look.unlit(0x000000, 0f))
    private val bodyMeshes = HashMap<String, MeshResource>()
    private var lidSolids: List<Pair<Solid, Entity>> = emptyList()
    private var lidVariant = ""
    private var appliedVersion = -1
    private var tracksKey: List<Track>? = null
    var explode = 0f
        private set
    private var geometry: BoardGeometry? = null
    val attached get() = geometry != null

    init {
        root.addChild(core)
        groups.values.forEach { root.addChild(it) }
        root.addChild(parts)
        root.addChild(lid)
        sheets.forEach { (name, sheet) ->
            groups.getValue(name).addChild(sheet)
            sheet.setName("$name dielectric")
        }
        order.forEach { name ->
            groups.getValue(name).addChild(trackEntities.getValue(name))
            groups.getValue(name).addChild(freshEntities.getValue(name))
        }
        buildParts()
        buildPart()
        groups.getValue(order.last()).addChild(thermalPlane)
        thermalPlane.transform.setPosition(local(cx, cy, Z_THERMAL))
        thermalPlane.enabled = false
        root.addChild(pointer)
        layoutLayers()
    }

    fun local(x: Double, y: Double, zMm: Double = 0.0) = Vector3(((x - cx) * s).toFloat(), (-(y - cy) * s).toFloat(), (zMm * s).toFloat())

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
        geometry.partPads?.let { part.addChild(ModelEntity(Look.mesh(it, "${editable.ref} pads"), goldMat)) }
        val silkFrame = geometry.partSilkFrame
        part.addChild(ModelEntity(MeshResource.createPlane((silkFrame.width * s).toFloat(), (silkFrame.height * s).toFloat()), Look.texture(geometry.partSilk)).apply {
            transform.setPosition(Vector3((silkFrame.center.x * s).toFloat(), (-silkFrame.center.y * s).toFloat(), ((t + Z_SILK) * s).toFloat()))
        })
        geometry.recycleBitmaps()
        this.geometry = geometry
        layoutLayers()
    }

    private fun buildStaticCopper(geometry: BoardGeometry) {
        val maskMesh = MeshResource.createBox(Vector3((frameRect.width * s).toFloat(), (frameRect.height * s).toFloat(), (0.03 * s).toFloat()), (1.0 * s).toFloat())
        val maskMat = Look.pbr(Look.MASK, 0.05f, 0.32f, alpha = 0.84f, emissive = 0.35f)
        for (layer in geometry.layers) {
            val group = groups.getValue(layer.name)
            addMesh(group, layer.copper, "${layer.name} copper", copperMat)
            addMesh(group, layer.pads, "${layer.name} pads", goldMat)
            addMesh(group, layer.holes, "${layer.name} holes", holeMat)
            if (layer.name == order.first() || layer.name == order.last()) {
                val sign = if (layer.name == order.first()) -1.0 else 1.0
                ModelEntity(maskMesh, maskMat).apply {
                    setName("${layer.name} solder mask")
                    transform.setPosition(local(cx, cy, sign * Z_MASK))
                    group.addChild(this)
                }
            }
        }
    }

    private fun buildSilk(geometry: BoardGeometry) {
        ModelEntity(MeshResource.createPlane((frameRect.width * s).toFloat(), (frameRect.height * s).toFloat()), Look.texture(geometry.silk)).apply {
            setName("F.SilkS")
            transform.setPosition(local(cx, cy, Z_SILK))
            groups.getValue(order.last()).addChild(this)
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
                fp.lib.contains("ESP32") || fp.lib.contains("ESP-12") -> mat(Look.SHIELD, 0.8f, 0.5f)
                fp.lib.contains("C_Elec") || fp.lib.contains("CP_") -> mat(Look.CAN, 0.85f, 0.4f)
                fp.lib.contains("WS2812") || fp.lib.contains("PLCC4") -> mat(0xF4F4F0, 0f, 0.4f)
                else -> mat(Look.EPOXY, 0.1f, 0.55f)
            }
            body(proxy.plan, h, material).also {
                it.setName("${fp.ref} body")
                parts.addChild(it)
            }
        }
    }

    private fun body(plan: Footprint2D, h: Double, material: Material): Entity = when (plan) {
        is Footprint2D.Box -> ModelEntity(bodyMeshes.getOrPut("box ${plan.half.x} ${plan.half.y} $h") { MeshResource.createBox(Vector3((plan.half.x * 2 * s).toFloat(), (plan.half.y * 2 * s).toFloat(), (h * s).toFloat()), (minOf(0.15, plan.half.x * 0.3, plan.half.y * 0.3) * s).toFloat()) }, material).apply {
            transform.setPosition(local(plan.center.x, plan.center.y, t + h / 2))
            transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = 0f, roll = plan.angleDeg.toFloat()))
        }
        is Footprint2D.Circle -> ModelEntity(bodyMeshes.getOrPut("cylinder ${plan.radius} $h") { MeshResource.createCylinder((h * s).toFloat(), (plan.radius * s).toFloat()) }, material).apply {
            transform.setPosition(local(plan.center.x, plan.center.y, t + h / 2))
            transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
        }
    }

    private fun buildPart() {
        val origin = PackageProxies.proxy(editable, Vec2(0.0, 0.0), 0.0, editableBody.height)
        val plan = origin?.plan
        val h = partHeightMm
        val extent: Rect
        when (plan) {
            is Footprint2D.Circle -> {
                extent = Rect(plan.center.x - plan.radius, plan.center.y - plan.radius, plan.center.x + plan.radius, plan.center.y + plan.radius)
                val centre = Vector3((plan.center.x * s).toFloat(), (-plan.center.y * s).toFloat(), 0f)
                part.addChild(ModelEntity(MeshResource.createCylinder((h * s).toFloat(), (plan.radius * s).toFloat()), Look.pbr(Look.CAN, 0.95f, 0.22f)).apply {
                    setName("${editable.ref} can")
                    transform.setPosition(Vector3(centre.x, centre.y, ((t + h / 2) * s).toFloat()))
                    transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
                })
                part.addChild(ModelEntity(MeshResource.createCylinder((SLEEVE_MM * s).toFloat(), ((plan.radius + 0.02) * s).toFloat()), Look.pbr(Look.CAN_SLEEVE, 0.2f, 0.4f)).apply {
                    transform.setPosition(Vector3(centre.x, centre.y, ((t + h - SLEEVE_MM / 2) * s).toFloat()))
                    transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
                })
            }
            is Footprint2D.Box -> {
                extent = plan.bounds
                part.addChild(ModelEntity(MeshResource.createBox(Vector3((plan.half.x * 2 * s).toFloat(), (plan.half.y * 2 * s).toFloat(), (h * s).toFloat()), (minOf(0.1, plan.half.y * 0.2) * s).toFloat()), Look.pbr(Look.EPOXY, 0.2f, 0.45f)).apply {
                    setName("${editable.ref} body")
                    transform.setPosition(Vector3((plan.center.x * s).toFloat(), (-plan.center.y * s).toFloat(), ((t + h / 2) * s).toFloat()))
                    transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = 0f, roll = plan.angleDeg.toFloat()))
                })
            }
            null -> extent = Rect.of(editable.pads.map { it.local })
        }
        buildGhost(plan, extent, h)
        val grabMm = maxOf(extent.width, extent.height, MIN_GRAB_MM) + GRAB_MARGIN_MM
        grab.components.set(
            CollisionComponent(
                collisionShape = listOf(ShapeResource.createBox(Vector3((grabMm * s).toFloat(), (grabMm * s).toFloat(), (maxOf(h, MIN_GRAB_MM) * s).toFloat()))),
                physicsMaterial = PhysicsMaterialResource(),
            ),
        )
        grab.components.set(InteractableComponent())
        grab.transform.setPosition(Vector3(0f, 0f, ((t + h / 2) * s).toFloat()))
        part.addChild(grab)
        parts.addChild(part)
    }

    private fun buildGhost(plan: Footprint2D?, extent: Rect, h: Double) {
        val body = Look.unlit(Look.CLASH, alpha = GHOST_BODY_ALPHA)
        val line = Look.unlit(Look.CLASH, alpha = GHOST_LINE_ALPHA)
        val z = t + Z_GHOST
        when (plan) {
            is Footprint2D.Circle -> {
                val centre = Vector3((plan.center.x * s).toFloat(), (-plan.center.y * s).toFloat(), 0f)
                ghost.addChild(ModelEntity(MeshResource.createCylinder((h * s).toFloat(), (plan.radius * s).toFloat()), body).apply {
                    transform.setPosition(Vector3(centre.x, centre.y, ((t + h / 2) * s).toFloat()))
                    transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
                })
                ghost.addChild(ModelEntity(MeshResource.createCylinder((GHOST_LINE_MM * s).toFloat(), ((plan.radius + GHOST_LINE_MM) * s).toFloat()), Look.unlit(Look.CLASH, alpha = GHOST_DISC_ALPHA)).apply {
                    transform.setPosition(Vector3(centre.x, centre.y, (z * s).toFloat()))
                    transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
                })
            }
            else -> {
                ghost.addChild(ModelEntity(MeshResource.createBox(Vector3((extent.width * s).toFloat(), (extent.height * s).toFloat(), (h * s).toFloat())), body).apply {
                    transform.setPosition(Vector3((extent.center.x * s).toFloat(), (-extent.center.y * s).toFloat(), ((t + h / 2) * s).toFloat()))
                })
                val w = GHOST_LINE_MM
                val bars = listOf(
                    Rect(extent.minX - w, extent.minY - w, extent.maxX + w, extent.minY),
                    Rect(extent.minX - w, extent.maxY, extent.maxX + w, extent.maxY + w),
                    Rect(extent.minX - w, extent.minY, extent.minX, extent.maxY),
                    Rect(extent.maxX, extent.minY, extent.maxX + w, extent.maxY),
                )
                for (r in bars) {
                    ghost.addChild(ModelEntity(MeshResource.createBox(Vector3((r.width * s).toFloat(), (r.height * s).toFloat(), (w * s).toFloat())), line).apply {
                        transform.setPosition(Vector3((r.center.x * s).toFloat(), (-r.center.y * s).toFloat(), (z * s).toFloat()))
                    })
                }
            }
        }
        ghost.transform.setPosition(local(startPose.x, startPose.y, 0.0))
        ghost.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = 0f, roll = startPose.rotation.toFloat()))
        ghost.enabled = false
        parts.addChild(ghost)
    }

    fun buildLid(enclosure: Enclosure) {
        if (lidVariant == enclosure.variant.id) return
        lidSolids.forEach { (_, e) -> lid.removeChild(e) }
        ribVisual.clear()
        ribShown = null
        lidVariant = enclosure.variant.id
        val plate = Look.pbr(Look.ALUMINIUM, 0.3f, 0.6f, alpha = 0.2f)
        val section = Look.pbr(Look.ALUMINIUM, 0.85f, 0.3f, emissive = 0.15f)
        val wall = Look.pbr(Look.ALUMINIUM, 0.6f, 0.45f, alpha = 0.26f)
        val boss = Look.pbr(Look.ALUMINIUM, 0.6f, 0.45f, alpha = 0.4f)
        val cutY = frameRect.minY + frameRect.height * CUTAWAY_FRACTION
        lidSolids = enclosure.lid.map { solid ->
            val e = Entity().apply { setName(solid.id) }
            val height = solid.zMax - solid.zMin
            val shape: ShapeResource
            when (val p = solid.plan) {
                is Footprint2D.Box -> {
                    e.transform.setPosition(local(p.center.x, p.center.y, (solid.zMin + solid.zMax) / 2))
                    val size = Vector3((p.half.x * 2 * s).toFloat(), (p.half.y * 2 * s).toFloat(), (height * s).toFloat())
                    shape = ShapeResource.createBox(size)
                    if (solid.kind == SolidKind.LID_PLATE) {
                        cutawayPlate(e, p, height, cutY, plate, section)
                    } else if (!(solid.kind == SolidKind.LID_WALL && solid.id.endsWith("south"))) {
                        val material = if (solid.kind == SolidKind.LID_RIB) ribMaterials.getValue(FitStatus.CLASH) else wall
                        val radius = if (solid.kind == SolidKind.LID_RIB) minOf(Enclosure.TOOL_RADIUS * 0.3, p.half.x * 0.5, p.half.y * 0.5) * s else 0.0
                        val mesh = MeshResource.createBox(size, radius.toFloat())
                        val model = ModelEntity(mesh, material)
                        e.addChild(model)
                        if (solid.kind == SolidKind.LID_RIB) ribVisual[solid.id] = model to mesh
                    }
                }
                is Footprint2D.Circle -> {
                    e.transform.setPosition(local(p.center.x, p.center.y, (solid.zMin + solid.zMax) / 2))
                    e.transform.setEulerAngles(EulerAngles(pitch = 90f, yaw = 0f, roll = 0f))
                    val mesh = MeshResource.createCylinder((height * s).toFloat(), (p.radius * s).toFloat())
                    shape = ShapeResource.createConvexMesh(Look.mesh(Look.cylinder((height * s).toFloat(), (p.radius * s).toFloat(), COLLISION_SEGMENTS), "${solid.id} collision"))
                    e.addChild(ModelEntity(mesh, boss))
                }
            }
            e.components.set(CollisionComponent(collisionShape = listOf(shape), physicsMaterial = PhysicsMaterialResource(), collisionFilter = CollisionFilter(CollisionGroup(LID_LAYER), CollisionGroup(LID_LAYER))))
            lid.addChild(e)
            solid to e
        }
    }

    private fun cutawayPlate(parent: Entity, tile: Footprint2D.Box, thickness: Double, cutY: Double, plate: Material, section: Material) {
        val minY = tile.center.y - tile.half.y
        val maxY = minOf(tile.center.y + tile.half.y, cutY)
        if (maxY <= minY) return
        fun slab(y0: Double, y1: Double, material: Material) = ModelEntity(
            MeshResource.createBox(Vector3((tile.half.x * 2 * s).toFloat(), ((y1 - y0) * s).toFloat(), (thickness * s).toFloat())),
            material,
        ).apply {
            transform.setPosition(Vector3(0f, (-((y0 + y1) / 2 - tile.center.y) * s).toFloat(), 0f))
            parent.addChild(this)
        }
        slab(minY, maxY, plate)
        if (tile.center.y + tile.half.y > cutY) slab(cutY - SECTION_MM, cutY, section)
    }

    fun apply(model: SceneModel, explodeFraction: Float, fit: FitResult?, enclosure: Enclosure, thermal: ThermalView, version: Int) {
        buildLid(enclosure)
        if (tracksKey !== model.tracks) {
            tracksKey = model.tracks
            val g = checkNotNull(geometry)
            val tracks = model.trackGeometry ?: g.initialTracks
            val initial = tracks === g.initialTracks
            for (layer in order) {
                setMesh(trackEntities.getValue(layer), tracks.copper[layer], "$layer tracks", copperMat, initial || tracks.copper[layer] === g.initialTracks.copper[layer])
                setMesh(freshEntities.getValue(layer), tracks.fresh[layer], "$layer rerouted copper", newCopperMat, false)
            }
        }
        placePart(model.pose)
        if (explode != explodeFraction || appliedVersion < 0) {
            explode = explodeFraction
            layoutLayers()
        }
        showFit(model.pose, fit, enclosure)
        showThermal(thermal)
        appliedVersion = version
    }

    private fun setMesh(entity: ModelEntity, prep: MeshPrep?, name: String, material: Material, designCopper: Boolean) {
        entity.enabled = prep != null
        if (prep == null) return
        val mesh = if (designCopper) designMeshes.getOrPut(prep) { Look.mesh(prep, name) } else Look.mesh(prep, name)
        entity.components.set(ModelComponent(mesh, material))
    }

    val cachedMeshes get() = designMeshes.size

    fun placePart(p: Pose) {
        ghost.enabled = p != startPose
        part.transform.setPosition(local(p.x, p.y, 0.0))
        part.transform.setEulerAngles(EulerAngles(pitch = 0f, yaw = 0f, roll = p.rotation.toFloat()))
    }

    private fun layerZ(index: Int) = t * index / (order.size - 1) + explode * gapMm * index

    fun partsLiftMm() = explode * gapMm * (order.size - 1)

    private fun layoutLayers() {
        order.forEachIndexed { i, name -> groups.getValue(name).transform.setPosition(Vector3(0f, 0f, (layerZ(i) * s).toFloat())) }
        sheets.forEach { (_, sheet) ->
            sheet.enabled = explode > 0.02f
            sheet.transform.setPosition(local(cx, cy, 0.0))
        }
        core.enabled = explode <= 0.02f
        parts.transform.setPosition(Vector3(0f, 0f, (partsLiftMm() * s).toFloat()))
        lid.transform.setPosition(Vector3(0f, 0f, (lidOffsetMm() * s).toFloat()))
    }

    fun lidOffsetMm() = explode * gapMm * (order.size - 1) * LID_LIFT

    fun layerNames() = order

    fun layerEdge(index: Int): Vector3 = Vector3(((frameRect.maxX - cx) * s).toFloat(), 0f, (layerZ(index) * s).toFloat())

    fun partTop(p: Pose): Vector3 = local(p.x, p.y, t + partHeightMm + partsLiftMm())

    fun showFit(pose: Pose, fit: FitResult?, enclosure: Enclosure) {
        val status = when (fit?.status) {
            FitStatus.CLASH, FitStatus.TOUCHING -> FitStatus.CLASH
            FitStatus.AT_RISK -> FitStatus.AT_RISK
            else -> FitStatus.CLEAR
        }
        val underRib = fit?.governing?.kind == SolidKind.LID_RIB
        val shown = if (underRib) status else FitStatus.CLEAR
        if (ribShown != shown) {
            ribShown = shown
            ribVisual.values.forEach { (entity, mesh) -> entity.components.set(ModelComponent(mesh, ribMaterials.getValue(shown))) }
        }
        pointer.enabled = underRib
        if (!underRib) return
        val rib = enclosure.plannedRib
        val ribBox = rib.plan.bounds
        val top = t + partHeightMm + partsLiftMm()
        val bottom = rib.zMin + lidOffsetMm()
        val x = pose.x.coerceIn(ribBox.minX, ribBox.maxX)
        val y = pose.y.coerceIn(ribBox.minY, ribBox.maxY)
        val z0 = minOf(top, bottom)
        val z1 = maxOf(top, bottom)
        val w = minOf(POINTER_MM, ribBox.width, ribBox.height)
        pointer.transform.setPosition(local(x, y, (z0 + z1) / 2))
        pointer.transform.setScaleVector(Vector3((w * s).toFloat(), (w * s).toFloat(), (maxOf(z1 - z0, 0.05) * s).toFloat()))
        pointer.components.set(ModelComponent(pointerMesh, if (status == FitStatus.CLEAR) pointerClear else pointerClash))
    }

    private var thermalShown: FloatArray? = null

    private fun showThermal(view: ThermalView) {
        thermalPlane.enabled = view.enabled && view.field != null
        if (!thermalPlane.enabled || thermalShown === view.field) return
        thermalShown = view.field
        val bitmap = Overlays.thermal(view.field!!, view.inside!!, view.nx, view.ny, view.minC, view.maxC)
        try {
            thermalPlane.components.set(ModelComponent(thermalMesh, Look.texture(bitmap)))
        } finally {
            bitmap.recycle()
        }
    }

    fun probes(enclosure: Enclosure, pose: Pose, internalHeight: Double): ProbeReport {
        val scene = checkNotNull(root.scene)
        val rib = enclosure.variant
        val ribBox = enclosure.plannedRib.plan.bounds
        val ribX = ribBox.center.x
        val hole = enclosure.mountingHoles.first()
        val openings = enclosure.lidOpenings
        val pads = editable.pads.map { it.center(Vec2(pose.x, pose.y), pose.rotation) }
        val up = Triple(0.0, 0.0, 1.0)
        val sideZ = t + minOf(SIDE_PROBE_MM, internalHeight / 2)
        val extra = enclosure.rfWindow?.center ?: openings.getOrNull(1)?.center ?: Vec2(cx - frameRect.width / 4, cy)
        val rays = listOf(
            Triple(pose.x, pose.y, t) to up,
            Triple(pads[0].x, pads[0].y, t) to up,
            Triple(pads[1].x, pads[1].y, t) to up,
            Triple(ribX, rib.ribCenterY, t) to up,
            Triple(ribX, rib.ribCenterY - rib.ribWidth / 2 + 0.05, t) to up,
            Triple(ribX, rib.ribCenterY - rib.ribWidth / 2 - 0.05, t) to up,
            Triple(rib.ribStartX - 0.2, rib.ribCenterY, t) to up,
            Triple(cx, cy + frameRect.height / 5, t) to up,
            Triple(hole.x - 6.0, hole.y, sideZ) to Triple(1.0, 0.0, 0.0),
            Triple(extra.x, extra.y, t) to up,
            Triple(openings.first().center.x, openings.first().center.y, t) to up,
            Triple(rib.ribStartX + 1.0, rib.ribCenterY + 5.0, t) to Triple(0.0, -1.0 / sqrt(2.0), 1.0 / sqrt(2.0)),
        )
        val offset = lidOffsetMm()
        var agreed = 0
        var worst = 0.0
        for ((o, d) in rays) {
            val kotlin = RayCast.nearest(Ray3(o.first, o.second, o.third, d.first, d.second, d.third), enclosure.lid)?.second?.takeIf { it <= MAX_RAY_MM }
            val origin = local(o.first, o.second, o.third + offset)
            val end = local(o.first + d.first * MAX_RAY_MM, o.second + d.second * MAX_RAY_MM, o.third + offset + d.third * MAX_RAY_MM)
            // WHY: PICO rayCast reads origin and direction in relativeTo space but reports distance in world units.
            val worldPerMm = (root.convertPositionTo(end, null) - root.convertPositionTo(origin, null)).length() / MAX_RAY_MM
            val dir = Vector3(d.first.toFloat(), (-d.second).toFloat(), d.third.toFloat())
            val hit = scene.rayCast(origin, dir, (MAX_RAY_MM * worldPerMm).toFloat(), CollisionCastHitMode.NEAREST, CollisionGroup(LID_LAYER), root).results.minByOrNull { it.distance }
            val picoMm = hit?.let { it.distance / worldPerMm }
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
        const val TARGET_SPAN_M = 0.54
        const val EXPLODE_GAP_M = 0.052
        const val LID_LIFT = 1.2
        const val TILT_DEGREES = -50f
        const val Z_MASK = 0.04
        const val Z_PADS = 0.07
        const val Z_NEW = 0.16
        const val Z_SILK = 0.09
        const val Z_HOLES = 0.1
        const val Z_THERMAL = 0.14
        const val SLEEVE_MM = 0.6
        const val Z_GHOST = 0.12
        const val GHOST_LINE_MM = 0.18
        const val GHOST_BODY_ALPHA = 0.16f
        const val GHOST_LINE_ALPHA = 0.9f
        const val GHOST_DISC_ALPHA = 0.45f
        const val UNKNOWN_HEIGHT_MM = 3.0
        const val MIN_GRAB_MM = 6.0
        const val GRAB_MARGIN_MM = 2.0
        const val POINTER_MM = 0.35
        const val SIDE_PROBE_MM = 4.0
        const val SILK_PX_PER_MM = 24f
        const val MAX_RAY_MM = 40.0
        const val CUTAWAY_FRACTION = 0.42
        const val COLLISION_SEGMENTS = 120
        const val SECTION_MM = 0.6
        const val PROBE_TOLERANCE_MM = 0.02
        const val LID_LAYER = 0x80u

        fun scaleFor(outline: Rect) = TARGET_SPAN_M / maxOf(outline.width, outline.height)
    }
}
