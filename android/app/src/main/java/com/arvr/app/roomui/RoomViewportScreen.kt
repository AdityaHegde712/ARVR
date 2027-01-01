package com.arvr.app.roomui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arvr.app.model.CompositeModelProvider
import com.arvr.app.model.FurnitureModel
import com.arvr.app.model.GlbBounds
import com.arvr.app.model.GlbDiskCache
import com.arvr.app.model.LocalAssetModelProvider
import com.arvr.app.model.ModelRepository
import com.arvr.app.model.RemoteMarketplaceModelProvider
import com.arvr.app.model.modelCredits
import com.arvr.app.room.FitVerdict
import com.arvr.app.room.Obstacle
import com.arvr.app.room.ObstacleCategory
import com.arvr.app.room.ObstacleDisposition
import com.arvr.app.room.OpeningKind
import com.arvr.app.room.Placement
import com.arvr.app.room.Review
import com.arvr.app.room.RoomCutaway
import com.arvr.app.room.RoomLayout
import com.arvr.app.room.RoomProposal
import com.arvr.app.room.ShellBounds
import com.google.android.filament.MaterialInstance
import com.arvr.app.ui.ModelPickerSheet
import com.arvr.app.ui.ModelPickerState
import com.arvr.app.ui.modelThumbnails
import com.google.android.filament.View
import com.google.android.filament.gltfio.FilamentInstance
import dev.romainguy.kotlin.math.Float3
import io.github.sceneview.SceneView
import io.github.sceneview.gesture.CameraGestureDetector
import io.github.sceneview.rememberCameraManipulator
import io.github.sceneview.rememberCameraNode
import io.github.sceneview.rememberEngine
import io.github.sceneview.rememberMaterialLoader
import io.github.sceneview.rememberModelLoader
import io.github.sceneview.rememberView
import io.github.sceneview.utils.screenToRay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private val HudBg = Color(0xCC101318)
private val HudBorder = Color(0xFF2B3240)
private val HudText = Color(0xFFF3F5F8)
private val HudMuted = Color(0xFFA7B0BE)
private val AccentBlue = Color(0xFF4F8CFF)

private const val WALL_THICKNESS_M = 0.08f

@Composable
fun RoomViewportScreen(
    onSwitchToLiveAr: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val editorState = remember {
        val roomFile = File(context.noBackupFilesDir, "room.json")
        RoomEditorState.loadFromFileOrDefault(roomFile)
    }
    var stateTick by remember { mutableIntStateOf(0) }
    val layout: RoomLayout = remember(stateTick) { editorState.layout }
    val selectedPlacementId = remember(stateTick) { editorState.selectedPlacementId }
    val selectedObstacleId = remember(stateTick) { editorState.selectedObstacleId }
    val activeFit = remember(stateTick) { editorState.activeFitResult }

    val provider = remember {
        val downloads = File(context.noBackupFilesDir, "remote-models")
        CompositeModelProvider(
            listOf(
                LocalAssetModelProvider(ModelRepository(context.applicationContext)),
                RemoteMarketplaceModelProvider(GlbDiskCache(downloads)),
            ),
        )
    }
    var catalogModels by remember { mutableStateOf<List<FurnitureModel>>(emptyList()) }
    LaunchedEffect(provider) {
        catalogModels = runCatching { provider.listAvailable() }.getOrDefault(emptyList())
    }
    val pickerState = remember(catalogModels) { ModelPickerState(catalogModels) }

    var showPicker by remember { mutableStateOf(false) }
    var showRoomSetup by remember { mutableStateOf(false) }
    var showObstacleDialog by remember { mutableStateOf(false) }
    var editingObstacle by remember { mutableStateOf<Obstacle?>(null) }
    var showReconDialog by remember { mutableStateOf(false) }
    var showMinimap by remember { mutableStateOf(true) }
    var showWalls by remember { mutableStateOf(true) }
    var navMode by remember { mutableStateOf(NavMode.ORBIT) }
    val currentNavMode by rememberUpdatedState(navMode)
    var activeShellBounds by remember { mutableStateOf<ShellBounds?>(null) }
    var showItemsMenu by remember { mutableStateOf(false) }
    var showDispositionDialog by remember { mutableStateOf(false) }
    var pendingImportedProposal by remember { mutableStateOf<RoomProposal?>(null) }
    var cameraRecenterTick by remember { mutableIntStateOf(0) }
    var pickerLoadingId by remember { mutableStateOf<String?>(null) }
    var pickerError by remember { mutableStateOf<String?>(null) }

    // Cache of loaded Filament instances keyed by modelId.
    val loadedInstances = remember { mutableStateMapOf<String, FilamentInstance>() }
    val modelBytesCache = remember { mutableStateMapOf<String, ByteArray>() }

    // SceneView core state (1:1 SI metres, autoCenterContent=false, autoFitContent=false).
    val engine = rememberEngine()
    val filamentView = rememberView(engine)
    val modelLoader = rememberModelLoader(engine)
    val materialLoader = rememberMaterialLoader(engine)

    val roomCenter = remember(layout.corners) {
        if (layout.corners.isEmpty()) Float3(2f, 0f, -1.5f)
        else Float3(
            layout.corners.map { it.x }.average().toFloat(),
            0f,
            layout.corners.map { it.z }.average().toFloat(),
        )
    }

    val cameraNode = rememberCameraNode(engine) {
        position = Float3(roomCenter.x, 4.2f, roomCenter.z + 5.2f)
        lookAt(roomCenter)
    }
    val cameraManipulator = rememberCameraManipulator(
        orbitHomePosition = Float3(roomCenter.x, 4.2f, roomCenter.z + 5.2f),
        targetPosition = roomCenter,
    ) {
        CameraGestureDetector.DefaultCameraManipulator(
            orbitHomePosition = Float3(roomCenter.x, 4.2f, roomCenter.z + 5.2f),
            targetPosition = roomCenter,
            pinchZoomSpeed = 0.25f,
        )
    }
    LaunchedEffect(cameraRecenterTick) {
        if (cameraRecenterTick > 0) {
            cameraNode.position = Float3(roomCenter.x, 4.2f, roomCenter.z + 5.2f)
            cameraNode.lookAt(roomCenter)
        }
    }

    // Cutaway wall visibility state with angle hysteresis to prevent flicker.
    val hiddenWallIds = remember { mutableStateMapOf<String, Boolean>() }

    // Pre-create reusable neutral matte Sims dollhouse materials.
    val floorMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFF6F6A64), metallic = 0f, roughness = 0.92f, reflectance = 0.15f)
    }
    val observedFloorMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFF8C7F70), metallic = 0f, roughness = 0.88f, reflectance = 0.18f)
    }
    val wallMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFFEAE4DA), metallic = 0f, roughness = 0.96f, reflectance = 0.08f)
    }
    val baseboardMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFF57524C), metallic = 0f, roughness = 0.9f, reflectance = 0.12f)
    }
    val wallProposedMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFFF59E0B), metallic = 0f, roughness = 0.9f, reflectance = 0.1f)
    }
    val frontWallMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFFEAE4DA).copy(alpha = 0.35f), metallic = 0f, roughness = 0.96f, reflectance = 0.05f)
    }
    val frontWallProposedMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFFF59E0B).copy(alpha = 0.30f), metallic = 0f, roughness = 0.9f, reflectance = 0.05f)
    }
    val doorMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFF7FA6C9), metallic = 0f, roughness = 0.65f, reflectance = 0.25f)
    }
    val unknownPatchMat = remember(materialLoader) {
        materialLoader.createColorInstance(
            RoomObstacleVisuals.UNKNOWN_PATCH_COLOR.copy(alpha = 0.52f),
            metallic = 0f,
            roughness = 0.95f,
            reflectance = 0.1f,
        )
    }
    val hiddenGhostMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFFEF4444).copy(alpha = 0.28f), metallic = 0f, roughness = 0.8f, reflectance = 0.1f)
    }
    val proxyMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFF94A3B8), metallic = 0f, roughness = 0.7f, reflectance = 0.2f)
    }
    val selectedMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFF38BDF8), metallic = 0f, roughness = 0.6f, reflectance = 0.3f)
    }
    val blockedMat = remember(materialLoader) {
        materialLoader.createColorInstance(Color(0xFFEF4444), metallic = 0f, roughness = 0.6f, reflectance = 0.3f)
    }
    val obstacleMatCache = remember(materialLoader) { mutableStateMapOf<Int, MaterialInstance>() }
    fun materialForColor(color: Color): MaterialInstance {
        val key = color.hashCode()
        return obstacleMatCache.getOrPut(key) {
            materialLoader.createColorInstance(color, metallic = 0f, roughness = 0.86f, reflectance = 0.14f)
        }
    }

    // Load GLB instances for any placed modelId not yet in cache.
    LaunchedEffect(layout.placements) {
        for (placement in layout.placements) {
            if (!loadedInstances.containsKey(placement.modelId)) {
                val cachedBytes = modelBytesCache[placement.modelId]
                    ?: runCatching {
                        withContext(Dispatchers.IO) { provider.fetch(placement.modelId).glbBytes }
                    }.getOrNull()?.also { modelBytesCache[placement.modelId] = it }
                if (cachedBytes != null) {
                    runCatching {
                        val buffer = java.nio.ByteBuffer.allocateDirect(cachedBytes.size).apply {
                            put(cachedBytes)
                            flip()
                        }
                        modelLoader.createModelInstance(buffer)
                    }.getOrNull()?.let { instance ->
                        loadedInstances[placement.modelId] = instance
                    }
                }
            }
        }
    }

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF0F131A))) {
        SceneView(
            modifier = Modifier.fillMaxSize(),
            engine = engine,
            view = filamentView,
            modelLoader = modelLoader,
            materialLoader = materialLoader,
            cameraNode = cameraNode,
            cameraManipulator = cameraManipulator,
            autoCenterContent = false,
            autoFitContent = false,
            onFrame = {
                val camPos = cameraNode.worldPosition
                val nextHidden = RoomCutaway.computeHiddenWalls(
                    layout = layout,
                    camX = camPos.x.toDouble(),
                    camZ = camPos.z.toDouble(),
                    previousHidden = hiddenWallIds,
                )
                hiddenWallIds.clear()
                hiddenWallIds.putAll(nextHidden)
            },
        ) {
            // Floor slab rotated flush to 4-corner cuboid shell (axis-aligned fallback otherwise).
            if (layout.corners.size == 4) {
                val c0 = layout.corners[0]
                val c1 = layout.corners[1]
                val c2 = layout.corners[2]
                val dx0 = c1.x - c0.x
                val dz0 = c1.z - c0.z
                val fw = hypot(dx0.toDouble(), dz0.toDouble()).toFloat().coerceAtLeast(0.5f)
                val fd = hypot((c2.x - c1.x).toDouble(), (c2.z - c1.z).toDouble()).toFloat().coerceAtLeast(0.5f)
                val fyaw = (-atan2(dz0.toDouble(), dx0.toDouble()) * 180.0 / PI).toFloat()
                val fcx = layout.corners.map { it.x }.average().toFloat()
                val fcz = layout.corners.map { it.z }.average().toFloat()
                key("floor-rot-$fw-$fd-$fcx-$fcz-$fyaw") {
                    CubeNode(
                        size = Float3(fw, 0.04f, fd),
                        position = Float3(fcx, -0.02f, fcz),
                        rotation = Float3(0f, fyaw, 0f),
                        materialInstance = if (layout.observedFloor.isNotEmpty()) observedFloorMat else floorMat,
                    )
                }
            } else {
                val floorXs = mutableListOf<Float>()
                val floorZs = mutableListOf<Float>()
                for (c in layout.corners) {
                    floorXs.add(c.x)
                    floorZs.add(c.z)
                }
                for (obs in layout.obstacles) {
                    val r = 0.5f * hypot(obs.widthM.toDouble(), obs.depthM.toDouble()).toFloat()
                    floorXs.add(obs.centerX - r)
                    floorXs.add(obs.centerX + r)
                    floorZs.add(obs.centerZ - r)
                    floorZs.add(obs.centerZ + r)
                }
                if (floorXs.size >= 2 && floorZs.size >= 2) {
                    val minX = floorXs.min()
                    val maxX = floorXs.max()
                    val minZ = floorZs.min()
                    val maxZ = floorZs.max()
                    val fw = (maxX - minX).coerceAtLeast(0.5f)
                    val fd = (maxZ - minZ).coerceAtLeast(0.5f)
                    val fcx = 0.5f * (minX + maxX)
                    val fcz = 0.5f * (minZ + maxZ)
                    key("floor-$fw-$fd-$fcx-$fcz") {
                        CubeNode(
                            size = Float3(fw, 0.04f, fd),
                            position = Float3(fcx, -0.02f, fcz),
                            materialInstance = if (layout.observedFloor.isNotEmpty()) observedFloorMat else floorMat,
                        )
                    }
                }
            }

            // Persistent walls with smart front/back translucency (collision ALWAYS uses all walls).
            val cornerMap = layout.corners.associateBy { it.id }
            val safeWallHeight = layout.ceilingHeight.valueM.coerceAtLeast(0.5f)
            if (showWalls) {
                for (wall in layout.walls) {
                    val a = cornerMap[wall.startCornerId] ?: continue
                    val b = cornerMap[wall.endCornerId] ?: continue
                    val dx = b.x - a.x
                    val dz = b.z - a.z
                    val len = hypot(dx.toDouble(), dz.toDouble()).toFloat()
                    if (len < 1e-4f) continue
                    val yawDeg = (-atan2(dz.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat()
                    val midX = 0.5f * (a.x + b.x)
                    val midZ = 0.5f * (a.z + b.z)
                    val isFrontWall = hiddenWallIds[wall.id] == true
                    val isConfirmed = wall.evidence.review == Review.CONFIRMED
                    val mat = when {
                        isFrontWall && isConfirmed -> frontWallMat
                        isFrontWall -> frontWallProposedMat
                        isConfirmed -> wallMat
                        else -> wallProposedMat
                    }

                    // Separate top-level keys prevent Compose/SceneView from recycling the 0.10m baseboard onto the full wall!
                    key("wall-${wall.id}-$isFrontWall") {
                        CubeNode(
                            size = Float3(len, safeWallHeight, WALL_THICKNESS_M),
                            position = Float3(midX, safeWallHeight * 0.5f, midZ),
                            rotation = Float3(0f, yawDeg, 0f),
                            materialInstance = mat,
                        )
                    }
                    // Skip opaque baseboard on translucent front walls so view into room stays clear.
                    if (!isFrontWall) {
                        key("base-${wall.id}") {
                            CubeNode(
                                size = Float3(len, 0.10f, WALL_THICKNESS_M + 0.015f),
                                position = Float3(midX, 0.05f, midZ),
                                rotation = Float3(0f, yawDeg, 0f),
                                materialInstance = baseboardMat,
                            )
                        }
                    }
                }
            }

            // Unknown patches left by removed obstacles (flat muted amber-grey warning slab).
            layout.unknownPatches.forEachIndexed { patchIdx, patch ->
                if (patch.vertices.size < 3) return@forEachIndexed
                val pMinX = patch.vertices.minOf { it.x }
                val pMaxX = patch.vertices.maxOf { it.x }
                val pMinZ = patch.vertices.minOf { it.z }
                val pMaxZ = patch.vertices.maxOf { it.z }
                key("patch-$patchIdx") {
                    CubeNode(
                        size = Float3((pMaxX - pMinX).coerceAtLeast(0.05f), 0.014f, (pMaxZ - pMinZ).coerceAtLeast(0.05f)),
                        position = Float3(0.5f * (pMinX + pMaxX), 0.008f, 0.5f * (pMinZ + pMaxZ)),
                        materialInstance = unknownPatchMat,
                    )
                }
            }

            // Doorway/opening markers along their parent walls.
            for (opening in layout.openings) {
                val wall = layout.walls.find { it.id == opening.wallId } ?: continue
                val a = cornerMap[wall.startCornerId] ?: continue
                val b = cornerMap[wall.endCornerId] ?: continue
                val dx = b.x - a.x
                val dz = b.z - a.z
                val len = hypot(dx.toDouble(), dz.toDouble()).toFloat()
                if (len < 1e-4f) continue
                val tx = dx / len
                val tz = dz / len
                val yawDeg = (-atan2(dz.toDouble(), dx.toDouble()) * 180.0 / PI).toFloat()
                val cx = a.x + tx * (opening.offsetM + opening.widthM * 0.5f)
                val cz = a.z + tz * (opening.offsetM + opening.widthM * 0.5f)
                val markerHeight = if (opening.kind == OpeningKind.DOOR) opening.heightM else opening.heightM
                key(opening.id) {
                    CubeNode(
                        size = Float3(opening.widthM, markerHeight, WALL_THICKNESS_M + 0.02f),
                        position = Float3(cx, opening.sillM + markerHeight * 0.5f, cz),
                        rotation = Float3(0f, yawDeg, 0f),
                        materialInstance = doorMat,
                    )
                }
            }

            // Obstacle symmetric parametric silhouettes (inside conservative collider box).
            for (obs in layout.obstacles) {
                val isHidden = editorState.isObstacleHidden(obs.id)
                val referencedByActiveVerdict = activeFit != null &&
                    activeFit.verdict != FitVerdict.CLEAR &&
                    activeFit.reasons.any { it.contains("(${obs.id})") }

                // Separate top-level keys per category/dimensions and ghost state prevent SceneView node recycling.
                if (isHidden) {
                    if (referencedByActiveVerdict) {
                        val h = (obs.topM - obs.bottomM).coerceAtLeast(0.05f)
                        key("ghost-${obs.id}-${obs.widthM}-${obs.depthM}-${obs.bottomM}-${obs.topM}") {
                            CubeNode(
                                size = Float3(obs.widthM, h, obs.depthM),
                                position = Float3(obs.centerX, obs.bottomM + h * 0.5f, obs.centerZ),
                                rotation = Float3(0f, obs.yawDeg, 0f),
                                materialInstance = hiddenGhostMat,
                            )
                        }
                    }
                } else {
                    val baseColor = if (obs.id == selectedObstacleId) {
                        Color(0xFF38BDF8)
                    } else {
                        RoomObstacleVisuals.resolveObstacleColor(obs)
                    }
                    val categoryKey = obs.category?.name ?: "OTHER"
                    val dimsKey = "${obs.widthM}-${obs.depthM}-${obs.bottomM}-${obs.topM}"
                    RoomObstacleVisuals.silhouetteParts(obs).forEachIndexed { partIndex, part ->
                        key("obs-${obs.id}-$categoryKey-$dimsKey-$partIndex") {
                            val shaded = RoomObstacleVisuals.applyShade(baseColor, part.shadeFactor)
                            CubeNode(
                                size = part.size,
                                position = RoomObstacleVisuals.toWorldPosition(obs, part.localOffset),
                                rotation = Float3(0f, obs.yawDeg, 0f),
                                materialInstance = materialForColor(shaded),
                            )
                        }
                    }
                }
            }

            // Placed furniture models (1:1 SI metres, no scaling, embedded lights disabled).
            for (placement in layout.placements) {
                key(placement.id) {
                    val instance = loadedInstances[placement.modelId]
                    val verdict = editorState.fitResults[placement.id]?.verdict
                    if (instance != null) {
                        ModelNode(
                            modelInstance = instance,
                            scaleToUnits = null,
                            position = Float3(placement.x, placement.elevationM - placement.bounds.minY, placement.z),
                            rotation = Float3(0f, placement.yawDeg, 0f),
                            apply = {
                                // Disable embedded GLB lights (e.g. glam_velvet_sofa Key Light).
                                lightNodes.forEach { light -> light.intensity = 0f }
                            },
                        )
                    } else {
                        val b = placement.bounds
                        val w = (b.maxX - b.minX).coerceAtLeast(0.1f)
                        val h = (b.maxY - b.minY).coerceAtLeast(0.1f)
                        val d = (b.maxZ - b.minZ).coerceAtLeast(0.1f)
                        val mat = when {
                            verdict == FitVerdict.BLOCKED -> blockedMat
                            placement.id == selectedPlacementId -> selectedMat
                            else -> proxyMat
                        }
                        CubeNode(
                            size = Float3(w, h, d),
                            position = Float3(placement.x, placement.elevationM + h * 0.5f, placement.z),
                            rotation = Float3(0f, placement.yawDeg, 0f),
                            materialInstance = mat,
                        )
                    }
                }
            }
        }

        // Single gesture arbiter overlay: nearest-neighbor drag, inverted-Y orbit, 2-finger pan + pinch zoom, tap picks.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val startPos = down.position
                        val hitOnDown = intersectFloorY0(filamentView, startPos.x, startPos.y)
                        val nearestOnDown = if (hitOnDown != null) {
                            editorState.layout.placements
                                .filter { isNearPlacement(hitOnDown, it) }
                                .minByOrNull { hypot((it.x - hitOnDown.first).toDouble(), (it.z - hitOnDown.second).toDouble()) }
                        } else {
                            null
                        }
                        var mode = if (nearestOnDown != null) {
                            editorState.selectPlacement(nearestOnDown.id)
                            stateTick += 1
                            GestureMode.DRAG_ITEM
                        } else {
                            GestureMode.PENDING_ORBIT
                        }
                        var totalMoved = 0f
                        var lastPinchDist = -1f
                        var lastCentroidX = -1f
                        var lastCentroidY = -1f
                        var orbitActive = false
                        var orbitAnchorY = startPos.y
                        var panActive = false
                        var scrollActive = false

                        do {
                            val event = awaitPointerEvent()
                            val pointers = event.changes.filter { it.pressed }
                            if (pointers.size >= 2) {
                                // Switch to decoupled two-finger pinch zoom OR pan (never resize furniture).
                                if (orbitActive) {
                                    cameraManipulator.grabEnd()
                                    orbitActive = false
                                }
                                val p0 = pointers[0].position
                                val p1 = pointers[1].position
                                val cx = 0.5f * (p0.x + p1.x)
                                val cy = 0.5f * (p0.y + p1.y)
                                val dist = hypot((p1.x - p0.x).toDouble(), (p1.y - p0.y).toDouble()).toFloat()
                                if (lastPinchDist < 0f) {
                                    lastPinchDist = dist
                                    lastCentroidX = cx
                                    lastCentroidY = cy
                                } else {
                                    val pinchDelta = kotlin.math.abs(dist - lastPinchDist)
                                    val panDelta = hypot((cx - lastCentroidX).toDouble(), (cy - lastCentroidY).toDouble()).toFloat()
                                    if (pinchDelta > 2f && !(panDelta > 3f && pinchDelta <= 8f)) {
                                        // Prefer pinch zoom when distance change dominates.
                                        if (panActive) {
                                            cameraManipulator.grabEnd()
                                            panActive = false
                                        }
                                        if (!scrollActive) {
                                            cameraManipulator.scrollBegin(cx.toInt(), cy.toInt(), lastPinchDist)
                                            scrollActive = true
                                        }
                                        cameraManipulator.scrollUpdate(cx.toInt(), cy.toInt(), lastPinchDist, dist)
                                        lastPinchDist = dist
                                        lastCentroidX = cx
                                        lastCentroidY = cy
                                    } else if (panDelta > 3f && pinchDelta <= 8f) {
                                        // Natural 2-finger drag with small distance drift pans cleanly.
                                        if (scrollActive) {
                                            cameraManipulator.scrollEnd()
                                            scrollActive = false
                                        }
                                        if (!panActive) {
                                            cameraManipulator.grabBegin(lastCentroidX.toInt(), lastCentroidY.toInt(), true)
                                            panActive = true
                                        }
                                        cameraManipulator.grabUpdate(cx.toInt(), cy.toInt())
                                        lastCentroidX = cx
                                        lastCentroidY = cy
                                    }
                                }
                                mode = GestureMode.TWO_FINGER_NAV
                                pointers.forEach { it.consume() }
                            } else if (pointers.size == 1) {
                                if (panActive) {
                                    cameraManipulator.grabEnd()
                                    panActive = false
                                }
                                if (scrollActive) {
                                    cameraManipulator.scrollEnd()
                                    scrollActive = false
                                }
                                lastPinchDist = -1f
                                lastCentroidX = -1f
                                lastCentroidY = -1f
                                val p = pointers[0]
                                val dx = p.position.x - startPos.x
                                val dy = p.position.y - startPos.y
                                totalMoved = maxOf(totalMoved, hypot(dx.toDouble(), dy.toDouble()).toFloat())

                                if (mode == GestureMode.DRAG_ITEM && totalMoved > 8f) {
                                    val world = intersectFloorY0(filamentView, p.position.x, p.position.y)
                                    if (world != null) {
                                        editorState.moveSelected(world.first, world.second)
                                        stateTick += 1
                                    }
                                    p.consume()
                                } else if (mode == GestureMode.PENDING_ORBIT && totalMoved > 12f) {
                                    if (currentNavMode == NavMode.PAN) {
                                        if (!orbitActive) {
                                            cameraManipulator.grabBegin(p.position.x.toInt(), p.position.y.toInt(), true)
                                            orbitActive = true
                                        }
                                        cameraManipulator.grabUpdate(p.position.x.toInt(), p.position.y.toInt())
                                    } else {
                                        if (!orbitActive) {
                                            orbitAnchorY = p.position.y
                                            cameraManipulator.grabBegin(p.position.x.toInt(), p.position.y.toInt(), false)
                                            orbitActive = true
                                        }
                                        val invY = (2f * orbitAnchorY - p.position.y).toInt()
                                        cameraManipulator.grabUpdate(p.position.x.toInt(), invY)
                                    }
                                    p.consume()
                                }
                            }
                        } while (event.changes.any { it.pressed })

                        if (orbitActive) cameraManipulator.grabEnd()
                        if (panActive) cameraManipulator.grabEnd()
                        if (scrollActive) cameraManipulator.scrollEnd()

                        // Treat short press without drag as a pick tap (never auto-open modal dialog).
                        if (totalMoved <= 12f && hitOnDown != null) {
                            val pickedPlacement = editorState.layout.placements
                                .minByOrNull { hypot((it.x - hitOnDown.first).toDouble(), (it.z - hitOnDown.second).toDouble()) }
                                ?.takeIf { hypot((it.x - hitOnDown.first).toDouble(), (it.z - hitOnDown.second).toDouble()) < 1.2 }
                            if (pickedPlacement != null) {
                                editorState.selectPlacement(pickedPlacement.id)
                            } else {
                                val pickedObs = editorState.layout.obstacles
                                    .minByOrNull { hypot((it.centerX - hitOnDown.first).toDouble(), (it.centerZ - hitOnDown.second).toDouble()) }
                                    ?.takeIf { obs ->
                                        val hitR = maxOf(
                                            1.0f,
                                            hypot((obs.widthM * 0.5f).toDouble(), (obs.depthM * 0.5f).toDouble()).toFloat(),
                                        )
                                        hypot((obs.centerX - hitOnDown.first).toDouble(), (obs.centerZ - hitOnDown.second).toDouble()) <= hitR
                                    }
                                if (pickedObs != null) {
                                    editorState.selectObstacle(pickedObs.id)
                                } else {
                                    editorState.selectPlacement(null)
                                    editorState.selectObstacle(null)
                                }
                            }
                            stateTick += 1
                        }
                    }
                },
        )

        // Top HUD bar.
        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Surface(
                color = HudBg,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().border(1.dp, HudBorder, RoundedCornerShape(10.dp)),
            ) {
                val compactPad = PaddingValues(horizontal = 6.dp, vertical = 2.dp)
                val compactBtnMod = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 32.dp)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        FitVerdictPill(activeFit?.verdict)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            TextButton(
                                enabled = editorState.canUndo,
                                contentPadding = compactPad,
                                modifier = compactBtnMod,
                                onClick = { editorState.undo(); stateTick += 1 },
                            ) { Text("↶", fontSize = 18.sp) }
                            TextButton(
                                enabled = editorState.canRedo,
                                contentPadding = compactPad,
                                modifier = compactBtnMod,
                                onClick = { editorState.redo(); stateTick += 1 },
                            ) { Text("↷", fontSize = 18.sp) }
                            TextButton(
                                contentPadding = compactPad,
                                modifier = compactBtnMod,
                                onClick = { showRoomSetup = true },
                            ) { Text("Room", fontSize = 12.sp, maxLines = 1) }
                            TextButton(
                                contentPadding = compactPad,
                                modifier = compactBtnMod,
                                onClick = { editingObstacle = null; showObstacleDialog = true },
                            ) { Text("+Box", fontSize = 12.sp, maxLines = 1) }
                            TextButton(
                                contentPadding = compactPad,
                                modifier = compactBtnMod,
                                onClick = { showReconDialog = true },
                            ) { Text("Scan", fontSize = 12.sp, maxLines = 1, fontWeight = FontWeight.SemiBold) }
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        TextButton(
                            contentPadding = compactPad,
                            modifier = compactBtnMod,
                            onClick = { showItemsMenu = !showItemsMenu },
                        ) { Text("Items", fontSize = 12.sp, maxLines = 1, color = if (showItemsMenu) AccentBlue else HudText) }
                        TextButton(
                            contentPadding = compactPad,
                            modifier = compactBtnMod,
                            onClick = { showWalls = !showWalls },
                        ) { Text("Walls", fontSize = 12.sp, maxLines = 1, color = if (showWalls) AccentBlue else HudMuted) }
                        TextButton(
                            contentPadding = compactPad,
                            modifier = compactBtnMod,
                            onClick = { showMinimap = !showMinimap },
                        ) { Text("Map", fontSize = 12.sp, maxLines = 1, color = if (showMinimap) AccentBlue else HudMuted) }
                        TextButton(
                            contentPadding = compactPad,
                            onClick = onSwitchToLiveAr,
                            modifier = compactBtnMod.testTag("switch_to_live_ar_button"),
                        ) {
                            Text("AR", color = AccentBlue, fontSize = 12.sp, maxLines = 1, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            Surface(
                color = HudBg,
                shape = RoundedCornerShape(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val displayShell = activeShellBounds ?: deriveCuboidBounds(layout)
                    val cuboidSubtitle = displayShell?.let { sb ->
                        " · Cuboid %.1fx%.1fx%.1fm".format(sb.widthM, sb.lengthM, sb.heightM)
                    }.orEmpty()
                    Text(
                        text = "${editorState.proposedCount} [Proposed] / ${editorState.confirmedCount} Confirmed · ${layout.walls.size} wall(s)$cuboidSubtitle",
                        color = if (editorState.proposedCount > 0) Color(0xFFFCD34D) else HudMuted,
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (editorState.proposedCount > 0) {
                        TextButton(
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                            modifier = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 24.dp),
                            onClick = { editorState.acceptAllProposals(); stateTick += 1 },
                        ) {
                            Text("Accept All", fontSize = 10.sp, maxLines = 1, color = Color(0xFF86EFAC))
                        }
                    }
                }
            }

            if (editorState.hiddenObstacleIds.isNotEmpty()) {
                Surface(
                    color = HudBg,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.clickable {
                        editorState.unhideAllObstacles()
                        stateTick += 1
                    },
                ) {
                    Text(
                        text = "${editorState.hiddenObstacleIds.size} real item(s) hidden — tap to unhide all",
                        color = Color(0xFF93C5FD),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }

            if (layout.observedFloor.isEmpty()) {
                Surface(color = HudBg, shape = RoundedCornerShape(8.dp)) {
                    Text(
                        text = "Unobserved floor — verdict stays CAUTION until attested in Room Setup or scanned.",
                        color = Color(0xFFFCD34D),
                        fontSize = 10.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
                    )
                }
            }

            if (showItemsMenu) {
                Surface(
                    color = HudBg,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, HudBorder, RoundedCornerShape(10.dp)),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(8.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Scene Items (${layout.placements.size} placed, ${layout.obstacles.size} existing)",
                                color = HudText,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            TextButton(onClick = { showItemsMenu = false }) {
                                Text("Close", fontSize = 11.sp, color = HudMuted)
                            }
                        }
                        if (layout.placements.isEmpty() && layout.obstacles.isEmpty()) {
                            Text("No items in room yet.", color = HudMuted, fontSize = 11.sp)
                        }
                        for (p in layout.placements) {
                            val verdict = editorState.fitResults[p.id]?.verdict
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (p.id == selectedPlacementId) Color(0x3338BDF8) else Color.Transparent,
                                        RoundedCornerShape(6.dp),
                                    )
                                    .clickable {
                                        editorState.selectPlacement(p.id)
                                        stateTick += 1
                                        showItemsMenu = false
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(Modifier.size(10.dp).background(Color(0xFF38BDF8), CircleShape))
                                    Text(p.modelId, color = HudText, fontSize = 12.sp)
                                }
                                FitVerdictPill(verdict)
                            }
                        }
                        for (obs in layout.obstacles) {
                            val dotColor = RoomObstacleVisuals.resolveObstacleColor(obs).copy(alpha = 1f)
                            val tags = buildList {
                                obs.category?.name?.let { add(it) }
                                if (obs.evidence.review == Review.PROPOSED) add("[Proposed]")
                                if (obs.disposition == ObstacleDisposition.PLANNED_REMOVAL) add("[Plan remove]")
                                if (editorState.isObstacleHidden(obs.id)) add("[Hidden]")
                            }.joinToString(" ")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        if (obs.id == selectedObstacleId) Color(0x3338BDF8) else Color.Transparent,
                                        RoundedCornerShape(6.dp),
                                    )
                                    .clickable {
                                        editorState.selectObstacle(obs.id)
                                        stateTick += 1
                                        showItemsMenu = false
                                    }
                                    .padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Box(Modifier.size(10.dp).background(dotColor, CircleShape))
                                    Text(obs.label, color = HudText, fontSize = 12.sp)
                                }
                                if (tags.isNotEmpty()) {
                                    Text(tags, color = HudMuted, fontSize = 10.sp)
                                }
                            }
                        }
                    }
                }
            }

            activeFit?.reasons?.firstOrNull()?.let { reason ->
                Surface(color = HudBg, shape = RoundedCornerShape(8.dp)) {
                    Text(
                        text = reason,
                        color = when (activeFit.verdict) {
                            FitVerdict.CLEAR -> Color(0xFF86EFAC)
                            FitVerdict.CAUTION -> Color(0xFFFCD34D)
                            FitVerdict.BLOCKED -> Color(0xFFFCA5A5)
                        },
                        fontSize = 12.sp,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                }
            }
        }

        // Bottom HUD bar.
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(8.dp),
        ) {
            if (showPicker) {
                Surface(
                    color = HudBg,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().border(1.dp, HudBorder, RoundedCornerShape(12.dp)),
                ) {
                    ModelPickerSheet(
                        state = pickerState,
                        onDismiss = {
                            pickerState.dismiss()
                            showPicker = false
                            pickerError = null
                        },
                        onSelect = { modelId ->
                            pickerLoadingId = modelId
                            pickerError = null
                            scope.launch {
                                try {
                                    val fetched = withContext(Dispatchers.IO) { provider.fetch(modelId) }
                                    val bounds = withContext(Dispatchers.Default) { GlbBounds.extract(fetched.glbBytes) }
                                    val sha = sha256Hex(fetched.glbBytes)
                                    modelBytesCache[modelId] = fetched.glbBytes
                                    editorState.placeModel(fetched.model, bounds, sha)
                                    stateTick += 1
                                    showPicker = false
                                    pickerState.dismiss()
                                } catch (e: Exception) {
                                    pickerError = e.message ?: "Failed to load model $modelId"
                                } finally {
                                    pickerLoadingId = null
                                }
                            }
                        },
                        credits = modelCredits,
                        thumbnails = modelThumbnails,
                        loadingId = pickerLoadingId,
                        errorMessage = pickerError,
                    )
                }
            } else {
                // Anchor minimap inside the bottom HUD column so it never overlaps the inspector card or bar.
                if (showMinimap) {
                    RoomMinimap(
                        layout = layout,
                        fitResults = editorState.fitResults,
                        selectedPlacementId = selectedPlacementId,
                        modifier = Modifier
                            .align(Alignment.End)
                            .padding(end = 4.dp, bottom = 6.dp),
                    )
                }

                val selectedObs = selectedObstacleId?.let { id -> layout.obstacles.find { it.id == id } }
                if (selectedObs != null) {
                    Surface(
                        color = HudBg,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 6.dp)
                            .border(1.dp, HudBorder, RoundedCornerShape(10.dp)),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = selectedObs.label,
                                    color = HudText,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    TextButton(
                                        onClick = {
                                            editorState.toggleHideObstacle(selectedObs.id)
                                            stateTick += 1
                                        },
                                    ) {
                                        Text(
                                            if (editorState.isObstacleHidden(selectedObs.id)) "Unhide" else "Hide",
                                            fontSize = 11.sp,
                                            color = Color(0xFF93C5FD),
                                        )
                                    }
                                    TextButton(onClick = { showDispositionDialog = true }) {
                                        Text("Replace / remove", fontSize = 11.sp, color = Color(0xFFFCD34D))
                                    }
                                    TextButton(onClick = { editingObstacle = selectedObs; showObstacleDialog = true }) {
                                        Text("Edit", fontSize = 11.sp, color = HudText)
                                    }
                                }
                            }
                            // 1-tap category shape chips
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val cats = listOf(
                                    "Box" to ObstacleCategory.OTHER,
                                    "Bed" to ObstacleCategory.BED,
                                    "Desk" to ObstacleCategory.DESK,
                                    "Seat" to ObstacleCategory.SEAT,
                                    "Shelf" to ObstacleCategory.STORAGE,
                                )
                                for ((chipLabel, cat) in cats) {
                                    val active = selectedObs.category == cat || (cat == ObstacleCategory.OTHER && selectedObs.category == null)
                                    Surface(
                                        color = if (active) AccentBlue else Color(0xFF262D3B),
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier.clickable {
                                            editorState.updateObstacleAppearance(selectedObs.id, cat, selectedObs.colorHex)
                                            stateTick += 1
                                        },
                                    ) {
                                        Text(
                                            text = chipLabel,
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                            // 6-swatch colour override strip
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                for (swatch in RoomObstacleVisuals.COLOR_SWATCHES) {
                                    val selected = selectedObs.colorHex.equals(swatch.hex, ignoreCase = true)
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .background(swatch.color, CircleShape)
                                            .border(
                                                width = if (selected) 2.dp else 1.dp,
                                                color = if (selected) Color.White else Color(0x66FFFFFF),
                                                shape = CircleShape,
                                            )
                                            .clickable {
                                                editorState.updateObstacleAppearance(selectedObs.id, selectedObs.category, swatch.hex)
                                                stateTick += 1
                                            },
                                    )
                                }
                            }
                        }
                    }
                }

                Surface(
                    color = HudBg,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().border(1.dp, HudBorder, RoundedCornerShape(10.dp)),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Button(
                                onClick = { showPicker = true },
                                colors = ButtonDefaults.buttonColors(containerColor = AccentBlue, contentColor = Color.White),
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Text("Browse", fontSize = 13.sp, maxLines = 1)
                            }
                            Row(
                                modifier = Modifier
                                    .background(Color(0xFF232A36), RoundedCornerShape(8.dp))
                                    .border(1.dp, HudBorder, RoundedCornerShape(8.dp))
                                    .padding(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                for ((label, modeOption) in listOf("Orbit" to NavMode.ORBIT, "Pan" to NavMode.PAN)) {
                                    val active = navMode == modeOption
                                    Surface(
                                        color = if (active) AccentBlue else Color.Transparent,
                                        shape = RoundedCornerShape(6.dp),
                                        modifier = Modifier.clickable { navMode = modeOption },
                                    ) {
                                        Text(
                                            text = label,
                                            color = if (active) Color.White else HudMuted,
                                            fontSize = 11.sp,
                                            maxLines = 1,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val bottomBtnMod = Modifier.defaultMinSize(minWidth = 1.dp, minHeight = 32.dp)
                            TextButton(
                                enabled = selectedPlacementId != null,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = bottomBtnMod,
                                onClick = { editorState.rotateSelected(-15f); stateTick += 1 },
                            ) { Text("-15°", maxLines = 1, color = if (selectedPlacementId != null) HudText else HudMuted) }
                            TextButton(
                                enabled = selectedPlacementId != null,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = bottomBtnMod,
                                onClick = { editorState.rotateSelected(15f); stateTick += 1 },
                            ) { Text("+15°", maxLines = 1, color = if (selectedPlacementId != null) HudText else HudMuted) }
                            TextButton(
                                enabled = selectedPlacementId != null || selectedObstacleId != null,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                modifier = bottomBtnMod,
                                onClick = { editorState.removeSelected(); stateTick += 1 },
                            ) {
                                Text(
                                    "Delete",
                                    maxLines = 1,
                                    color = if (selectedPlacementId != null || selectedObstacleId != null) Color(0xFFFF8A80) else HudMuted,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRoomSetup) {
        RoomSetupDialog(
            layout = layout,
            onDismiss = { showRoomSetup = false },
            onApplyDimensions = { w, l, h, doorW, checkL, observed ->
                editorState.updateRoomDimensions(w, l, h, doorW, checkL)
                editorState.attestFullFloorObserved(observed)
                stateTick += 1
            },
        )
    }

    if (showObstacleDialog) {
        val currentObs = editingObstacle
        ObstacleEditorDialog(
            initial = currentObs,
            defaultCenterX = roomCenter.x,
            defaultCenterZ = roomCenter.z,
            onDismiss = { showObstacleDialog = false },
            onSave = { obs ->
                if (currentObs == null) editorState.addObstacle(obs) else editorState.updateObstacle(obs)
                stateTick += 1
            },
            onDelete = if (currentObs != null) {
                {
                    editorState.removeObstacle(currentObs.id)
                    stateTick += 1
                }
            } else {
                null
            },
        )
    }

    if (showReconDialog) {
        ReconScanDialog(
            proposedCount = editorState.proposedCount,
            confirmedCount = editorState.confirmedCount,
            onAcceptAllProposals = {
                editorState.acceptAllProposals()
                stateTick += 1
            },
            onClearProposed = {
                editorState.clearAllProposed()
                stateTick += 1
            },
            onDismiss = { showReconDialog = false },
            onAcceptProposal = { proposal ->
                // Furniture alone can still be merged into the current room.
                val usable = editorState.canReplaceWith(proposal) || proposal.proposedObstacles.isNotEmpty()
                if (usable) pendingImportedProposal = proposal
                usable
            },
        )
    }

    pendingImportedProposal?.let { imported ->
        val canReplace = remember(imported) { editorState.canReplaceWith(imported) }
        var mergeRefused by remember(imported) { mutableStateOf(false) }
        AlertDialog(
            containerColor = Color(0xFF181D25),
            titleContentColor = HudText,
            textContentColor = HudMuted,
            onDismissRequest = { pendingImportedProposal = null },
            title = { Text("Import room proposal") },
            text = {
                Text(
                    when {
                        mergeRefused -> "This draft cannot be merged with your current room, so nothing was changed."
                        canReplace ->
                            "Replace the current room shell with ${imported.proposedWalls.size} wall(s) and " +
                                "${imported.proposedObstacles.size} obstacle(s), or merge keeping confirmed items?"
                        else ->
                            "This draft has no usable room shape, so it cannot replace your room. " +
                                "Merge its ${imported.proposedObstacles.size} obstacle(s) into the current one?"
                    },
                )
            },
            confirmButton = {
                Button(
                    enabled = canReplace,
                    onClick = {
                        if (editorState.replaceWithProposal(imported)) {
                            activeShellBounds = imported.shellBounds
                            cameraRecenterTick += 1
                        }
                        pendingImportedProposal = null
                        stateTick += 1
                    },
                ) { Text("Replace current room") }
            },
            dismissButton = {
                if (mergeRefused) {
                    TextButton(onClick = { pendingImportedProposal = null }) { Text("Close", color = HudText) }
                } else {
                    TextButton(
                        onClick = {
                            if (editorState.mergeProposal(imported)) {
                                pendingImportedProposal = null
                                stateTick += 1
                            } else {
                                mergeRefused = true
                            }
                        },
                    ) { Text("Merge keeping confirmed", color = HudText) }
                }
            },
        )
    }

    if (showDispositionDialog) {
        val targetObs = selectedObstacleId?.let { id -> layout.obstacles.find { it.id == id } }
        if (targetObs != null) {
            AlertDialog(
                containerColor = Color(0xFF181D25),
                titleContentColor = HudText,
                textContentColor = HudMuted,
                onDismissRequest = { showDispositionDialog = false },
                title = { Text("Replace or remove '${targetObs.label}'?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                editorState.setObstacleDisposition(targetObs.id, ObstacleDisposition.PLANNED_REMOVAL)
                                stateTick += 1
                                showDispositionDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Plan to remove (allow CAUTION overlap)") }
                        OutlinedButton(
                            onClick = {
                                editorState.markObstacleGone(targetObs.id)
                                stateTick += 1
                                showDispositionDialog = false
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Already gone (mark area UNKNOWN)", color = Color(0xFFFCD34D)) }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showDispositionDialog = false }) { Text("Cancel", color = HudMuted) }
                },
            )
        }
    }
}

private enum class NavMode {
    ORBIT,
    PAN,
}

private enum class GestureMode {
    DRAG_ITEM,
    PENDING_ORBIT,
    TWO_FINGER_NAV,
}

@Composable
private fun FitVerdictPill(verdict: FitVerdict?) {
    val (label, bg) = when (verdict) {
        FitVerdict.CLEAR -> "CLEAR" to Color(0xFF166534)
        FitVerdict.CAUTION -> "CAUTION" to Color(0xFF92400E)
        FitVerdict.BLOCKED -> "BLOCKED" to Color(0xFF991B1B)
        null -> "ROOM" to Color(0xFF334155)
    }
    Surface(color = bg, shape = RoundedCornerShape(6.dp)) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

private fun intersectFloorY0(view: View, screenX: Float, screenY: Float): Pair<Float, Float>? {
    val ray = view.screenToRay(screenX, screenY) ?: return null
    val dy = ray.direction.y
    if (kotlin.math.abs(dy) < 1e-5f) return null
    val t = -ray.origin.y / dy
    if (t <= 0f || !t.isFinite()) return null
    return Pair(ray.origin.x + ray.direction.x * t, ray.origin.z + ray.direction.z * t)
}

private fun isNearPlacement(point: Pair<Float, Float>, p: Placement): Boolean {
    val halfW = 0.5f * (p.bounds.maxX - p.bounds.minX)
    val halfD = 0.5f * (p.bounds.maxZ - p.bounds.minZ)
    val radius = maxOf(0.6f, hypot(halfW.toDouble(), halfD.toDouble()).toFloat())
    val dist = hypot((point.first - p.x).toDouble(), (point.second - p.z).toDouble()).toFloat()
    return dist <= radius
}

private fun deriveCuboidBounds(layout: RoomLayout): ShellBounds? {
    if (layout.corners.size != 4 || layout.walls.size != 4) return null
    val cornerMap = layout.corners.associateBy { it.id }
    val w0 = layout.walls[0]
    val w1 = layout.walls[1]
    val a0 = cornerMap[w0.startCornerId] ?: return null
    val b0 = cornerMap[w0.endCornerId] ?: return null
    val a1 = cornerMap[w1.startCornerId] ?: return null
    val b1 = cornerMap[w1.endCornerId] ?: return null
    val width = hypot((b0.x - a0.x).toDouble(), (b0.z - a0.z).toDouble()).toFloat()
    val length = hypot((b1.x - a1.x).toDouble(), (b1.z - a1.z).toDouble()).toFloat()
    if (width < 0.1f || length < 0.1f) return null
    return ShellBounds(widthM = width, lengthM = length, heightM = layout.ceilingHeight.valueM)
}

private fun sha256Hex(bytes: ByteArray): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    return digest.joinToString("") { "%02x".format(it) }
}
