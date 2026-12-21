package com.homeup.pixel.xposed

import com.homeup.pixel.model.TaskChangerConfig
import com.homeup.pixel.model.TaskLayoutType
import kotlin.math.abs

data class CardTransform(
    val scale: Float = 1f,
    val transX: Float = 0f,
    val transY: Float = 0f,
    val rotationY: Float = 0f,
    val rotation: Float = 0f,
    val translationZ: Float = 0f,
    val tintAlpha: Float = 0f
) {
    val isIdentity: Boolean
        get() = scale == 1f &&
            transX == 0f &&
            transY == 0f &&
            rotationY == 0f &&
            rotation == 0f &&
            translationZ == 0f &&
            tintAlpha == 0f

    companion object {
        val IDENTITY = CardTransform()
    }
}

object LayoutMath {
    /**
     * Computes visual card transforms on top of native TaskView geometry.
     *
     * Key invariants:
     * - User cardScale and Mini Mode card size/Y-offset are baked natively into
     *   BaseContainerInterface.calculateTaskSize() so RecentsView & TaskViewSimulator
     *   agree 100% on the centered card's exact bounding rect.
     * - At delta == 0 (centered card), scale == 1f, transX == 0f, transY == 0f,
     *   rotationY == 0f, rotation == 0f for pixel-perfect launch continuity.
     * - MINI mode keeps clean, uniform non-overlapping spacing purely via native
     *   mPageSpacing (zero inward pull so cards never overlap on first open!).
     */
    fun compute(
        config: TaskChangerConfig,
        delta: Float,
        stride: Float,
        density: Float,
        effectWeight: Float,
        isDismissing: Boolean
    ): CardTransform {
        if (!config.enabled || effectWeight <= 0.001f) {
            return CardTransform.IDENTITY
        }
        if (config.layoutType == TaskLayoutType.GRID ||
            config.layoutType == TaskLayoutType.LIST ||
            config.layoutType == TaskLayoutType.MINI
        ) {
            // LIST, GRID, and MINI use native spacing (mPageSpacing) with zero overlap pull!
            return CardTransform.IDENTITY
        }

        val w = effectWeight.coerceIn(0f, 1f)
        val spacingAdjust = config.cardSpacing.coerceIn(-0.30f, 0.40f)
        val absDelta = abs(delta)

        val raw = when (config.layoutType) {
            TaskLayoutType.STACK -> {
                // One UI Home Up signature overlapping cascade deck.
                val overlapBack = (0.58f - spacingAdjust * 0.50f).coerceIn(0.28f, 0.76f)
                val overlapFront = (0.20f - spacingAdjust * 0.30f).coerceIn(0.0f, 0.40f)

                val pullFactor = if (delta <= 0f) overlapBack else overlapFront
                val transX = -delta * stride * pullFactor

                val depthScale = if (delta <= 0f) {
                    (1f - 0.085f * absDelta).coerceAtLeast(0.68f)
                } else {
                    (1f - 0.03f * absDelta).coerceAtLeast(0.88f)
                }

                val transY = if (delta < 0f) {
                    (absDelta * 4.5f * density).coerceAtMost(16f * density)
                } else {
                    0f
                }

                val zDp = if (delta <= 0f) {
                    (20f - absDelta * 5.5f).coerceAtLeast(0f)
                } else {
                    (20f + absDelta.coerceAtMost(1f) * 4f - (absDelta - 1f).coerceAtLeast(0f) * 4f)
                        .coerceAtLeast(0f)
                }

                val tint = if (delta < 0f) {
                    (absDelta * 0.14f).coerceIn(0f, 0.42f)
                } else {
                    (absDelta * 0.05f).coerceIn(0f, 0.18f)
                }

                val zBoost = if (isDismissing) 12f else 0f

                CardTransform(
                    scale = depthScale,
                    transX = transX,
                    transY = if (isDismissing) 0f else transY,
                    translationZ = (zDp + zBoost) * density,
                    tintAlpha = if (isDismissing) 0f else tint
                )
            }

            TaskLayoutType.TILT_STACK -> {
                // One UI Tilt Stack: overlapping cascade with sleek 3D perspective angle.
                val overlapBack = (0.55f - spacingAdjust * 0.50f).coerceIn(0.26f, 0.74f)
                val overlapFront = (0.18f - spacingAdjust * 0.30f).coerceIn(0.0f, 0.38f)

                val pullFactor = if (delta <= 0f) overlapBack else overlapFront
                val transX = -delta * stride * pullFactor

                val depthScale = if (delta <= 0f) {
                    (1f - 0.09f * absDelta).coerceAtLeast(0.66f)
                } else {
                    (1f - 0.035f * absDelta).coerceAtLeast(0.86f)
                }

                val clamped = delta.coerceIn(-2.0f, 1.5f)
                val rotY = if (clamped <= 0f) {
                    (-clamped * 14f).coerceIn(0f, 24f)
                } else {
                    (-clamped * 10f).coerceIn(-16f, 0f)
                }
                val rotZ = if (clamped <= 0f) {
                    (clamped * 2.8f).coerceIn(-5.5f, 0f)
                } else {
                    (clamped * 2.0f).coerceIn(0f, 3.5f)
                }

                val transY = (absDelta * 7f * density).coerceAtMost(22f * density)

                val zDp = if (delta <= 0f) {
                    (22f - absDelta * 6f).coerceAtLeast(0f)
                } else {
                    (22f + absDelta.coerceAtMost(1f) * 4f - (absDelta - 1f).coerceAtLeast(0f) * 4f)
                        .coerceAtLeast(0f)
                }

                val tint = if (delta < 0f) {
                    (absDelta * 0.16f).coerceIn(0f, 0.46f)
                } else {
                    (absDelta * 0.06f).coerceIn(0f, 0.22f)
                }

                val zBoost = if (isDismissing) 12f else 0f

                CardTransform(
                    scale = depthScale,
                    transX = transX,
                    transY = if (isDismissing) 0f else transY,
                    rotationY = rotY,
                    rotation = rotZ,
                    translationZ = (zDp + zBoost) * density,
                    tintAlpha = if (isDismissing) 0f else tint
                )
            }

            TaskLayoutType.CAROUSEL -> {
                // Symmetric Coverflow / Carousel: prominent centered hero card,
                // flanking cards curve inward on both left and right.
                val pullFactor = (0.24f - spacingAdjust * 0.42f).coerceIn(0.0f, 0.46f)
                val transX = -delta * stride * pullFactor

                val depthScale = (1f - 0.18f * absDelta.coerceAtMost(1.35f)).coerceAtLeast(0.74f)
                val rotY = (-delta * 18f).coerceIn(-28f, 28f)
                val transY = (absDelta * 12f * density).coerceAtMost(28f * density)
                val zDp = (18f - absDelta * 7f).coerceAtLeast(0f)
                val tint = (absDelta * 0.16f).coerceIn(0f, 0.38f)

                val zBoost = if (isDismissing) 12f else 0f

                CardTransform(
                    scale = depthScale,
                    transX = transX,
                    transY = if (isDismissing) 0f else transY,
                    rotationY = rotY,
                    translationZ = (zDp + zBoost) * density,
                    tintAlpha = if (isDismissing) 0f else tint
                )
            }

            TaskLayoutType.LIST, TaskLayoutType.GRID, TaskLayoutType.MINI -> CardTransform.IDENTITY
        }

        return CardTransform(
            scale = 1f + (raw.scale - 1f) * w,
            transX = raw.transX * w,
            transY = raw.transY * w,
            rotationY = raw.rotationY * w,
            rotation = raw.rotation * w,
            translationZ = raw.translationZ * w,
            tintAlpha = raw.tintAlpha * w
        )
    }
}
