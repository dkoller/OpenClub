package org.openclub.api.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import org.jooq.SQLDialect
import org.jooq.impl.DSL
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class NamedSqlTest {
    private val jooq = DSL.using(SQLDialect.POSTGRES)

    /** The text and binds that reach JDBC, after jOOQ's own plain-SQL parser has read what we passed on. */
    private fun sent(sql: String, vararg values: Pair<String, Any?>): Pair<String, List<Any?>> {
        val query = jooq.query(namedSql(sql, values.asList()))
        return query.sql to query.bindValues
    }

    private fun refused(sql: String, vararg values: Pair<String, Any?>): String =
        assertThrows(IllegalArgumentException::class.java, { sent(sql, *values) }, sql).message.orEmpty()

    @Test
    fun valuesAreBoundInTheOrderOfTheirPlaceholdersHoweverTheyAreGiven() {
        val expected = "UPDATE t SET a = ?, b = ? WHERE id = ?" to listOf("A", "B", 7)
        assertEquals(expected, sent("UPDATE t SET a = :a, b = :b WHERE id = :id", "id" to 7, "b" to "B", "a" to "A"))
    }

    @Test
    fun aRepeatedNameIsBoundAtEveryPlaceAndNullStaysAValue() {
        assertEquals("SELECT ?::date, ?, ?::date" to listOf("x", null, "x"), sent("SELECT :day::date, :note, :day::date", "day" to "x", "note" to null))
    }

    @Test
    fun theStatementIsTheSameAsWithPositionalBinds() {
        val id = UUID.randomUUID()
        val positional = jooq.query("SELECT ?::uuid, ?, ? = ANY(?::text[])", id, null, "a", arrayOf("a", "b"))
        val named = jooq.query(namedSql("SELECT :id::uuid, :none, :one = ANY(:all::text[])",
            listOf("id" to id, "none" to null, "one" to "a", "all" to arrayOf("a", "b"))))
        assertEquals(positional.sql, named.sql)
        assertEquals(positional.params.values.map { it.dataType }, named.params.values.map { it.dataType })
    }

    @Test
    fun aNameThatStartsWithAnotherNameIsItsOwn() {
        assertEquals("SELECT ?, ?" to listOf(1, 2), sent("SELECT :start, :startTime", "start" to 1, "startTime" to 2))
    }

    @Test
    fun castsAreNoPlaceholders() {
        assertEquals("SELECT a::text, ?::int::text, 1::int" to listOf(1), sent("SELECT a::text, :n::int::text, 1::int", "n" to 1))
        assertEquals("SELECT a::n" to emptyList<Any?>(), sent("SELECT a::n"))
    }

    @Test
    fun nothingInsideLiteralsIdentifiersAndCommentsCounts() {
        for (text in listOf(
            "':n ? {0} \$\$ // /* --'", "'it''s :n ?'", "''", "''':n?'''", "'\\'", "'a' || ':n' || 'e'",
            "\":n ?\"", "\"a\"\":n?\"", "\"it's :n\"",
            "1 -- it's :n ? \"\n", "1 -- :n ?\r", "1 /* it's :n ? \" */", "1 /* :n\n ? */",
        )) {
            assertEquals("SELECT $text, ?" to listOf(5), sent("SELECT $text, :n", "n" to 5))
            // A name that stands only there is a value nobody uses.
            assertTrue("n" in refused("SELECT $text", "n" to 5), text)
        }
        assertEquals("SELECT ? -- :n ?" to listOf(5), sent("SELECT :n -- :n ?", "n" to 5))
    }

    @Test
    fun arraySlicesKeepTheirColon() {
        // jOOQ reads `:n` and `:2` as placeholders of its own; the added space stops it and means the same to PostgreSQL.
        assertEquals("SELECT a[1: 2], a[b.x: n], a[f(1): 2], a[2:], a[: 2], ?" to listOf(9),
            sent("SELECT a[1:2], a[b.x:n], a[f(1):2], a[2:], a[: 2], :n", "n" to 9))
        assertEquals("SELECT a[?: ?], a[?], a[1::int]" to listOf(1, 2, 1), sent("SELECT a[:lo: :hi], a[:lo], a[1::int]", "lo" to 1, "hi" to 2))
        assertTrue("n" in refused("SELECT a[1:n]", "n" to 2))
    }

    @Test
    fun missingUnusedAndDuplicateValuesAreRefused() {
        assertTrue(":b" in refused("SELECT :a, :b", "a" to 1))
        assertTrue("[b]" in refused("SELECT :a", "a" to 1, "b" to 2))
        assertTrue("twice" in refused("SELECT :a", "a" to 1, "a" to 1))
        assertTrue(":a" in refused("SELECT :a"))
        assertTrue("A" in refused("SELECT :a, :A", "a" to 1))
    }

    @Test
    fun aPositionalPlaceholderIsRefusedAlsoAsAnOperator() {
        for (sql in listOf("SELECT :a, ?", "SELECT ?, :a", "SELECT :a, x ?| y", "SELECT :a, x ?? y", "SELECT :a WHERE ' ' = ?")) {
            assertTrue("?" in refused(sql, "a" to 1), sql)
        }
        refused("SELECT ?")
    }

    @Test
    fun whatJooqAndPostgresReadDifferentlyIsRefused() {
        for (text in listOf(
            // Unterminated.
            "'x", "\"x", "/* x",
            // Backslash escapes, dollar quotes and numbered parameters, jOOQ templates, its extra comment sign, nested comments.
            "E'\\' :a '", "e'x'", "date'x'", "\$\$ :a \$\$", "\$t\$ :a \$t\$", "\$1", "{0}", "{a}", "{d 'x'}", "1 // 2",
            "/* /* */ */", "/*/ :a /*/", "/* x */*",
            // jOOQ would read `?-`, `?|` and the like as operators and bind nothing.
            ":a-1", ":a||'x'", ":a&1", ":a@>b", ":a<1", ":a#1", ":a~'x'",
            // Not a name, or not separated.
            ":1", ":_a", ":a_b", ":a\u00e9", ":a\$b", ":a:a", "x:a", "(x):a",
        )) refused("SELECT :a, $text", "a" to 1)
        assertEquals("SELECT ? - 1, ?<>?, ?>?, (?)" to List(6) { 1 }, sent("SELECT :a - 1, :a<>:a, :a>:a, (:a)", "a" to 1))
    }

    @Test
    fun aValueNeverBecomesPartOfTheText() {
        for (value in listOf("'; DROP TABLE members; --", ":b", "?", "{0}", "\$1", "\\")) {
            assertEquals("SELECT ?, ?" to listOf(value, 2), sent("SELECT :a, :b", "a" to value, "b" to 2))
        }
        // jOOQ renders its own query parts into the statement instead of binding them.
        refused("SELECT :a", "a" to DSL.sql("now()"))
        refused("SELECT :a", "a" to DSL.field("now()"))
    }

    @Test
    fun aFragmentTakesOnlyAPlaceholder() {
        for (good in listOf("?", ":actor", ":teamId", ":a1")) assertEquals(good, checkedPlaceholder(good))
        for (bad in listOf("", "actor", ":", "::a", ":a b", ":a)", ":a OR TRUE", "?::uuid", "??", " ?", "?\n", ":a\n", ":a-1", "'x'", "1", ":A", ":a_b")) {
            assertThrows(IllegalArgumentException::class.java, { checkedPlaceholder(bad) }, bad)
        }
    }

    @Test
    fun postgresGetsNullsArraysUuidsAndRepeatedNamesAsWithPositionalBinds() {
        val url = System.getenv("DB_URL")
        assumeTrue(!url.isNullOrBlank(), "Requires PostgreSQL")
        HikariDataSource(HikariConfig().apply {
            jdbcUrl = url
            username = requireNotNull(System.getenv("DB_USER"))
            password = requireNotNull(System.getenv("DB_PASSWORD"))
            maximumPoolSize = 1
        }).use { source ->
            val db = DSL.using(source, SQLDialect.POSTGRES)
            db.execute("CREATE TEMPORARY TABLE named_sql (id uuid, note text, day date, amount int, tags text[])")
            val id = UUID.randomUUID()
            val other = UUID.randomUUID()
            val insert = """INSERT INTO named_sql (id, note, day, amount, tags) -- it's :one ?
                VALUES (:id, :note, :day::date, :amount, :tags::text[]), (:other, ':note', :day::date, :none::int, NULL)"""
            assertEquals(2, db.executeNamed(insert, "id" to id, "other" to other, "note" to null, "day" to "2026-12-22",
                "amount" to 5, "none" to null, "tags" to arrayOf("a", "b", "c")))

            val row = requireNotNull(db.fetchOneNamed(
                """SELECT note, day::text, amount, tags[1:2]::text AS first_two, tags[:from: :to]::text AS last_two
                   FROM named_sql WHERE id = :id AND (:id = :id) AND id = ANY(:ids::uuid[]) AND (:note::text IS NULL OR note = :note)""",
                "id" to id, "ids" to arrayOf(id, other), "note" to null, "from" to 2, "to" to 3))
            assertNull(row.get("note"))
            assertEquals(listOf<Any?>("2026-12-22", 5, "{a,b}", "{b,c}"), listOf("day", "amount", "first_two", "last_two").map(row::get))

            val rows = db.fetchNamed("SELECT id, note, amount FROM named_sql WHERE id = ANY(:ids::uuid[]) AND amount IS NOT DISTINCT FROM :amount::int",
                "ids" to arrayOf(id.toString(), other.toString()), "amount" to null)
            assertEquals(listOf(listOf(other, ":note", null)), rows.map { it.intoList() })
            assertNull(db.fetchOneNamed("SELECT 1 FROM named_sql WHERE id = :id", "id" to UUID.randomUUID()))
        }
    }
}
