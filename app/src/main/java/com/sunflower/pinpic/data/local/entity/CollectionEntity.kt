package com.sunflower.pinpic.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

enum class CollectionType(val key: String, val label: String, val subtitle: String) {
    TRIP("trip", "Trip", "Multi-day journey with route map & replay"),
    VISIT("visit", "Visit", "A memorable visit to a special place"),
    EVENT("event", "Event", "Grouped by time of day moments"),
    DAY_OUT("day_out", "Day Out", "Stops timeline of a great day out"),
    CUSTOM("custom", "Custom", "Hand-picked gallery of your choice");

    companion object {
        fun fromKey(key: String?): CollectionType {
            return entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: TRIP
        }
    }
}

@Entity(tableName = "collections")
data class CollectionEntity(
    @PrimaryKey
    val id: String,
    val type: String,
    val title: String,
    val description: String? = null,
    val photoIdsCsv: String = "",
    val coverPhotoId: Int? = null,
    val startDate: String? = null,
    val endDate: String? = null,
    val createdAt: String,
    val updatedAt: String,
    val isDeleted: Boolean = false
) {
    fun parsedPhotoIds(): List<Int> {
        if (photoIdsCsv.isBlank()) return emptyList()
        return photoIdsCsv.split(",").mapNotNull { it.trim().toIntOrNull() }
    }
}
