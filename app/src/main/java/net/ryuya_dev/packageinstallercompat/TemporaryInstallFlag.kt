package net.ryuya_dev.packageinstallercompat

import java.lang.reflect.Field

internal class TemporaryInstallFlag(
    private val argsField: Field,
    private val flagsField: Field,
    private val mask: Int,
) {
    init {
        require(Integer.bitCount(mask) == 1)
    }

    /** 要求ごとに独立した引数のうち、この処理で追加したビットだけを復元する。 */
    fun addTo(request: Any): AutoCloseable? {
        val args = argsField.get(request) ?: return null
        val flags = flagsField.getInt(args)
        if (flags and mask != 0) return null
        flagsField.setInt(args, flags or mask)
        return AutoCloseable {
            flagsField.setInt(args, flagsField.getInt(args) and mask.inv())
        }
    }
}
