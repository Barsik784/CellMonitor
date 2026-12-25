package org.barsik784.CellMonitor

import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma

object CellScanner {

    private fun Int.av(): Int? =
        if (this == Int.MAX_VALUE || this == Int.MIN_VALUE) null else this

    private fun Long.av(): Long? =
        if (this == Long.MAX_VALUE || this == Long.MIN_VALUE) null else this

    /** Больше ничего не выбрасываем: соседи без Cell ID тоже попадают в список. */
    fun parse(list: List<CellInfo>, sub: Int): List<Obs> = list.mapNotNull { ci ->
        val reg = ci.isRegistered
        when (ci) {
            is CellInfoGsm -> {
                val id = ci.cellIdentity
                Obs(
                    "GSM", id.mccString?.toIntOrNull(), id.mncString?.toIntOrNull(),
                    id.lac.av(), id.cid.av()?.toLong(), null, id.arfcn.av(),
                    ci.cellSignalStrength.dbm.av(), reg, sub
                )
            }
            is CellInfoWcdma -> {
                val id = ci.cellIdentity
                Obs(
                    "UMTS", id.mccString?.toIntOrNull(), id.mncString?.toIntOrNull(),
                    id.lac.av(), id.cid.av()?.toLong(), id.psc.av(), id.uarfcn.av(),
                    ci.cellSignalStrength.dbm.av(), reg, sub
                )
            }
            is CellInfoLte -> {
                val id = ci.cellIdentity
                Obs(
                    "LTE", id.mccString?.toIntOrNull(), id.mncString?.toIntOrNull(),
                    id.tac.av(), id.ci.av()?.toLong(), id.pci.av(), id.earfcn.av(),
                    ci.cellSignalStrength.dbm.av(), reg, sub
                )
            }
            is CellInfoNr -> {
                val id = ci.cellIdentity as CellIdentityNr
                Obs(
                    "NR", id.mccString?.toIntOrNull(), id.mncString?.toIntOrNull(),
                    id.tac.av(), id.nci.av(), id.pci.av(), id.nrarfcn.av(),
                    ci.cellSignalStrength.dbm.av(), reg, sub
                )
            }
            else -> null
        }
    }
}
