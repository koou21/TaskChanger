package com.homeup.pixel.model

enum class TaskLayoutType(
    val id: String,
    val title: String,
    val subtitle: String
) {
    LIST(
        id = "list",
        title = "List",
        subtitle = "Stock Pixel horizontal cards"
    ),
    STACK(
        id = "stack",
        title = "Stack",
        subtitle = "One UI overlapping cascade deck"
    ),
    TILT_STACK(
        id = "tilt_stack",
        title = "Tilt Stack",
        subtitle = "Angled 3D overlapping stack"
    ),
    GRID(
        id = "grid",
        title = "Grid",
        subtitle = "Native 2-row horizontal grid"
    ),
    CAROUSEL(
        id = "carousel",
        title = "Carousel",
        subtitle = "Centered hero with angled side cards"
    ),
    MINI(
        id = "mini",
        title = "Mini",
        subtitle = "Compact one-handed cards lower down"
    );

    companion object {
        fun fromId(id: String?): TaskLayoutType =
            entries.firstOrNull { it.id == id } ?: STACK
    }
}
