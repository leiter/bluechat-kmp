package com.bluechat.data.db

/**
 * How a peer's capability names are stored in `contacts.capabilities`: sorted and joined with
 * commas, `""` for none. A comma-separated column instead of a table, because the set is only
 * ever read whole, with the contact, and never queried by name.
 *
 * The names arrive over the air, so a name that could break the encoding (blank, containing a
 * comma) is dropped rather than trusted. No real capability looks like that.
 */
object CapabilityColumn {
    private const val SEPARATOR = ","

    fun encode(capabilities: Set<String>): String =
        capabilities.filter(::isValid).sorted().joinToString(SEPARATOR)

    fun decode(column: String?): Set<String> =
        column?.split(SEPARATOR)?.filter(::isValid)?.toSet().orEmpty()

    private fun isValid(name: String) = name.isNotBlank() && SEPARATOR !in name
}
