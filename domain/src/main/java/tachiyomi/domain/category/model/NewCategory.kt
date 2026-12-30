package tachiyomi.domain.category.model

data class NewCategory(
    val name: String,
    val flags: Long,
    val mediaType: Long = Category.MEDIA_TYPE_MANGA,
)
