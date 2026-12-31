package com.arvr.app.ar

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.opengl.Matrix
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arvr.app.model.FurnitureModel
import com.arvr.app.model.ModelRepository
import com.arvr.app.ui.DepthModelReadiness
import com.arvr.app.ui.RoomScanButton
import com.google.ar.core.Anchor
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import io.github.sceneview.ar.ARSceneView
import io.github.sceneview.ar.scene.PlaneRenderer
import io.github.sceneview.math.Position
import io.github.sceneview.math.Rotation
import io.github.sceneview.math.Scale
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberModelInstance
import io.github.sceneview.rememberModelLoader
import io.github.sceneview.rememberScene
import io.github.sceneview.ar.rememberARCameraStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.nio.ByteBuffer
import java.util.concurrent.Executors

/**
 * One placed furniture item. [PlacementController] (test-pinned, imperative) remains
 * the state-of-record; instances of this class are the Compose-observable render
 * handles it hands back through its nodeFactory.
 */
class PlacedItem(
    val model: FurnitureModel,
    anchor: Anchor,
    val id: String = java.util.UUID.randomUUID().toString(),
) {
    /** Fixed ARCore anchor on the horizontal plane; never destroyed/recreated during drag. */
    var anchor: Anchor by mutableStateOf(anchor)

    /** Anchor-local horizontal offset in meters, updated smoothly during ray-plane drag. */
    var localX: Float by mutableStateOf(0f)
    var localZ: Float by mutableStateOf(0f)

    /** Locked horizontal plane elevation in world Y (meters) at placement time. */
    val planeY: Float = runCatching { anchor.pose.ty() }.getOrDefault(0f)

    /** Absolute rendered size in meters (starts at the model's default). */
    var scale: Float by mutableStateOf(model.defaultScale)

    /** Yaw in degrees (starts at the model's default; pitch/roll stay gravity-locked). */
    var yawDegrees: Float by mutableStateOf(model.defaultYawDegrees)

    val footprintRadius: Float get() = (0.35f * scale).coerceAtLeast(0.2f)

    fun worldCenter(): Vec3 {
        val pose = runCatching { anchor.pose }.getOrNull() ?: return Vec3(localX, planeY, localZ)
        val local = floatArrayOf(localX, 0.4f * scale, localZ)
        val world = pose.transformPoint(local)
        return Vec3(world[0], world[1], world[2])
    }
}

/**
 * Owns everything that lives for the duration of one AR experience: ARCore session
 * hooks, placement state, and the depth pipeline (API + ML fallback).
 */
class ArCoordinator(private val appContext: Context) {

    val repository = ModelRepository(appContext)

    /** Compose-observable snapshot state. */
    val placements = mutableStateListOf<PlacedItem>()
    var session: Session? by mutableStateOf(null)
        private set
    var depthManager: DepthManager? by mutableStateOf(null)
        private set
    var depthMode: DepthMode by mutableStateOf(DepthMode.NONE)
        private set
    var placedCount: Int by mutableStateOf(0)
        private set
    var trackingReady: Boolean by mutableStateOf(false)
        private set
    var lastError: String? by mutableStateOf(null)
    var mlStatus: String? by mutableStateOf(null)
        internal set
    internal var depthModelReadiness: DepthModelReadiness by mutableStateOf(DepthModelReadiness.Waiting)
        private set
    private val depthModelLoadMutex = Mutex()
    var isScanningKeyframe: Boolean by mutableStateOf(false)
        private set
    var lastKeyframe: KeyframeDepth? by mutableStateOf(null)
        private set
    var lastFloorDetection: FloorDetectionResult? by mutableStateOf(null)
        private set
    var depthPreviewBitmap: ImageBitmap? by mutableStateOf(null)
        private set
    var keyframeFloorY: Float? by mutableStateOf(null)
        private set
    private var keyframeViewProj: FloatArray? = null
    var collisionBlocked: Boolean by mutableStateOf(false)
        private set
    var overlapWarning: Boolean by mutableStateOf(false)
        private set
    /** IDs of every placed item whose footprint overlaps another placed item. */
    var overlappingItemIds: Set<String> by mutableStateOf(emptySet())
        private set

    /** Fires once when the session reports no Depth API support (drives the alert). */
    var onDepthUnsupported: (() -> Unit)? = null

    /** Active TFLite backend label shown in the scan status HUD. */
    var inferenceBackend: String by mutableStateOf("CPU-XNNPACK")
        private set

    // TFLite GPU delegates require creation and invocation on the exact same thread.
    private val mlExecutor = Executors.newSingleThreadExecutor()
    private val mlDispatcher = mlExecutor.asCoroutineDispatcher()
    private var gpuDelegate: GpuDelegate? = null

    val mlDepthSource = MLDepthSource(interpreterProvider = ::createInterpreterWithGpuFallback)

    private fun createInterpreterWithGpuFallback(modelBuffer: ByteBuffer): Interpreter {
        val compat = runCatching { CompatibilityList() }.getOrNull()
        if (compat != null && runCatching { compat.isDelegateSupportedOnThisDevice }.getOrDefault(false)) {
            var delegate: GpuDelegate? = null
            try {
                val delegateOptions = compat.bestOptionsForThisDevice.apply {
                    // Diagnostic test: disable FP16 precision loss to rule out mobile GPU
                    // NaN/zero overflow on DINOv2 ops causing a flat blue preview patch.
                    setPrecisionLossAllowed(false)
                }
                delegate = GpuDelegate(delegateOptions)
                val gpuOptions = Interpreter.Options().apply {
                    addDelegate(delegate)
                }
                modelBuffer.rewind()
                val interp = Interpreter(modelBuffer, gpuOptions)
                gpuDelegate = delegate
                inferenceBackend = "GPU-FP32"
                return interp
            } catch (_: Throwable) {
                runCatching { delegate?.close() }
                gpuDelegate = null
            }
        }

        // Safe universal CPU fallback (4-thread XNNPACK).
        inferenceBackend = "CPU-XNNPACK"
        modelBuffer.rewind()
        val cpuOptions = Interpreter.Options().apply {
            setNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            setUseXNNPACK(true)
        }
        return Interpreter(modelBuffer, cpuOptions)
    }

    lateinit var placementController: PlacementController
        private set

    private var pendingActiveModel: FurnitureModel? = null

    /** Model the user picked in the sheet; placed on the next surface tap. */
    var activeModel: FurnitureModel?
        get() = if (::placementController.isInitialized) placementController.getActiveModel() else pendingActiveModel
        set(value) {
            pendingActiveModel = value
            if (::placementController.isInitialized) placementController.setActiveModel(value)
        }

    private val scope: CoroutineScope = MainScope()
    private var currentFrame: Frame? = null
    private var viewWidth: Int = 0
    private var viewHeight: Int = 0
    private var frameCounter = 0L
    private var depthCheckDone = false

    fun updateViewportSize(width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
    }

    // ── Session hooks (wired by ARSceneHost) ─────────────────────────────────

    fun configureSession(session: Session, config: Config) {
        // Horizontal-only plane finding keeps furniture upright on floors/tables.
        config.planeFindingMode = Config.PlaneFindingMode.HORIZONTAL
        // Disable InstantPlacementMode: uncalibrated floating guesses drift and resize.
        config.instantPlacementMode = Config.InstantPlacementMode.DISABLED
        // ARCore Depth API is disabled by owner decision — ML keyframe model is the sole depth route.
        config.depthMode = Config.DepthMode.DISABLED
        depthManager = DepthManager(session)
    }

    fun onSessionCreated(created: Session) {
        session = created
        val controller = createPlacementController(created)
        placementController = controller
        controller.nodeDisposer = { node ->
            (node as? PlacedItem)?.let {
                placements.remove(it)
                refreshOverlaps()
            }
        }

        // Preload TFLite model once into memory so keyframe scans avoid cold-load latency.
        scope.launch {
            if (enableMlFallback()) mlStatus = "Depth model ready — tap Scan room"
        }
    }

    fun onSessionUpdated(@Suppress("UNUSED_PARAMETER") session: Session, frame: Frame) {
        currentFrame = frame
        frameCounter++
        trackingReady = frame.camera.trackingState == TrackingState.TRACKING
    }

    private fun createPlacementController(session: Session): PlacementController {
        lateinit var controller: PlacementController
        controller = PlacementController(session, nodeFactory = { anchor ->
            val model = controller.getActiveModel()
            if (model != null) PlacedItem(model, anchor) else Unit
        })
        pendingActiveModel?.let { controller.setActiveModel(it) }
        return controller
    }

    // ── Placement + gestures (called from the Compose gesture overlay) ─────

    /**
     * Selects the placed item closest to the touch point (exact ray bounding sphere first,
     * then nearest projected screen-space center within 180px).
     */
    fun selectItemNear(screenX: Float, screenY: Float): Boolean {
        val frame = currentFrame ?: return false
        val controller = if (::placementController.isInitialized) placementController else return false
        if (placements.isEmpty()) return false

        val tapRay = buildWorldRay(frame, screenX, screenY)
        val hitId = if (tapRay != null) {
            val bounds = placements.map { item ->
                SelectableBounds(
                    id = item.id,
                    worldCenter = item.worldCenter(),
                    radiusMeters = (0.45f * item.scale).coerceAtLeast(0.25f),
                )
            }
            PlaneMath.selectClosestItem(tapRay, bounds)
        } else {
            null
        } ?: projectNearestItemScreenSpace(frame, screenX, screenY)

        if (hitId != null) {
            val matched = controller.getPlacedIds().firstOrNull { id ->
                (controller.getNodeForModel(id) as? PlacedItem)?.id == hitId
            }
            if (matched != null) {
                controller.selectModel(matched)
                return true
            }
        }
        return false
    }

    private fun projectNearestItemScreenSpace(frame: Frame, touchX: Float, touchY: Float): String? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        val vp = runCatching {
            val proj = FloatArray(16)
            val view = FloatArray(16)
            val out = FloatArray(16)
            frame.camera.getProjectionMatrix(proj, 0, 0.1f, 50f)
            frame.camera.getViewMatrix(view, 0)
            Matrix.multiplyMM(out, 0, proj, 0, view, 0)
            out
        }.getOrNull() ?: return null

        val projected = mutableListOf<Triple<String, Float, Float>>()
        for (item in placements) {
            val p = item.worldCenter()
            val clipX = vp[0] * p.x + vp[4] * p.y + vp[8] * p.z + vp[12]
            val clipY = vp[1] * p.x + vp[5] * p.y + vp[9] * p.z + vp[13]
            val clipW = vp[3] * p.x + vp[7] * p.y + vp[11] * p.z + vp[15]
            if (clipW <= 1e-4f) continue
            val sx = ((clipX / clipW) + 1f) * 0.5f * viewWidth
            val sy = (1f - (clipY / clipW)) * 0.5f * viewHeight
            projected.add(Triple(item.id, sx, sy))
        }
        return PlaneMath.selectNearestScreenPoint(touchX, touchY, projected, maxDistancePx = 180f)
    }

    fun tap(x: Float, y: Float) {
        val frame = currentFrame ?: return
        val controller = if (::placementController.isInitialized) placementController else return

        // Select an existing placed object if the tap hits or lands near one.
        if (selectItemNear(x, y)) return

        val tapRay = buildWorldRay(frame, x, y)

        try {
            if (controller.onTap(frame, x, y)) {
                placedCount = controller.getPlacedCount()
                val id = controller.getSelectedId()
                val item = id?.let { controller.getNodeForModel(it) } as? PlacedItem
                if (item != null && item !in placements) placements.add(item)
                lastError = null
                refreshOverlaps()
            } else if (keyframeFloorY != null && tapRay != null) {
                val rawFloorHit = PlaneMath.intersectHorizontalPlane(tapRay, keyframeFloorY!!)
                val clampedHit = rawFloorHit?.let { clampHorizontalDistance(frame, it, MIN_PLACE_DISTANCE_M, MAX_PLACE_DISTANCE_M) }
                if (clampedHit != null && isObstacleCollision(clampedHit)) {
                    collisionBlocked = true
                    lastError = "Obstacle detected at tap — pick open floor"
                } else if (clampedHit != null && controller.placeAtWorldPoint(clampedHit.x, clampedHit.y, clampedHit.z)) {
                    collisionBlocked = false
                    placedCount = controller.getPlacedCount()
                    val id = controller.getSelectedId()
                    val item = id?.let { controller.getNodeForModel(it) } as? PlacedItem
                    if (item != null && item !in placements) placements.add(item)
                    val dist = distanceFromCamera(frame, clampedHit)
                    mlStatus = "Placed @ ${"%.1f".format(dist)}m (est floor)"
                    lastError = null
                    refreshOverlaps()
                } else {
                    lastError = "Tap lower in view to hit the floor plane"
                }
            } else {
                lastError = controller.lastHitSummary ?: "Tap Scan room first or scan the floor"
            }
        } catch (e: Exception) {
            lastError = "Placement failed: ${e.message}"
        }
    }

    fun pinch(zoom: Float) {
        val controller = if (::placementController.isInitialized) placementController else return
        val id = controller.getSelectedId() ?: return
        val newScale = controller.onPinch(zoom)
        (controller.getNodeForModel(id) as? PlacedItem)?.scale = newScale
    }

    fun twist(angleRadians: Float) {
        val controller = if (::placementController.isInitialized) placementController else return
        val id = controller.getSelectedId() ?: return
        val newYawRadians = controller.onTwist(angleRadians)
        (controller.getNodeForModel(id) as? PlacedItem)?.yawDegrees =
            Math.toDegrees(newYawRadians.toDouble()).toFloat()
    }

    fun drag(deltaX: Float, deltaY: Float, pointerX: Float, pointerY: Float) {
        val controller = if (::placementController.isInitialized) placementController else return
        if (!controller.onDrag(deltaX, deltaY)) return
        val id = controller.getSelectedId() ?: return
        val item = controller.getNodeForModel(id) as? PlacedItem ?: return
        val frame = currentFrame ?: return

        // Ray-plane drag: slide along the item's locked horizontal plane inside its
        // single stable AnchorNode instead of recreating ARCore anchors at 60Hz.
        val ray = buildWorldRay(frame, pointerX, pointerY) ?: return
        val rawWorldHit = PlaneMath.intersectHorizontalPlane(ray, item.planeY) ?: return
        val worldHit = clampHorizontalDistance(frame, rawWorldHit, MIN_DRAG_DISTANCE_M, MAX_DRAG_DISTANCE_M)
        if (isObstacleCollision(worldHit)) {
            if (!collisionBlocked) {
                collisionBlocked = true
                lastError = "Obstacle detected — drag blocked"
            }
            return
        }
        if (collisionBlocked) {
            collisionBlocked = false
            lastError = null
        }
        val anchorPose = runCatching { item.anchor.pose }.getOrNull() ?: return
        val localHit = anchorPose.inverse().transformPoint(floatArrayOf(worldHit.x, worldHit.y, worldHit.z))
        item.localX = localHit[0]
        item.localZ = localHit[2]

        refreshOverlaps()
    }

    /** Recomputes the soft overlap warning. It never blocks placement or dragging. */
    private fun refreshOverlaps() {
        val footprints = placements.map { item ->
            SelectableBounds(
                id = item.id,
                worldCenter = item.worldCenter(),
                radiusMeters = item.footprintRadius,
            )
        }
        overlappingItemIds = PlaneMath.overlappingIds(footprints)
        overlapWarning = overlappingItemIds.isNotEmpty()
        if (overlapWarning) {
            lastError = OVERLAP_MESSAGE
        } else if (lastError == OVERLAP_MESSAGE) {
            lastError = null
        }
    }

    /** Projects a world point onto the captured keyframe and checks its floor clearance mask. */
    private fun isObstacleCollision(worldPoint: Vec3): Boolean {
        val floor = lastFloorDetection ?: return false
        val vp = keyframeViewProj ?: return false
        val clipX = vp[0] * worldPoint.x + vp[4] * worldPoint.y + vp[8] * worldPoint.z + vp[12]
        val clipY = vp[1] * worldPoint.x + vp[5] * worldPoint.y + vp[9] * worldPoint.z + vp[13]
        val clipW = vp[3] * worldPoint.x + vp[7] * worldPoint.y + vp[11] * worldPoint.z + vp[15]
        if (clipW <= 1e-4f) return false
        val ndcX = clipX / clipW
        val ndcY = clipY / clipW
        if (ndcX !in -1f..1f || ndcY !in -1f..1f) return false
        val u = (ndcX + 1f) * 0.5f
        val v = (1f - ndcY) * 0.5f
        return !floor.isFootprintClear(u, v)
    }

    private fun clampHorizontalDistance(frame: Frame, point: Vec3, minMeters: Float, maxMeters: Float): Vec3 {
        val cam = runCatching { frame.camera.pose.translation }.getOrNull() ?: return point
        val dx = point.x - cam[0]
        val dz = point.z - cam[2]
        val dist = kotlin.math.sqrt(dx * dx + dz * dz)
        if (dist < 1e-4f) return point
        val clamped = dist.coerceIn(minMeters, maxMeters)
        val scale = clamped / dist
        return Vec3(cam[0] + dx * scale, point.y, cam[2] + dz * scale)
    }

    private fun distanceFromCamera(frame: Frame, point: Vec3): Float {
        val cam = runCatching { frame.camera.pose.translation }.getOrNull() ?: return 0f
        val dx = point.x - cam[0]
        val dz = point.z - cam[2]
        return kotlin.math.sqrt(dx * dx + dz * dz)
    }

    private fun buildWorldRay(frame: Frame, screenX: Float, screenY: Float): Ray? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        val camera = frame.camera
        if (camera.trackingState != TrackingState.TRACKING) return null

        val proj = FloatArray(16)
        val view = FloatArray(16)
        val viewProj = FloatArray(16)
        val invViewProj = FloatArray(16)
        camera.getProjectionMatrix(proj, 0, 0.1f, 50f)
        camera.getViewMatrix(view, 0)
        Matrix.multiplyMM(viewProj, 0, proj, 0, view, 0)
        if (!Matrix.invertM(invViewProj, 0, viewProj, 0)) return null
        return PlaneMath.screenPointToRay(screenX, screenY, viewWidth, viewHeight, invViewProj)
    }

    fun clearAll() {
        if (!::placementController.isInitialized) return
        placementController.clearAllModels()
        placements.clear()
        placedCount = 0
        refreshOverlaps()
    }

    // ── Depth mode management ────────────────────────────────────────────────

    /** Loads the ML model (if bundled) and switches to ML mode. Returns success. */
    suspend fun enableMlFallback(): Boolean = depthModelLoadMutex.withLock {
        val manager = depthManager ?: return@withLock false
        if (depthModelReadiness != DepthModelReadiness.Ready) {
            depthModelReadiness = DepthModelReadiness.Loading
            var loaded = false
            try {
                loaded = withContext(mlDispatcher) { mlDepthSource.load(appContext) }
            } finally {
                depthModelReadiness =
                    if (loaded) DepthModelReadiness.Ready else DepthModelReadiness.Unavailable
            }
            if (!loaded) {
                mlStatus = "Could not load the depth model"
                return@withLock false
            }
        }
        manager.attachMlSource(mlDepthSource)
        val ok = manager.setMode(DepthMode.ML)
        depthMode = manager.getMode()
        if (ok) mlStatus = "ML depth ready [$inferenceBackend]"
        ok
    }

    fun requestDepthMode(mode: DepthMode) {
        val manager = depthManager ?: return
        if (mode == DepthMode.ML && depthModelReadiness != DepthModelReadiness.Ready) {
            scope.launch { enableMlFallback() }
            return
        }
        manager.setMode(mode)
        depthMode = manager.getMode()
    }

    /** Captures a single portrait keyframe and runs the bundled TFLite model once. */
    fun captureKeyframe() {
        if (depthModelReadiness != DepthModelReadiness.Ready || isScanningKeyframe) return
        val frame = currentFrame ?: run {
            mlStatus = "Camera frame not ready yet"
            return
        }
        val yuv = try {
            val image = frame.acquireCameraImage()
            try {
                CameraImageConverter.snapshot(image)
            } finally {
                image.close()
            }
        } catch (e: Exception) {
            mlStatus = "Camera frame busy — try again"
            return
        }

        val cameraY = runCatching { frame.camera.pose.ty() }.getOrDefault(DEFAULT_CAMERA_HEIGHT_METERS)
        val estimatedFloorY = cameraY - DEFAULT_CAMERA_HEIGHT_METERS
        val capturedViewProj = runCatching {
            val proj = FloatArray(16)
            val view = FloatArray(16)
            val vp = FloatArray(16)
            frame.camera.getProjectionMatrix(proj, 0, 0.1f, 50f)
            frame.camera.getViewMatrix(view, 0)
            Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
            vp
        }.getOrNull()
        isScanningKeyframe = true
        mlStatus = "Scanning room…"

        scope.launch(mlDispatcher) {
            try {
                val started = System.nanoTime()
                val rgbLandscape = CameraImageConverter.toRgb(yuv)
                // ARCore sensor images are landscape; rotate 90 deg CW to match portrait view.
                val (rgbPortrait, w, h) = KeyframeDepth.rotateRgb90Cw(rgbLandscape, yuv.width, yuv.height)
                val depth = mlDepthSource.runInference(rgbPortrait, w, h)
                val elapsedMs = (System.nanoTime() - started) / 1_000_000

                val keyframe = depth?.let { KeyframeDepth.fromDepthMap(it, elapsedMs) }
                val floor = keyframe?.detectFloorSurface()
                val preview = keyframe?.let { kf ->
                    val pixels = kf.toHeatmapPixels(PREVIEW_WIDTH, PREVIEW_HEIGHT)
                    Bitmap.createBitmap(pixels, PREVIEW_WIDTH, PREVIEW_HEIGHT, Bitmap.Config.ARGB_8888).asImageBitmap()
                }

                withContext(Dispatchers.Main) {
                    if (keyframe != null) {
                        lastKeyframe = keyframe
                        lastFloorDetection = floor
                        depthPreviewBitmap = preview
                        keyframeFloorY = estimatedFloorY
                        keyframeViewProj = capturedViewProj
                        collisionBlocked = false
                        val floorPct = ((floor?.floorCoverage ?: 0f) * 100f).toInt()
                        val badCount = keyframe.disparity.count { !it.isFinite() }
                        val badPct = (badCount * 100f / keyframe.disparity.size.coerceAtLeast(1)).toInt()
                        mlStatus = "Scan ${elapsedMs}ms [$inferenceBackend] | floor ${floorPct}% | " +
                            "rng=[${"%.2f".format(keyframe.p02)},${"%.2f".format(keyframe.p98)}] nan=${badPct}%"
                    } else {
                        mlStatus = "Keyframe depth inference failed"
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportScanFailure()
            } catch (e: OutOfMemoryError) {
                reportScanFailure()
            } finally {
                isScanningKeyframe = false
            }
        }
    }

    private suspend fun reportScanFailure() = withContext(Dispatchers.Main) {
        mlStatus = "Scan failed — try again"
    }

    fun destroy() {
        scope.cancel()
        // Queue behind any running load or scan. Closing the interpreter while it runs is a native
        // crash, and the GPU delegate must be released on the thread that created it.
        mlExecutor.execute {
            mlDepthSource.close()
            runCatching { gpuDelegate?.close() }
            gpuDelegate = null
        }
        mlExecutor.shutdown()
        session = null
    }

    companion object {
        // Handheld phone height prior when no tracked horizontal ARCore plane exists yet.
        // Using 1.0m avoids over-estimating floor depth when seated or holding at waist/chest height.
        private const val OVERLAP_MESSAGE = "Overlaps another object"
        private const val DEFAULT_CAMERA_HEIGHT_METERS = 1.0f
        private const val MIN_PLACE_DISTANCE_M = 0.8f
        private const val MAX_PLACE_DISTANCE_M = 5.0f
        private const val MIN_DRAG_DISTANCE_M = 0.5f
        private const val MAX_DRAG_DISTANCE_M = 6.0f
        private const val PREVIEW_WIDTH = 108
        private const val PREVIEW_HEIGHT = 144
    }
}

/**
 * Full-screen ARCore scene (SceneView Compose) plus the gesture overlay.
 * Declarative render: [ArCoordinator.placements] drives AnchorNode/ModelNode children.
 */
@Composable
fun ARSceneHost(coordinator: ArCoordinator, modifier: Modifier = Modifier) {
    val engine = rememberEngine()
    val modelLoader = rememberModelLoader(engine)
    val materialLoader = rememberMaterialLoader(engine)
    val cameraStream = rememberARCameraStream(materialLoader)
    val scene = rememberScene(engine)
    // The default renderer only draws the plane at the center of the camera.
    val planeGrid = remember(engine, materialLoader, scene) {
        PlaneRenderer(engine, materialLoader, scene).apply {
            planeRendererMode = PlaneRenderer.PlaneRendererMode.RENDER_ALL
        }
    }
    DisposableEffect(planeGrid) {
        onDispose { planeGrid.destroy() }
    }
    val overlapMaterial = remember(materialLoader) {
        materialLoader.createUnlitColorInstance(Color(0xCCFF6659))
    }
    val context = LocalContext.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("ar_scene_container")
            .onSizeChanged { size ->
                coordinator.updateViewportSize(size.width, size.height)
            },
    ) {
        ARSceneView(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            modelLoader = modelLoader,
            materialLoader = materialLoader,
            cameraStream = cameraStream,
            scene = scene,
            planeRenderer = false,
            depthMode = Config.DepthMode.DISABLED,
            sessionConfiguration = { session, config ->
                coordinator.configureSession(session, config)
            },
            onSessionCreated = { session ->
                coordinator.onSessionCreated(session)
            },
            onSessionUpdated = { session, frame ->
                coordinator.onSessionUpdated(session, frame)
                planeGrid.update(session, frame)
            },
        ) {
            coordinator.placements.forEach { item ->
                key(item.id) {
                    val instance = rememberModelInstance(modelLoader, fileLocation = item.model.assetPath)
                    AnchorNode(anchor = item.anchor) {
                        if (instance != null) {
                            ModelNode(
                                modelInstance = instance,
                                position = Position(x = item.localX, y = 0f, z = item.localZ),
                                scale = Scale(item.scale),
                                rotation = Rotation(y = item.yawDegrees),
                            )
                            if (item.id in coordinator.overlappingItemIds) {
                                TorusNode(
                                    majorRadius = item.footprintRadius,
                                    minorRadius = 0.009f,
                                    majorSegments = 40,
                                    minorSegments = 8,
                                    position = Position(x = item.localX, y = 0.015f, z = item.localZ),
                                    materialInstance = overlapMaterial,
                                    apply = {
                                        isTouchable = false
                                        isShadowCaster = false
                                        isShadowReceiver = false
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // ARCore Depth API occlusion disabled; ML keyframe model is the sole depth route.
        LaunchedEffect(Unit) {
            cameraStream.isDepthOcclusionEnabled = false
        }

        // Gesture overlay: tap = select/place, single-finger drag = select nearest & reposition,
        // two-finger twist = horizontal yaw rotation (pinch-to-resize intentionally disabled so
        // furniture preserves real-world 1:1 metric scale).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        var dragOrTransform = false
                        var dragSelectionLocked = false
                        var lastPosition = down.position
                        val initialDownPosition = down.position

                        do {
                            val event = awaitPointerEvent()
                            val pointerCount = event.changes.count { it.pressed }

                            if (pointerCount == 1) {
                                val change = event.changes.firstOrNull { it.pressed }
                                if (change != null) {
                                    val dragDistance = (change.position - initialDownPosition).getDistance()
                                    val touchSlop = viewConfiguration.touchSlop
                                    if (dragDistance > touchSlop) {
                                        if (!dragSelectionLocked) {
                                            coordinator.selectItemNear(initialDownPosition.x, initialDownPosition.y)
                                            dragSelectionLocked = true
                                        }
                                        dragOrTransform = true
                                        val pan = change.position - lastPosition
                                        coordinator.drag(pan.x, pan.y, change.position.x, change.position.y)
                                        change.consume()
                                    }
                                    lastPosition = change.position
                                }
                            } else if (pointerCount > 1) {
                                dragOrTransform = true
                                val rotation = event.calculateRotation()
                                val pan = event.calculatePan()
                                val centroid = event.calculateCentroid()

                                if (rotation != 0f) {
                                    coordinator.twist(Math.toRadians(rotation.toDouble()).toFloat())
                                }
                                if (pan.x != 0f || pan.y != 0f) {
                                    coordinator.drag(pan.x, pan.y, centroid.x, centroid.y)
                                }
                                event.changes.forEach { it.consume() }
                            }
                        } while (event.changes.any { it.pressed })

                        if (!dragOrTransform) {
                            coordinator.tap(initialDownPosition.x, initialDownPosition.y)
                        }
                    }
                },
        )

        // Compact keyframe depth heatmap preview (confirms ML scan output visually).
        coordinator.depthPreviewBitmap?.let { preview ->
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 12.dp, bottom = 84.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black.copy(alpha = 0.65f))
                    .border(1.dp, Color.White.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .padding(4.dp),
            ) {
                Image(
                    bitmap = preview,
                    contentDescription = "Keyframe depth preview",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(width = 84.dp, height = 112.dp).clip(RoundedCornerShape(6.dp)),
                )
                coordinator.lastKeyframe?.let { kf ->
                    Text(
                        text = "${kf.latencyMs}ms",
                        color = Color.White,
                        fontSize = 10.sp,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 2.dp),
                    )
                }
            }
        }

        // Right-hand quick controls: Screenshot (PixelCopy including AR SurfaceView) + Scan room.
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 12.dp, bottom = 84.dp),
        ) {
            Button(
                onClick = { captureFullScreenshot(context, coordinator) },
                modifier = Modifier.testTag("screenshot_button"),
            ) {
                Text("Shot")
            }
            RoomScanButton(
                readiness = coordinator.depthModelReadiness,
                scanning = coordinator.isScanningKeyframe,
                hasKeyframe = coordinator.lastKeyframe != null,
                onClick = { coordinator.captureKeyframe() },
            )
        }
    }
}

private fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/** Captures the full window (AR camera feed + 3D Filament objects + Compose HUD) to Pictures/ARVR. */
private fun captureFullScreenshot(context: Context, coordinator: ArCoordinator) {
    val window = context.findActivity()?.window ?: run {
        coordinator.mlStatus = "Screenshot failed: no active window"
        return
    }
    val decor = window.decorView
    val w = decor.width
    val h = decor.height
    if (w <= 0 || h <= 0) {
        coordinator.mlStatus = "Screenshot failed: empty viewport"
        return
    }

    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    PixelCopy.request(
        window,
        bitmap,
        { result ->
            if (result != PixelCopy.SUCCESS) {
                bitmap.recycle()
                coordinator.mlStatus = "Screenshot failed (code $result)"
                return@request
            }
            val saved = saveBitmapToPictures(context, bitmap)
            bitmap.recycle()
            coordinator.mlStatus = if (saved != null) "Saved: $saved" else "Screenshot save failed"
        },
        Handler(Looper.getMainLooper()),
    )
}

private fun saveBitmapToPictures(context: Context, bitmap: Bitmap): String? {
    val filename = "arvr_${System.currentTimeMillis()}.png"
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/ARVR")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
    return try {
        resolver.openOutputStream(uri)?.use { stream ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        "Pictures/ARVR/$filename"
    } catch (_: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        null
    }
}
