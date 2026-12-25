package org.barsik784.CellMonitor

/** Форма и размер (dp) особых меток. Хранятся в settings.properties. */
enum class MarkKind(val defShape: String, val defSize: Int) {
    GPS("circle", 20), EST("circle", 22), SEARCH("circle", 18), SELECTED("ring", 34)
}

object MarkStyles {
    fun shape(k: MarkKind): String = Prefs.get("style_${k.name}_shape", k.defShape)
    fun size(k: MarkKind): Int = Prefs.get("style_${k.name}_size", "${k.defSize}").toIntOrNull() ?: k.defSize
    fun setShape(k: MarkKind, v: String) = Prefs.put("style_${k.name}_shape", v)
    fun setSize(k: MarkKind, v: Int) = Prefs.put("style_${k.name}_size", "$v")

    /** Меняется вместе с любым стилем: по нему карта понимает, что метки надо перерисовать. */
    fun signature(): String = MarkKind.values().joinToString { "${shape(it)}${size(it)}" }
}
