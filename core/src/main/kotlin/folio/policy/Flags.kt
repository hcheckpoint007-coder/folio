package folio.policy

/**
 * How stored switches are read when they may be missing, damaged or carried over from an older version: always to the safe side. Provider calls
 * need an explicit yes; extra spending needs an explicit no to "never spend". Nothing is inferred from what someone did before.
 */
object Flags {
    /** May Folio contact AI providers? Only a stored true says yes. */
    fun outside(raw: Any?): Boolean = raw == true
    /** Never spend additional money? Anything but a stored false says yes. */
    fun noSpend(raw: Any?): Boolean = raw != false
}
