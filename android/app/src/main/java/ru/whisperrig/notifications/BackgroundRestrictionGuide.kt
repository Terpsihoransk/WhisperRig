package ru.whisperrig.notifications

enum class BackgroundRestrictionGuide {
    MIUI,
    HARMONY,
    LENOVO,
    GENERIC,
}

fun backgroundGuideFor(manufacturer: String?): BackgroundRestrictionGuide {
    val name = manufacturer.orEmpty().trim().lowercase()
    return when {
        listOf("xiaomi", "redmi", "poco", "black shark", "blackshark").any { name.contains(it) } ->
            BackgroundRestrictionGuide.MIUI
        listOf("huawei", "honor").any { name.contains(it) } ->
            BackgroundRestrictionGuide.HARMONY
        name.contains("lenovo") || name.contains("motorola") ->
            BackgroundRestrictionGuide.LENOVO
        else -> BackgroundRestrictionGuide.GENERIC
    }
}
