package tachiyomi.domain.category.model

import java.io.Serializable

data class Category(
    val id: Long,
    val name: String,
    val order: Long,
    val flags: Long,
    val mediaType: Long = MEDIA_TYPE_MANGA,
) : Serializable {

    val isSystemCategory: Boolean = id == UNCATEGORIZED_ID
    val isBookCategory: Boolean get() = mediaType == MEDIA_TYPE_EBOOK

    companion object {
        const val UNCATEGORIZED_ID = 0L
        const val MEDIA_TYPE_MANGA = 0L
        const val MEDIA_TYPE_EBOOK = 1L
    }
}
