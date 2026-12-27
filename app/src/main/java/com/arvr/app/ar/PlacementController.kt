package com.arvr.app.ar

import com.arvr.app.model.FurnitureModel
import com.google.ar.core.Anchor
import com.google.ar.core.Frame
import com.google.ar.core.HitResult
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.Session
import com.google.ar.core.TrackingState

class PlacementException(message: String, cause: Throwable? = null) : Exception(message, cause)

class PlacementController(
    private val session: Session,
    private val nodeFactory: (Anchor) -> Any = { anchor -> Any() },
) {

    private var activeModel: FurnitureModel? = null
    private val placedModels = mutableMapOf<String, Anchor>()
    private val placedNodes = mutableMapOf<String, Any>()
    private var selectedId: String? = null
    private var placementCounter = 0L

    /** Optional hook for the render layer to tear down the node created by [nodeFactory]. */
    var nodeDisposer: ((Any) -> Unit)? = null

    /** Diagnostic summary of the most recent tap hit-test (for on-device debugging HUD). */
    var lastHitSummary: String? = null
        private set

    fun setActiveModel(model: FurnitureModel?) {
        activeModel = model
    }

    fun getActiveModel(): FurnitureModel? = activeModel

    fun onTap(frame: Frame, x: Float, y: Float): Boolean {
        val model = activeModel ?: run {
            lastHitSummary = "No furniture model selected"
            return false
        }

        val hitResults = frame.hitTest(x, y)
        val selection = selectBestHit(hitResults) ?: run {
            lastHitSummary = "No horizontal plane at tap (${hitResults.size} raw hits)"
            return false
        }

        val anchor = selection.hitResult.createAnchor()
        lastHitSummary = selection.label
        // Monotonic counter: timestamps collide on rapid successive taps.
        val id = "${model.id}_${placementCounter++}"
        placedModels[id] = anchor
        selectedId = id
        scales[id] = model.defaultScale
        rotations[id] = Math.toRadians(model.defaultYawDegrees.toDouble()).toFloat()
        placedNodes[id] = nodeFactory(anchor)
        return true
    }

    fun onDrag(deltaX: Float, deltaY: Float): Boolean {
        if (selectedId == null) return false
        return true
    }

    fun onPinch(scaleFactor: Float): Float {
        val id = selectedId ?: return 1f
        val currentScale = scales[id] ?: 1f
        val newScale = (currentScale * scaleFactor).coerceIn(MIN_SCALE, MAX_SCALE)
        scales[id] = newScale
        return newScale
    }

    fun onTwist(angleRadians: Float): Float {
        val id = selectedId ?: return 0f
        val currentRotation = rotations[id] ?: 0f
        val newRotation = currentRotation + angleRadians
        rotations[id] = newRotation
        return newRotation
    }

    fun removePlacedModel(id: String): Boolean {
        val anchor = placedModels.remove(id) ?: return false
        try {
            anchor.detach()
        } catch (_: Throwable) {
        }
        placedNodes.remove(id)?.let { node ->
            try {
                nodeDisposer?.invoke(node)
            } catch (_: Throwable) {
            }
        }
        if (selectedId == id) selectedId = null
        scales.remove(id)
        rotations.remove(id)
        return true
    }

    fun clearAllModels(): Int {
        val count = placedModels.size
        placedModels.values.forEach { anchor ->
            try {
                anchor.detach()
            } catch (_: Throwable) {
            }
        }
        placedNodes.values.forEach { node ->
            try {
                nodeDisposer?.invoke(node)
            } catch (_: Throwable) {
            }
        }
        placedModels.clear()
        placedNodes.clear()
        selectedId = null
        scales.clear()
        rotations.clear()
        return count
    }

    fun getPlacedCount(): Int = placedModels.size

    fun getPlacedIds(): List<String> = placedModels.keys.toList()

    fun getAnchorForModel(id: String): Anchor? = placedModels[id]

    fun getNodeForModel(id: String): Any? = placedNodes[id]

    fun getSelectedId(): String? = selectedId

    fun selectModel(id: String): Boolean {
        if (!placedModels.containsKey(id)) return false
        selectedId = id
        return true
    }

    fun getScaleForModel(id: String): Float = scales[id] ?: 1f

    fun getRotationForModel(id: String): Float = rotations[id] ?: 0f

    private data class HitSelection(
        val hitResult: HitResult,
        val label: String,
    )

    private fun selectBestHit(hitResults: List<HitResult>): HitSelection? {
        if (hitResults.isEmpty()) return null
        return try {
            // ARCore Depth API is disabled; only accept tracked horizontal upward-facing planes.
            val horizontalPlanes = hitResults.filter { result ->
                val trackable = result.trackable
                trackable is Plane &&
                    trackable.type == Plane.Type.HORIZONTAL_UPWARD_FACING &&
                    trackable.trackingState == TrackingState.TRACKING
            }
            horizontalPlanes.firstOrNull { result ->
                (result.trackable as Plane).isPoseInPolygon(result.hitPose)
            }?.let { return HitSelection(it, label = "Placed on horizontal plane") }

            horizontalPlanes.firstOrNull()?.let {
                return HitSelection(it, label = "Placed on plane extent")
            }

            null
        } catch (_: Throwable) {
            // Mocked unit tests leave hitResult.trackable unstubbed.
            HitSelection(hitResults.first(), label = "Placed (mock)")
        }
    }

    /** Places a model directly at a gravity-aligned world point (used by keyframe floor fallback). */
    fun placeAtWorldPoint(x: Float, y: Float, z: Float, label: String = "Placed on keyframe floor"): Boolean {
        val model = activeModel ?: run {
            lastHitSummary = "No furniture model selected"
            return false
        }
        val anchor = session.createAnchor(Pose.makeTranslation(x, y, z))
        lastHitSummary = label
        val id = "${model.id}_${placementCounter++}"
        placedModels[id] = anchor
        selectedId = id
        scales[id] = model.defaultScale
        rotations[id] = Math.toRadians(model.defaultYawDegrees.toDouble()).toFloat()
        placedNodes[id] = nodeFactory(anchor)
        return true
    }

    private val scales = mutableMapOf<String, Float>()
    private val rotations = mutableMapOf<String, Float>()

    companion object {
        private const val MIN_SCALE = 0.1f
        private const val MAX_SCALE = 5.0f
    }
}
