package org.openclub.api.database

import org.jooq.DSLContext
import org.jooq.QueryPart
import org.jooq.Record
import org.jooq.Result
import org.jooq.SQL
import org.jooq.impl.DSL

/**
 * Everything in a statement that is not plain text, in the order it is tried. Comments, literals and quoted identifiers
 * are matched whole, so nothing inside them counts. A `'` or `"` doubled inside its quotes simply reads as two literals
 * next to each other. What jOOQ's plain-SQL parser and PostgreSQL read differently is refused (the last group).
 */
private val TOKEN = Regex(
    """(?<skip>--[^\r\n]*|/\*[^*/]*\*/(?![*/])|(?<![eE])'[^']*'|"[^"]*"|::)""" +
        """|(?<slice>(?<=[\p{javaJavaIdentifierPart})\]]):(?=\p{javaJavaIdentifierPart}))""" +
        """|:(?<name>\p{javaJavaIdentifierPart}+)""" +
        """|(?<bracket>[\[\]])""" +
        """|(?<refused>[?'"{$]|//|/\*)""",
)

/** After `?` these make a PostgreSQL operator to jOOQ (`?|`, `?-`), which would then bind nothing there. */
private val OPERATOR_AFTER_BIND = Regex("[|&@~#-]|<(?!>)")

private val NAME = Regex("[a-z][a-zA-Z0-9]*")

private val PLACEHOLDER = Regex("\\?|:$NAME")

/**
 * [placeholder] itself, if it is `?` or `:name`: for SQL fragments used in both styles, which take the placeholder of a
 * value they bind as a parameter. Nothing else can get into the SQL text this way.
 */
internal fun checkedPlaceholder(placeholder: String): String {
    require(PLACEHOLDER.matches(placeholder)) { "A placeholder is ? or :name" }
    return placeholder
}

/**
 * Plain SQL whose values are matched by name: `:event` binds the value given as `"event" to id`, as often as it occurs.
 * Each occurrence becomes one `?` with its own bind value, exactly as if written by position, so nulls, types and casts
 * (`:day::date`) behave the same; a value never becomes part of the text.
 *
 * Throws [IllegalArgumentException] for a name without a value, a value nobody uses, a name given twice and a `?` (the
 * two styles do not mix). In an array slice, a colon right after its lower bound is no placeholder (`a[1:n]`); write
 * `a[1: :n]` to bind the upper bound. Put a space between a placeholder and an operator such as `||` or `-`. Not
 * supported, and refused: `E'…'` and `$$…$$` literals, `{…}`, nested block comments.
 */
internal fun namedSql(sql: String, values: List<Pair<String, Any?>>): SQL {
    val byName = values.toMap()
    require(byName.size == values.size) { "A name is given twice: ${values.map { it.first }}" }
    require(byName.values.none { it is QueryPart }) { "Only values can be bound, not SQL" }
    val binds = mutableListOf<Any?>()
    val used = mutableSetOf<String>()
    var brackets = 0

    fun bind(name: String, end: Int): String {
        require(NAME.matches(name)) { "Not a placeholder name: $name" }
        require(name in byName) { "No value for :$name" }
        require(OPERATOR_AFTER_BIND.matchAt(sql, end) == null) { "Put a space after :$name" }
        used += name
        binds += byName[name]
        return "?"
    }

    val text = TOKEN.replace(sql) { token ->
        val found = token.value
        val name = token.groups["name"]?.value
        when {
            token.groups["refused"] != null -> throw IllegalArgumentException("Not allowed in SQL with named values: $found")
            token.groups["bracket"] != null -> found.also { brackets += if (it == "[") 1 else -1 }
            // The space keeps jOOQ from reading the upper bound as a placeholder of its own.
            token.groups["slice"] != null && brackets > 0 -> ": "
            token.groups["slice"] != null -> throw IllegalArgumentException("Put a space before a placeholder")
            name != null -> bind(name, token.range.last + 1)
            else -> found
        }
    }
    require(used == byName.keys) { "Values nobody uses: ${byName.keys - used}" }
    // The reference picks the overload that takes the binds as one array.
    val plainSql: (String, Array<out Any?>) -> SQL = DSL::sql
    return plainSql(text, binds.toTypedArray())
}

internal fun DSLContext.executeNamed(sql: String, vararg values: Pair<String, Any?>): Int = execute(namedSql(sql, values.asList()))

internal fun DSLContext.fetchNamed(sql: String, vararg values: Pair<String, Any?>): Result<Record> = fetch(namedSql(sql, values.asList()))

internal fun DSLContext.fetchOneNamed(sql: String, vararg values: Pair<String, Any?>): Record? = fetchOne(namedSql(sql, values.asList()))
