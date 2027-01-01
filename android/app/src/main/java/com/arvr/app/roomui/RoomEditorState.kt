package com.arvr.app.roomui

import com.arvr.app.model.FurnitureModel
import com.arvr.app.room.CURRENT_ROOM_SCHEMA_VERSION
import com.arvr.app.room.Corner
import com.arvr.app.room.Evidence
import com.arvr.app.room.FitResult
import com.arvr.app.room.FitVerdict
import com.arvr.app.room.HingeSide
import com.arvr.app.room.Measured
import com.arvr.app.room.ModelBounds
import com.arvr.app.room.Obstacle
import com.arvr.app.room.ObstacleCategory
import com.arvr.app.room.ObstacleDisposition
import com.arvr.app.room.Opening
import com.arvr.app.room.OpeningKind
import com.arvr.app.room.OpensInto
import com.arvr.app.room.Placement
import com.arvr.app.room.Polygon
import com.arvr.app.room.ReferenceLength
import com.arvr.app.room.Review
import com.arvr.app.room.RoomLayout
import com.arvr.app.room.RoomProposal
import com.arvr.app.room.RoomStorage
import com.arvr.app.room.RoomValidator
import com.arvr.app.room.ScaleEvidence
import com.arvr.app.room.Source
import com.arvr.app.room.SweptFitEvaluator
import com.arvr.app.room.Swing
import com.arvr.app.room.UndoHistory
import com.arvr.app.room.Wall
import java.io.File
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure-Kotlin state holder for the virtual room editor.
 * Owns an immutable [RoomLayout], [UndoHistory], and [SweptFitEvaluator].
 */
class RoomEditorState(
    initialLayout: RoomLayout = createDefaultRectRoom(),
    private val evaluator: SweptFitEvaluator = SweptFitEvaluator(),
    private val onCommit: ((RoomLayout) -> Unit)? = null,
) {
    private val history = UndoHistory(initialLayout)

    var layout: RoomLayout
        get() = history.current
        private set(_) = Unit

    var selectedPlacementId: String? = null
        private set

    var selectedObstacleId: String? = null
        private set

    /**
     * Local view-only hidden obstacle IDs (never persisted in RoomLayout or UndoHistory).
     * Hidden obstacles still participate identically in [SweptFitEvaluator].
     */
    var hiddenObstacleIds: Set<String> = emptySet()
        private set

    var fitResults: Map<String, FitResult> = emptyMap()
        private set

    var activeFitResult: FitResult? = null
        private set

    val canUndo: Boolean get() = history.canUndo
    val canRedo: Boolean get() = history.canRedo

    val proposedCount: Int
        get() = layout.walls.count { it.evidence.review == Review.PROPOSED } +
            layout.openings.count { it.evidence.review == Review.PROPOSED } +
            layout.obstacles.count { it.evidence.review == Review.PROPOSED }

    val confirmedCount: Int
        get() = layout.walls.count { it.evidence.review == Review.CONFIRMED } +
            layout.openings.count { it.evidence.review == Review.CONFIRMED } +
            layout.obstacles.count { it.evidence.review == Review.CONFIRMED }

    val selectedPlacement: Placement?
        get() = selectedPlacementId?.let { id -> layout.placements.find { it.id == id } }

    val selectedObstacle: Obstacle?
        get() = selectedObstacleId?.let { id -> layout.obstacles.find { it.id == id } }

    init {
        recomputeFits()
    }

    fun updateRoomDimensions(
        widthM: Float,
        lengthM: Float,
        heightM: Float,
        doorWidthM: Float? = null,
        checkLengthM: Float? = null,
    ) {
        val current = layout
        val w = widthM.coerceAtLeast(0.5f)
        val l = lengthM.coerceAtLeast(0.5f)
        val h = heightM.coerceAtLeast(1.5f)

        val corners = listOf(
            Corner("c0", 0f, 0f),
            Corner("c1", w, 0f),
            Corner("c2", w, -l),
            Corner("c3", 0f, -l),
        )
        val confirmedEvidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)
        val walls = listOf(
            Wall("w0", "c0", "c1", confirmedEvidence),
            Wall("w1", "c1", "c2", confirmedEvidence),
            Wall("w2", "c2", "c3", confirmedEvidence),
            Wall("w3", "c3", "c0", confirmedEvidence),
        )
        val openings = if (doorWidthM != null && doorWidthM > 0f) {
            val safeWidth = doorWidthM.coerceAtMost(w - 0.1f)
            val offset = ((w - safeWidth) * 0.5f).coerceAtLeast(0f)
            listOf(
                Opening(
                    id = "door-1",
                    wallId = "w0",
                    kind = OpeningKind.DOOR,
                    offsetM = offset,
                    widthM = safeWidth,
                    sillM = 0f,
                    heightM = minOf(2.1f, h - 0.1f),
                    swing = Swing(HingeSide.START, OpensInto.ROOM, 90f),
                    evidence = confirmedEvidence,
                ),
            )
        } else {
            emptyList()
        }

        val scale = if (checkLengthM != null && checkLengthM > 0f) {
            ScaleEvidence(
                calibration = ReferenceLength("Width", w, confirmedEvidence),
                verification = ReferenceLength("Check length", checkLengthM, confirmedEvidence),
                verificationErrorM = abs(checkLengthM - l),
            )
        } else {
            ScaleEvidence(
                calibration = ReferenceLength("Width", w, confirmedEvidence),
                verification = null,
                verificationErrorM = null,
            )
        }

        commit(
            current.copy(
                revision = current.revision + 1L,
                corners = corners,
                walls = walls,
                ceilingHeight = Measured(h, confirmedEvidence),
                openings = openings,
                observedFloor = emptyList(),
                scale = scale,
            ),
        )
    }

    fun addObstacle(obstacle: Obstacle) {
        val current = layout
        commit(
            current.copy(
                revision = current.revision + 1L,
                obstacles = current.obstacles + obstacle,
            ),
        )
        selectedObstacleId = obstacle.id
        selectedPlacementId = null
    }

    fun updateObstacle(obstacle: Obstacle) {
        val current = layout
        if (current.obstacles.none { it.id == obstacle.id }) return
        commit(
            current.copy(
                revision = current.revision + 1L,
                obstacles = current.obstacles.map { if (it.id == obstacle.id) obstacle else it },
            ),
        )
    }

    fun removeObstacle(obstacleId: String) {
        val current = layout
        if (current.obstacles.none { it.id == obstacleId }) return
        commit(
            current.copy(
                revision = current.revision + 1L,
                obstacles = current.obstacles.filterNot { it.id == obstacleId },
                observedFloor = emptyList(),
            ),
        )
        if (selectedObstacleId == obstacleId) {
            selectedObstacleId = null
        }
    }

    fun confirmObstacle(obstacleId: String) {
        val existing = layout.obstacles.find { it.id == obstacleId } ?: return
        if (existing.evidence.review == Review.CONFIRMED) return
        updateObstacle(existing.copy(evidence = existing.evidence.copy(review = Review.CONFIRMED)))
    }

    fun toggleHideObstacle(obstacleId: String) {
        if (layout.obstacles.none { it.id == obstacleId }) return
        hiddenObstacleIds = if (obstacleId in hiddenObstacleIds) {
            hiddenObstacleIds - obstacleId
        } else {
            hiddenObstacleIds + obstacleId
        }
    }

    fun unhideAllObstacles() {
        hiddenObstacleIds = emptySet()
    }

    fun isObstacleHidden(obstacleId: String): Boolean = obstacleId in hiddenObstacleIds

    fun setObstacleDisposition(obstacleId: String, disposition: ObstacleDisposition) {
        val existing = layout.obstacles.find { it.id == obstacleId } ?: return
        if (existing.disposition == disposition) return
        updateObstacle(existing.copy(disposition = disposition))
    }

    /**
     * Marks an obstacle as already removed from the real room (undoable):
     * removes it from [RoomLayout.obstacles] and records its uncertainty-inflated
     * rotated footprint in [RoomLayout.unknownPatches] so it never silently becomes CLEAR floor.
     */
    fun markObstacleGone(obstacleId: String) {
        val current = layout
        val target = current.obstacles.find { it.id == obstacleId } ?: return
        val rawUnc = target.evidence.uncertaintyM
        val pad = if (rawUnc != null && rawUnc.isFinite() && rawUnc >= 0f) rawUnc else DEFAULT_GONE_PATCH_MARGIN_M
        val patch = obstacleFootprintPolygon(target, pad)

        hiddenObstacleIds = hiddenObstacleIds - obstacleId
        commit(
            current.copy(
                revision = current.revision + 1L,
                obstacles = current.obstacles.filterNot { it.id == obstacleId },
                unknownPatches = current.unknownPatches + patch,
            ),
        )
        if (selectedObstacleId == obstacleId) {
            selectedObstacleId = null
        }
    }

    fun updateObstacleAppearance(
        obstacleId: String,
        category: ObstacleCategory?,
        colorHex: String?,
    ) {
        val existing = layout.obstacles.find { it.id == obstacleId } ?: return
        if (existing.category == category && existing.colorHex == colorHex) return
        updateObstacle(existing.copy(category = category, colorHex = colorHex))
    }

    private fun obstacleFootprintPolygon(obstacle: Obstacle, inflationM: Float): Polygon {
        val rad = obstacle.yawDeg.toDouble() * PI / 180.0
        val ux = cos(rad)
        val uz = -sin(rad)
        val vx = sin(rad)
        val vz = cos(rad)
        val hx = obstacle.widthM.toDouble() * 0.5 + inflationM.toDouble()
        val hz = obstacle.depthM.toDouble() * 0.5 + inflationM.toDouble()
        val cx = obstacle.centerX.toDouble()
        val cz = obstacle.centerZ.toDouble()

        fun corner(idx: Int, sx: Double, sz: Double) = Corner(
            id = "up-${obstacle.id}-$idx",
            x = (cx + ux * hx * sx + vx * hz * sz).toFloat(),
            z = (cz + uz * hx * sx + vz * hz * sz).toFloat(),
        )

        // CCW in top-view (x, -z).
        return Polygon(
            vertices = listOf(
                corner(0, -1.0, 1.0),
                corner(1, 1.0, 1.0),
                corner(2, 1.0, -1.0),
                corner(3, -1.0, -1.0),
            ),
        )
    }

    /**
     * Flips all PROPOSED walls, openings, obstacles, and ceiling height to CONFIRMED in one undoable step.
     */
    fun acceptAllProposals() {
        val current = layout
        if (proposedCount == 0 && current.ceilingHeight.evidence.review == Review.CONFIRMED) return
        commit(
            current.copy(
                revision = current.revision + 1L,
                walls = current.walls.map { it.copy(evidence = it.evidence.copy(review = Review.CONFIRMED)) },
                openings = current.openings.map { it.copy(evidence = it.evidence.copy(review = Review.CONFIRMED)) },
                obstacles = current.obstacles.map { it.copy(evidence = it.evidence.copy(review = Review.CONFIRMED)) },
                ceilingHeight = current.ceilingHeight.copy(
                    evidence = current.ceilingHeight.evidence.copy(review = Review.CONFIRMED),
                ),
            ),
        )
    }

    /**
     * Removes all PROPOSED obstacles, openings, and walls while leaving CONFIRMED items untouched.
     */
    fun clearAllProposed() {
        val current = layout
        if (proposedCount == 0) return
        val nextWalls = current.walls.filter { it.evidence.review == Review.CONFIRMED }
        val nextOpenings = current.openings.filter { it.evidence.review == Review.CONFIRMED }
        val nextObstacles = current.obstacles.filter { it.evidence.review == Review.CONFIRMED }
        val removedObstacle = nextObstacles.size != current.obstacles.size
        commit(
            current.copy(
                revision = current.revision + 1L,
                walls = nextWalls,
                openings = nextOpenings,
                obstacles = nextObstacles,
                observedFloor = if (removedObstacle) emptyList() else current.observedFloor,
            ),
        )
        syncSelection()
    }

    fun attestFullFloorObserved(observed: Boolean) {
        val current = layout
        val nextFloor = if (observed) listOf(Polygon(current.corners)) else emptyList()
        commit(
            current.copy(
                revision = current.revision + 1L,
                observedFloor = nextFloor,
            ),
        )
    }

    fun placeModel(
        model: FurnitureModel,
        bounds: ModelBounds,
        assetSha256: String,
        x: Float? = null,
        z: Float? = null,
    ): Placement {
        val current = layout
        val center = roomCenter(current)
        val requested = Placement(
            id = "place-${UUID.randomUUID().toString().take(8)}",
            modelId = model.id,
            x = x ?: center.first,
            z = z ?: center.second,
            elevationM = 0f,
            yawDeg = model.defaultYawDegrees,
            bounds = bounds,
            assetSha256 = assetSha256,
        )
        val placement = if (x == null && z == null) nearestFreeSpot(current, requested) else requested
        selectedPlacementId = placement.id
        selectedObstacleId = null
        commit(
            current.copy(
                revision = current.revision + 1L,
                placements = current.placements + placement,
            ),
        )
        return placement
    }

    /** The spot closest to [wanted] that is not BLOCKED, or [wanted] itself if there is none nearby. */
    private fun nearestFreeSpot(room: RoomLayout, wanted: Placement): Placement =
        FREE_SPOT_OFFSETS.asSequence()
            .map { (dx, dz) -> wanted.copy(x = wanted.x + dx, z = wanted.z + dz) }
            .firstOrNull { evaluator.evaluate(room, it).verdict != FitVerdict.BLOCKED }
            ?: wanted

    fun selectPlacement(id: String?) {
        selectedPlacementId = id?.takeIf { target -> layout.placements.any { it.id == target } }
        if (selectedPlacementId != null) {
            selectedObstacleId = null
            activeFitResult = fitResults[selectedPlacementId]
        } else {
            activeFitResult = null
        }
    }

    fun selectObstacle(id: String?) {
        selectedObstacleId = id?.takeIf { target -> layout.obstacles.any { it.id == target } }
        if (selectedObstacleId != null) {
            selectedPlacementId = null
            activeFitResult = null
        }
    }

    /**
     * Sweeps the selected placement toward ([targetX], [targetZ]).
     * On [FitVerdict.BLOCKED], stops at the last non-BLOCKED pose along the segment.
     * A piece that already overlaps something can leave it by the side it is nearest to, but not go deeper or
     * come out on the far side. A piece outside the room can come in.
     */
    fun moveSelected(targetX: Float, targetZ: Float): FitResult? {
        val current = selectedPlacement ?: return null
        val target = current.copy(x = targetX, z = targetZ)
        val stuck = isBlocked(current)
        val fullResult = evaluator.evaluateSweep(layout, current, target, leavingOverlaps = stuck)

        if (fullResult.verdict != FitVerdict.BLOCKED) return commitMove(target, fullResult, stuck)

        // Binary search for the last non-BLOCKED prefix along [0, 1].
        var lo = 0.0
        var hi = 1.0
        repeat(12) {
            val mid = 0.5 * (lo + hi)
            val probe = current.copy(
                x = (current.x + (targetX - current.x) * mid).toFloat(),
                z = (current.z + (targetZ - current.z) * mid).toFloat(),
            )
            if (evaluator.evaluateSweep(layout, current, probe, leavingOverlaps = stuck).verdict == FitVerdict.BLOCKED) {
                hi = mid
            } else {
                lo = mid
            }
        }
        if (lo > 0.001) {
            val safeStop = current.copy(
                x = (current.x + (targetX - current.x) * lo).toFloat(),
                z = (current.z + (targetZ - current.z) * lo).toFloat(),
            )
            commitPlacementReplacement(safeStop)
        }
        activeFitResult = fullResult
        return fullResult
    }

    /**
     * Rotates the selected placement by [deltaDeg] around its pivot (no resizing!).
     */
    fun rotateSelected(deltaDeg: Float): FitResult? {
        val current = selectedPlacement ?: return null
        val target = current.copy(yawDeg = current.yawDeg + deltaDeg)
        val stuck = isBlocked(current)
        val result = evaluator.evaluateSweep(layout, current, target, leavingOverlaps = stuck)
        if (result.verdict != FitVerdict.BLOCKED) return commitMove(target, result, stuck)
        activeFitResult = result
        return result
    }

    private fun isBlocked(placement: Placement): Boolean =
        fitResults[placement.id]?.verdict == FitVerdict.BLOCKED

    private fun commitMove(to: Placement, sweep: FitResult, wasStuck: Boolean): FitResult? {
        commitPlacementReplacement(to)
        // That sweep allows for what the piece was stuck in, so only the new pose can say whether it is out.
        activeFitResult = if (wasStuck) fitResults[to.id] else sweep
        return activeFitResult
    }

    fun removeSelected() {
        val pId = selectedPlacementId
        if (pId != null) {
            val current = layout
            selectedPlacementId = null
            commit(
                current.copy(
                    revision = current.revision + 1L,
                    placements = current.placements.filterNot { it.id == pId },
                ),
            )
            return
        }
        val oId = selectedObstacleId
        if (oId != null) {
            removeObstacle(oId)
        }
    }

    fun undo(): Boolean {
        if (history.undo() == null) return false
        syncSelection()
        recomputeFits()
        onCommit?.invoke(layout)
        return true
    }

    fun redo(): Boolean {
        if (history.redo() == null) return false
        syncSelection()
        recomputeFits()
        onCommit?.invoke(layout)
        return true
    }

    /**
     * Merges a backend [RoomProposal] without ever overwriting [Review.CONFIRMED] elements.
     *
     * Corners, walls and openings form one shell in the scan's own coordinates, and every scan reuses
     * the same IDs, so a shell is replaced as a whole or not at all.
     *
     * Returns false and keeps the current room if the result would be invalid, because [RoomStorage]
     * refuses to reload an invalid room.
     */
    fun mergeProposal(proposal: RoomProposal): Boolean {
        val current = layout

        val anyWallConfirmed = current.walls.any { it.evidence.review == Review.CONFIRMED }
        val ring = proposal.proposedCorners.ifEmpty { current.corners }
        val ringIds = ring.map { it.id }.toSet()
        val shellReplaced = !anyWallConfirmed && ring.size >= 3 &&
            (proposal.proposedCorners.isNotEmpty() || proposal.proposedWalls.isNotEmpty()) &&
            proposal.proposedWalls.all { it.startCornerId in ringIds && it.endCornerId in ringIds }

        val nextCorners = if (shellReplaced) ring else current.corners
        // Preserve open-side rooms (e.g., 3 walls) instead of retaining stale unconfirmed walls.
        val nextWalls = if (shellReplaced) proposal.proposedWalls else current.walls
        val wallIds = nextWalls.map { it.id }.toSet()
        val nextOpenings = if (shellReplaced) {
            mergeByIdPreservingConfirmed(
                existing = current.openings.filter { it.evidence.review == Review.CONFIRMED && it.wallId in wallIds },
                proposed = proposal.proposedOpenings,
                idOf = { it.id },
                isConfirmed = { it.evidence.review == Review.CONFIRMED },
            )
        } else {
            current.openings
        }

        // Suggestions from an earlier scan do not carry over into the next one.
        val nextObstacles = if (shellReplaced || proposal.proposedObstacles.isNotEmpty()) {
            mergeByIdPreservingConfirmed(
                existing = current.obstacles.filter { it.evidence.review == Review.CONFIRMED },
                proposed = proposal.proposedObstacles,
                idOf = { it.id },
                isConfirmed = { it.evidence.review == Review.CONFIRMED },
            )
        } else {
            current.obstacles
        }

        val nextCeiling = if (current.ceilingHeight.evidence.review == Review.CONFIRMED) {
            current.ceilingHeight
        } else {
            proposal.ceilingHeight ?: current.ceilingHeight
        }

        val nextScale = if (shellReplaced) ScaleEvidence() else current.scale

        val nextObservedFloor = if (proposal.proposedObservedFloor.isNotEmpty()) {
            proposal.proposedObservedFloor
        } else if (shellReplaced) {
            emptyList()
        } else {
            current.observedFloor
        }

        val next = current.copy(
            revision = current.revision + 1L,
            corners = nextCorners,
            walls = nextWalls,
            ceilingHeight = nextCeiling,
            openings = nextOpenings,
            obstacles = nextObstacles,
            observedFloor = nextObservedFloor,
            scale = nextScale,
            reconstruction = proposal.reconstruction,
        )
        if (!RoomValidator.validate(next).isValid) return false
        commit(next)
        return true
    }

    /** Whether [proposal] is a complete, valid room on its own, so [replaceWithProposal] would take it. */
    fun canReplaceWith(proposal: RoomProposal): Boolean =
        RoomValidator.validate(replacementFor(proposal)).isValid

    /**
     * Replaces the current room shell cleanly with [proposal] (undoable).
     * Clears stale scale, unknown patches, hidden flags, and selection.
     *
     * Returns false and keeps the current room if the result would be invalid, as in [mergeProposal].
     */
    fun replaceWithProposal(proposal: RoomProposal): Boolean {
        val next = replacementFor(proposal)
        if (!RoomValidator.validate(next).isValid) return false
        selectedPlacementId = null
        selectedObstacleId = null
        hiddenObstacleIds = emptySet()
        commit(next)
        return true
    }

    private fun replacementFor(proposal: RoomProposal): RoomLayout {
        val current = layout
        return current.copy(
            revision = current.revision + 1L,
            corners = proposal.proposedCorners,
            walls = proposal.proposedWalls,
            openings = proposal.proposedOpenings,
            obstacles = proposal.proposedObstacles,
            ceilingHeight = proposal.ceilingHeight ?: current.ceilingHeight,
            observedFloor = proposal.proposedObservedFloor,
            scale = ScaleEvidence(),
            unknownPatches = emptyList(),
            reconstruction = proposal.reconstruction,
        )
    }

    private fun <T> mergeByIdPreservingConfirmed(
        existing: List<T>,
        proposed: List<T>,
        idOf: (T) -> String,
        isConfirmed: (T) -> Boolean,
    ): List<T> {
        val map = LinkedHashMap<String, T>()
        existing.forEach { map[idOf(it)] = it }
        for (item in proposed) {
            val id = idOf(item)
            val prev = map[id]
            if (prev == null || !isConfirmed(prev)) {
                map[id] = item
            }
        }
        return map.values.toList()
    }

    private fun commitPlacementReplacement(updated: Placement) {
        val current = layout
        commit(
            current.copy(
                revision = current.revision + 1L,
                placements = current.placements.map { if (it.id == updated.id) updated else it },
            ),
        )
    }

    private fun commit(next: RoomLayout) {
        history.push(next)
        recomputeFits()
        onCommit?.invoke(layout)
    }

    private fun syncSelection() {
        if (selectedPlacementId != null && layout.placements.none { it.id == selectedPlacementId }) {
            selectedPlacementId = null
        }
        if (selectedObstacleId != null && layout.obstacles.none { it.id == selectedObstacleId }) {
            selectedObstacleId = null
        }
    }

    private fun recomputeFits() {
        val map = mutableMapOf<String, FitResult>()
        for (placement in layout.placements) {
            map[placement.id] = evaluator.evaluate(layout, placement)
        }
        fitResults = map
        activeFitResult = selectedPlacementId?.let { map[it] }
    }

    private fun roomCenter(room: RoomLayout): Pair<Float, Float> {
        if (room.corners.isEmpty()) return Pair(0f, 0f)
        val cx = room.corners.map { it.x }.average().toFloat()
        val cz = room.corners.map { it.z }.average().toFloat()
        return Pair(cx, cz)
    }

    companion object {
        const val DEFAULT_GONE_PATCH_MARGIN_M: Float = 0.05f

        /** Offsets on a 0.25 m grid up to 3 m away, nearest first. */
        private val FREE_SPOT_OFFSETS: List<Pair<Float, Float>> =
            (-12..12).flatMap { ix -> (-12..12).map { iz -> ix to iz } }
                .filter { (ix, iz) -> ix * ix + iz * iz <= 144 }
                .sortedBy { (ix, iz) -> ix * ix + iz * iz }
                .map { (ix, iz) -> ix * 0.25f to iz * 0.25f }

        fun createDefaultRectRoom(
            widthM: Float = 4.0f,
            lengthM: Float = 3.0f,
            heightM: Float = 2.6f,
            doorWidthM: Float? = 0.9f,
            checkLengthM: Float? = null,
            id: String = "room-1",
            name: String = "My Room",
        ): RoomLayout {
            val w = widthM.coerceAtLeast(0.5f)
            val l = lengthM.coerceAtLeast(0.5f)
            val h = heightM.coerceAtLeast(1.5f)
            val evidence = Evidence(Source.USER_MEASURED, Review.CONFIRMED, 0.01f)
            val corners = listOf(
                Corner("c0", 0f, 0f),
                Corner("c1", w, 0f),
                Corner("c2", w, -l),
                Corner("c3", 0f, -l),
            )
            val walls = listOf(
                Wall("w0", "c0", "c1", evidence),
                Wall("w1", "c1", "c2", evidence),
                Wall("w2", "c2", "c3", evidence),
                Wall("w3", "c3", "c0", evidence),
            )
            val openings = if (doorWidthM != null && doorWidthM > 0f) {
                val safeWidth = doorWidthM.coerceAtMost(w - 0.1f)
                listOf(
                    Opening(
                        id = "door-1",
                        wallId = "w0",
                        kind = OpeningKind.DOOR,
                        offsetM = ((w - safeWidth) * 0.5f).coerceAtLeast(0f),
                        widthM = safeWidth,
                        sillM = 0f,
                        heightM = minOf(2.1f, h - 0.1f),
                        swing = Swing(HingeSide.START, OpensInto.ROOM, 90f),
                        evidence = evidence,
                    ),
                )
            } else {
                emptyList()
            }
            val scale = ScaleEvidence(
                calibration = ReferenceLength("Width", w, evidence),
                verification = checkLengthM?.takeIf { it > 0f }?.let { ReferenceLength("Check length", it, evidence) },
                verificationErrorM = checkLengthM?.takeIf { it > 0f }?.let { abs(it - l) },
            )
            return RoomLayout(
                schemaVersion = CURRENT_ROOM_SCHEMA_VERSION,
                id = id,
                name = name,
                revision = 0L,
                corners = corners,
                walls = walls,
                ceilingHeight = Measured(h, evidence),
                openings = openings,
                obstacles = emptyList(),
                placements = emptyList(),
                observedFloor = emptyList(),
                scale = scale,
            )
        }

        /**
         * The room shown before the user measures or scans anything. Nobody measured it, so it is only
         * PROPOSED. Marked CONFIRMED, it would block the first scan from replacing it.
         */
        fun createPlaceholderRoom(): RoomLayout {
            val room = createDefaultRectRoom()
            val guess = Evidence(Source.MODEL_INFERRED, Review.PROPOSED)
            return room.copy(
                walls = room.walls.map { it.copy(evidence = guess) },
                openings = room.openings.map { it.copy(evidence = guess) },
                ceilingHeight = room.ceilingHeight.copy(evidence = guess),
                scale = ScaleEvidence(),
            )
        }

        /**
         * Loads a persisted room from [file] if valid, otherwise falls back to [createPlaceholderRoom].
         */
        fun loadFromFileOrDefault(
            file: File,
            storage: RoomStorage = RoomStorage(),
            evaluator: SweptFitEvaluator = SweptFitEvaluator(clearEnabled = false),
        ): RoomEditorState {
            val loaded = if (file.exists()) {
                runCatching { storage.load(file) }.getOrNull()
            } else {
                null
            }
            return RoomEditorState(
                initialLayout = loaded ?: createPlaceholderRoom(),
                evaluator = evaluator,
                onCommit = { updated ->
                    runCatching { storage.save(updated, file) }
                },
            )
        }
    }
}
