package com.arvr.app.roomui

import androidx.compose.ui.graphics.Color
import com.arvr.app.room.Obstacle
import com.arvr.app.room.ObstacleCategory
import com.arvr.app.room.ObstacleDisposition
import com.arvr.app.room.Review
import dev.romainguy.kotlin.math.Float3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * A single box primitive inside an obstacle's local frame (centred at obstacle X/Z, Y above floor).
 * All silhouette parts remain strictly inside the conservative obstacle collider box.
 */
data class SilhouettePart(
    val localOffset: Float3,
    val size: Float3,
    val shadeFactor: Float = 1.0f,
)

/**
 * Preset swatch entry for 1-tap obstacle colour overrides.
 */
data class SwatchOption(
    val label: String,
    val hex: String,
    val color: Color,
)

object RoomObstacleVisuals {
    val DEFAULT_CONFIRMED_COLOR: Color = Color(0xFF7B8794)
    val DEFAULT_PROPOSED_COLOR: Color = Color(0xFFD99B38)
    val PLANNED_REMOVAL_COLOR: Color = Color(0xFFF59E0B)
    val UNKNOWN_PATCH_COLOR: Color = Color(0xFFB48A4E)

    val COLOR_SWATCHES: List<SwatchOption> = listOf(
        SwatchOption("Slate", "#64748B", Color(0xFF64748B)),
        SwatchOption("Oak", "#A47E56", Color(0xFFA47E56)),
        SwatchOption("Linen", "#C7BEB0", Color(0xFFC7BEB0)),
        SwatchOption("Sage", "#6E8B74", Color(0xFF6E8B74)),
        SwatchOption("Navy", "#475E7A", Color(0xFF475E7A)),
        SwatchOption("Clay", "#A96E5B", Color(0xFFA96E5B)),
    )

    /**
     * Parses a `#RRGGBB` or `RRGGBB` hex string safely, returning [fallback] if null/invalid.
     */
    fun parseHexColorOrDefault(hex: String?, fallback: Color = DEFAULT_CONFIRMED_COLOR): Color {
        if (hex.isNullOrBlank()) return fallback
        val cleaned = hex.trim().removePrefix("#")
        if (cleaned.length != 6) return fallback
        val rgb = cleaned.toLongOrNull(16) ?: return fallback
        val r = ((rgb shr 16) and 0xFF).toInt()
        val g = ((rgb shr 8) and 0xFF).toInt()
        val b = (rgb and 0xFF).toInt()
        return Color(r, g, b)
    }

    /**
     * Resolves the base tint color for an obstacle based on override, disposition, and review.
     */
    fun resolveObstacleColor(obstacle: Obstacle): Color {
        val base = when {
            obstacle.disposition == ObstacleDisposition.PLANNED_REMOVAL -> PLANNED_REMOVAL_COLOR.copy(alpha = 0.55f)
            obstacle.colorHex != null -> parseHexColorOrDefault(
                obstacle.colorHex,
                if (obstacle.evidence.review == Review.CONFIRMED) DEFAULT_CONFIRMED_COLOR else DEFAULT_PROPOSED_COLOR,
            )
            obstacle.evidence.review == Review.CONFIRMED -> DEFAULT_CONFIRMED_COLOR
            else -> DEFAULT_PROPOSED_COLOR
        }
        return base
    }

    fun applyShade(color: Color, factor: Float): Color = Color(
        red = (color.red * factor).coerceIn(0f, 1f),
        green = (color.green * factor).coerceIn(0f, 1f),
        blue = (color.blue * factor).coerceIn(0f, 1f),
        alpha = color.alpha,
    )

    /**
     * Builds symmetric parametric silhouette parts inside the obstacle's conservative
     * bounding box `(widthM x (topM - bottomM) x depthM)`. No front/headboard direction is assumed.
     */
    fun silhouetteParts(obstacle: Obstacle): List<SilhouettePart> {
        val w = obstacle.widthM.coerceAtLeast(0.05f)
        val d = obstacle.depthM.coerceAtLeast(0.05f)
        val h = (obstacle.topM - obstacle.bottomM).coerceAtLeast(0.05f)

        return when (obstacle.category) {
            ObstacleCategory.BED -> {
                val baseH = (h * 0.42f).coerceAtLeast(0.03f)
                val mattressH = (h - baseH).coerceAtLeast(0.02f)
                listOf(
                    // Low frame base
                    SilhouettePart(
                        localOffset = Float3(0f, baseH * 0.5f, 0f),
                        size = Float3(w, baseH, d),
                        shadeFactor = 0.82f,
                    ),
                    // Slightly inset symmetric mattress block
                    SilhouettePart(
                        localOffset = Float3(0f, baseH + mattressH * 0.5f, 0f),
                        size = Float3(w * 0.94f, mattressH, d * 0.94f),
                        shadeFactor = 1.12f,
                    ),
                )
            }
            ObstacleCategory.DESK -> {
                val topThick = (h * 0.12f).coerceIn(0.03f, 0.08f).coerceAtMost(h * 0.5f)
                val legH = (h - topThick).coerceAtLeast(0.02f)
                val legSize = minOf(w, d, 0.08f).coerceAtLeast(0.03f)
                val ox = (w * 0.5f - legSize * 0.5f).coerceAtLeast(0f)
                val oz = (d * 0.5f - legSize * 0.5f).coerceAtLeast(0f)
                listOf(
                    // Tabletop slab
                    SilhouettePart(
                        localOffset = Float3(0f, legH + topThick * 0.5f, 0f),
                        size = Float3(w, topThick, d),
                        shadeFactor = 1.08f,
                    ),
                    // 4 symmetric corner legs spanning bottomM..top
                    SilhouettePart(Float3(-ox, legH * 0.5f, -oz), Float3(legSize, legH, legSize), 0.72f),
                    SilhouettePart(Float3(ox, legH * 0.5f, -oz), Float3(legSize, legH, legSize), 0.72f),
                    SilhouettePart(Float3(-ox, legH * 0.5f, oz), Float3(legSize, legH, legSize), 0.72f),
                    SilhouettePart(Float3(ox, legH * 0.5f, oz), Float3(legSize, legH, legSize), 0.72f),
                )
            }
            ObstacleCategory.STORAGE -> {
                val ribThick = (h * 0.04f).coerceIn(0.015f, 0.04f)
                val parts = mutableListOf(
                    // Main upright matte cabinet body
                    SilhouettePart(
                        localOffset = Float3(0f, h * 0.5f, 0f),
                        size = Float3(w * 0.96f, h, d * 0.96f),
                        shadeFactor = 0.96f,
                    ),
                )
                // Symmetric horizontal shelf/drawer rib accents flush within outer bounds
                if (h >= 0.4f) {
                    parts.add(SilhouettePart(Float3(0f, h * 0.33f, 0f), Float3(w, ribThick, d), 0.72f))
                    parts.add(SilhouettePart(Float3(0f, h * 0.66f, 0f), Float3(w, ribThick, d), 0.72f))
                }
                parts
            }
            ObstacleCategory.SEAT -> {
                val baseH = (h * 0.55f).coerceAtLeast(0.03f)
                val cushionH = (h - baseH).coerceAtLeast(0.02f)
                listOf(
                    SilhouettePart(
                        localOffset = Float3(0f, baseH * 0.5f, 0f),
                        size = Float3(w, baseH, d),
                        shadeFactor = 0.85f,
                    ),
                    SilhouettePart(
                        localOffset = Float3(0f, baseH + cushionH * 0.5f, 0f),
                        size = Float3(w * 0.88f, cushionH, d * 0.88f),
                        shadeFactor = 1.1f,
                    ),
                )
            }
            ObstacleCategory.OTHER, null -> listOf(
                SilhouettePart(
                    localOffset = Float3(0f, h * 0.5f, 0f),
                    size = Float3(w, h, d),
                    shadeFactor = 1.0f,
                ),
            )
        }
    }

    /**
     * Rotates a local horizontal offset `(localOffset.x, localOffset.z)` by yawDeg
     * (positive yaw sends +X toward -Z, matching §3.1).
     */
    fun toWorldPosition(obstacle: Obstacle, localOffset: Float3): Float3 {
        val rad = obstacle.yawDeg.toDouble() * PI / 180.0
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val wx = obstacle.centerX + localOffset.x * c + localOffset.z * s
        val wz = obstacle.centerZ - localOffset.x * s + localOffset.z * c
        return Float3(wx, obstacle.bottomM + localOffset.y, wz)
    }
}
