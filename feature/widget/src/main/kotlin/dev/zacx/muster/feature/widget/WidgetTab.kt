package dev.zacx.muster.feature.widget

/** The tabs of a widget that has room for them, in the order they are drawn. */
enum class WidgetTab(
    /** What is kept on disk and sent with a tap: 🔴 never renamed, or a placed widget forgets where it was. */
    val key: String,
) {
    OVERVIEW("overview"),
    CHIEF("chief"),
    SESSIONS("sessions"),
    ASKS("asks"),
    PAGES("pages"),
    ;

    companion object {
        /** The tab named [key]; null for none, and for one of a later version of the app. */
        fun of(key: String?): WidgetTab? = entries.firstOrNull { it.key == key }
    }
}
