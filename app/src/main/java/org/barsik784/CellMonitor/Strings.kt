package org.barsik784.CellMonitor

import android.content.Context

/** Доступ к res/values/strings.xml из любого места: экранов, сервиса и хранилищ. */
object Strings {
    lateinit var ctx: Context
}

fun tr(id: Int, vararg args: Any?): String =
    if (args.isEmpty()) Strings.ctx.getString(id) else Strings.ctx.getString(id, *args)
