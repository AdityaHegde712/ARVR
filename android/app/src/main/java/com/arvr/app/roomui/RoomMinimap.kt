package com.arvr.app.roomui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.arvr.app.room.FitResult
import com.arvr.app.room.FitVerdict
import com.arvr.app.room.ObstacleDisposition
import com.arvr.app.room.OpeningKind
import com.arvr.app.room.OpensInto
import com.arvr.app.room.HingeSide
import com.arvr.app.room.Review
import com.arvr.app.room.RoomLayout
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

private val MapBg = Color(0xFF141820)
private val MapBorder = Color(0xFF2B3240)
private val ObservedFill = Color(0x4422C55E)
private val WallConfirmed = Color(0xFF60A5FA)
private val WallProposed = Color(0xFFF59E0B)
private val ObsConfirmed = Color(0xCCEF4444)
private val ObsProposed = Color(0x66F59E0B)
private val DoorArcColor = Color(0xFF93C5FD)

/**
 * Compact 2D top-down blueprint minimap rendered in real metres (top-view: +X right, -Z up).
 */
@Composable
fun RoomMinimap(
    layout: RoomLayout,
    fitResults: Map<String, FitResult>,
    selectedPlacementId: String?,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(148.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MapBg)
            .border(1.dp, MapBorder, RoundedCornerShape(10.dp))
            .padding(6.dp),
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (layout.corners.isEmpty()) return@Canvas

            val minX = layout.corners.minOf { it.x }
            val maxX = layout.corners.maxOf { it.x }
            val minZ = layout.corners.minOf { it.z }
            val maxZ = layout.corners.maxOf { it.z }
            val spanX = (maxX - minX).coerceAtLeast(0.5f)
            val spanZ = (maxZ - minZ).coerceAtLeast(0.5f)

            val pad = 8f
            val availW = (size.width - 2f * pad).coerceAtLeast(1f)
            val availH = (size.height - 2f * pad).coerceAtLeast(1f)
            val scale = minOf(availW / spanX, availH / spanZ)
            val drawW = spanX * scale
            val drawH = spanZ * scale
            val originX = (size.width - drawW) * 0.5f
            val originY = (size.height - drawH) * 0.5f

            // Map stored (x, z) into top-view canvas (+X right, -Z up).
            fun toScreen(x: Float, z: Float): Offset = Offset(
                x = originX + (x - minX) * scale,
                y = originY + (z - minZ) * scale,
            )

            // 1. Observed floor polygons (dark UNKNOWN background shows through where unobserved).
            for (poly in layout.observedFloor) {
                if (poly.vertices.size < 3) continue
                val path = Path().apply {
                    val first = toScreen(poly.vertices.first().x, poly.vertices.first().z)
                    moveTo(first.x, first.y)
                    for (i in 1 until poly.vertices.size) {
                        val pt = toScreen(poly.vertices[i].x, poly.vertices[i].z)
                        lineTo(pt.x, pt.y)
                    }
                    close()
                }
                drawPath(path, color = ObservedFill)
            }

            // 1b. Unknown patches left by removed obstacles (hatched amber/grey).
            for (patch in layout.unknownPatches) {
                if (patch.vertices.size < 3) continue
                val path = Path().apply {
                    val first = toScreen(patch.vertices.first().x, patch.vertices.first().z)
                    moveTo(first.x, first.y)
                    for (i in 1 until patch.vertices.size) {
                        val pt = toScreen(patch.vertices[i].x, patch.vertices[i].z)
                        lineTo(pt.x, pt.y)
                    }
                    close()
                }
                drawPath(path, color = Color(0x55B48A4E))
                clipPath(path) {
                    val screenPts = patch.vertices.map { toScreen(it.x, it.z) }
                    val minPx = screenPts.minOf { it.x }
                    val maxPx = screenPts.maxOf { it.x }
                    val minPy = screenPts.minOf { it.y }
                    val maxPy = screenPts.maxOf { it.y }
                    var x = minPx - (maxPy - minPy)
                    while (x < maxPx) {
                        drawLine(
                            color = Color(0xAAF59E0B),
                            start = Offset(x, minPy),
                            end = Offset(x + (maxPy - minPy), maxPy),
                            strokeWidth = 1f,
                        )
                        x += 5f
                    }
                }
                drawPath(
                    path,
                    color = Color(0xCCF59E0B),
                    style = Stroke(width = 1.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 3f), 0f)),
                )
            }

            // 2. Obstacles (solid coral/red if CONFIRMED, hatched amber if PROPOSED, dashed if PLANNED_REMOVAL).
            val obsDashEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 3f), 0f)
            for (obs in layout.obstacles) {
                val rad = obs.yawDeg * PI / 180.0
                val ux = cos(rad).toFloat()
                val uz = -sin(rad).toFloat()
                val vx = sin(rad).toFloat()
                val vz = cos(rad).toFloat()
                val hx = obs.widthM * 0.5f
                val hz = obs.depthM * 0.5f
                val c0 = toScreen(obs.centerX - ux * hx - vx * hz, obs.centerZ - uz * hx - vz * hz)
                val c1 = toScreen(obs.centerX + ux * hx - vx * hz, obs.centerZ + uz * hx - vz * hz)
                val c2 = toScreen(obs.centerX + ux * hx + vx * hz, obs.centerZ + uz * hx + vz * hz)
                val c3 = toScreen(obs.centerX - ux * hx + vx * hz, obs.centerZ - uz * hx + vz * hz)
                val path = Path().apply {
                    moveTo(c0.x, c0.y)
                    lineTo(c1.x, c1.y)
                    lineTo(c2.x, c2.y)
                    lineTo(c3.x, c3.y)
                    close()
                }
                val isPlannedRemoval = obs.disposition == ObstacleDisposition.PLANNED_REMOVAL
                if (isPlannedRemoval) {
                    drawPath(path, color = ObsProposed)
                    drawPath(path, color = WallProposed, style = Stroke(width = 1.5f, pathEffect = obsDashEffect))
                } else if (obs.evidence.review == Review.CONFIRMED) {
                    drawPath(path, color = ObsConfirmed)
                    drawPath(path, color = Color(0xFFFCA5A5), style = Stroke(width = 1.5f))
                } else {
                    drawPath(path, color = ObsProposed)
                    clipPath(path) {
                        val minPx = minOf(c0.x, c1.x, c2.x, c3.x)
                        val maxPx = maxOf(c0.x, c1.x, c2.x, c3.x)
                        val minPy = minOf(c0.y, c1.y, c2.y, c3.y)
                        val maxPy = maxOf(c0.y, c1.y, c2.y, c3.y)
                        var x = minPx - (maxPy - minPy)
                        while (x < maxPx) {
                            drawLine(
                                color = Color(0xFFFBBF24),
                                start = Offset(x, minPy),
                                end = Offset(x + (maxPy - minPy), maxPy),
                                strokeWidth = 1f,
                            )
                            x += 6f
                        }
                    }
                    drawPath(path, color = WallProposed, style = Stroke(width = 1.5f))
                }
            }

            // 3. Walls (solid blue CONFIRMED, dashed amber PROPOSED).
            val cornerMap = layout.corners.associateBy { it.id }
            val dashEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 4f), 0f)
            for (wall in layout.walls) {
                val a = cornerMap[wall.startCornerId] ?: continue
                val b = cornerMap[wall.endCornerId] ?: continue
                val isConfirmed = wall.evidence.review == Review.CONFIRMED
                drawLine(
                    color = if (isConfirmed) WallConfirmed else WallProposed,
                    start = toScreen(a.x, a.z),
                    end = toScreen(b.x, b.z),
                    strokeWidth = if (isConfirmed) 3f else 2.5f,
                    pathEffect = if (isConfirmed) null else dashEffect,
                )
            }

            // 4. Doorway markers and swing arcs.
            val wallMap = layout.walls.associateBy { it.id }
            for (opening in layout.openings) {
                if (opening.kind != OpeningKind.DOOR) continue
                val wall = wallMap[opening.wallId] ?: continue
                val a = cornerMap[wall.startCornerId] ?: continue
                val b = cornerMap[wall.endCornerId] ?: continue
                val dx = b.x - a.x
                val dz = b.z - a.z
                val len = hypot(dx.toDouble(), dz.toDouble()).toFloat()
                if (len < 1e-4f) continue
                val tx = dx / len
                val tz = dz / len
                val pStartX = a.x + tx * opening.offsetM
                val pStartZ = a.z + tz * opening.offsetM
                val pEndX = pStartX + tx * opening.widthM
                val pEndZ = pStartZ + tz * opening.widthM
                drawLine(
                    color = DoorArcColor,
                    start = toScreen(pStartX, pStartZ),
                    end = toScreen(pEndX, pEndZ),
                    strokeWidth = 4f,
                )
                val swing = opening.swing
                if (swing != null) {
                    val hinge = when (swing.hingeSide) {
                        HingeSide.START -> toScreen(pStartX, pStartZ)
                        HingeSide.END -> toScreen(pEndX, pEndZ)
                    }
                    val radiusPx = opening.widthM * scale
                    val leafDirX = if (swing.hingeSide == HingeSide.START) tx else -tx
                    val leafDirZ = if (swing.hingeSide == HingeSide.START) tz else -tz
                    val startAngleDeg = Math.toDegrees(kotlin.math.atan2(leafDirZ.toDouble(), leafDirX.toDouble())).toFloat()
                    val sweepSign = if (swing.opensInto == OpensInto.ROOM) -1f else 1f
                    drawArc(
                        color = DoorArcColor.copy(alpha = 0.7f),
                        startAngle = startAngleDeg,
                        sweepAngle = sweepSign * swing.maxAngleDeg,
                        useCenter = false,
                        topLeft = Offset(hinge.x - radiusPx, hinge.y - radiusPx),
                        size = Size(radiusPx * 2f, radiusPx * 2f),
                        style = Stroke(width = 1.2f),
                    )
                }
            }

            // 5. Placed furniture OBB footprints tinted by FitVerdict.
            for (p in layout.placements) {
                val rad = p.yawDeg * PI / 180.0
                val ux = cos(rad).toFloat()
                val uz = -sin(rad).toFloat()
                val vx = sin(rad).toFloat()
                val vz = cos(rad).toFloat()
                val lcx = 0.5f * (p.bounds.minX + p.bounds.maxX)
                val lcz = 0.5f * (p.bounds.minZ + p.bounds.maxZ)
                val hx = 0.5f * (p.bounds.maxX - p.bounds.minX)
                val hz = 0.5f * (p.bounds.maxZ - p.bounds.minZ)
                val cx = p.x + lcx * ux + lcz * vx
                val cz = p.z + lcx * uz + lcz * vz
                val c0 = toScreen(cx - ux * hx - vx * hz, cz - uz * hx - vz * hz)
                val c1 = toScreen(cx + ux * hx - vx * hz, cz + uz * hx - vz * hz)
                val c2 = toScreen(cx + ux * hx + vx * hz, cz + uz * hx + vz * hz)
                val c3 = toScreen(cx - ux * hx + vx * hz, cz - uz * hx + vz * hz)
                val path = Path().apply {
                    moveTo(c0.x, c0.y)
                    lineTo(c1.x, c1.y)
                    lineTo(c2.x, c2.y)
                    lineTo(c3.x, c3.y)
                    close()
                }
                val verdict = fitResults[p.id]?.verdict
                val fill = when (verdict) {
                    FitVerdict.CLEAR -> Color(0xAA22C55E)
                    FitVerdict.CAUTION -> Color(0xAAF59E0B)
                    FitVerdict.BLOCKED -> Color(0xAAEF4444)
                    null -> Color(0xAA94A3B8)
                }
                drawPath(path, color = fill)
                drawPath(
                    path,
                    color = if (p.id == selectedPlacementId) Color.White else Color(0x99FFFFFF),
                    style = Stroke(width = if (p.id == selectedPlacementId) 2.2f else 1f),
                )
            }
        }
        Text(
            text = "2D",
            color = Color(0xFFA7B0BE),
            fontSize = 9.sp,
            modifier = Modifier.align(Alignment.TopStart),
        )
    }
}
