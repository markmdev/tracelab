package com.tracelab.app.scene

import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.ecs.EntityQueryCondition
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System

class FrameDriverComponent(val onFrame: (deltaSeconds: Float) -> Unit) : Component() {
    override fun clone(): Component = FrameDriverComponent(onFrame)
}

class FrameDriverSystem : System() {
    override fun update(context: SceneUpdateContext) {
        context.scene
            .queryEntity(EntityQueryCondition.hasComponent(FrameDriverComponent::class.java))
            .forEach { it.components[FrameDriverComponent::class.java]?.onFrame?.invoke(context.deltaTime) }
    }
}
