package io.github.jackwener.dsh.core.data

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet

/** Minimal SupportSQLiteDatabase over sqlite-jdbc for units that exercise migration callbacks (SearchIndex.backfill). */
fun JdbcSupportDb(c: Connection): SupportSQLiteDatabase = Proxy.newProxyInstance(
    SupportSQLiteDatabase::class.java.classLoader, arrayOf(SupportSQLiteDatabase::class.java)
) { _, method, args ->
    when (method.name) {
        "compileStatement" -> statement(c.prepareStatement(args[0] as String))
        "query" -> cursor(c.createStatement().executeQuery(args?.get(0) as String))
        else -> throw UnsupportedOperationException("JdbcSupportDb: ${method.name}")
    }
} as SupportSQLiteDatabase

private fun statement(ps: PreparedStatement): SupportSQLiteStatement = Proxy.newProxyInstance(
    SupportSQLiteStatement::class.java.classLoader, arrayOf(SupportSQLiteStatement::class.java)
) { _, method, args ->
    when (method.name) {
        "bindString" -> { ps.setString(args[0] as Int, args[1] as String?); ps }
        "bindLong" -> { ps.setLong(args[0] as Int, args[1] as Long); ps }
        "clearBindings" -> { ps.clearParameters(); ps }
        "executeInsert" -> { ps.executeUpdate(); 1L }
        "close" -> { ps.close(); null }
        else -> throw UnsupportedOperationException("JdbcSupportDb statement: ${method.name}")
    }
} as SupportSQLiteStatement

private fun cursor(rs: ResultSet): Cursor = Proxy.newProxyInstance(
    Cursor::class.java.classLoader, arrayOf(Cursor::class.java)
) { _, method, args ->
    when (method.name) {
        "moveToNext" -> rs.next()
        "getString" -> rs.getString((args[0] as Int) + 1)
        "getLong" -> rs.getLong((args[0] as Int) + 1)
        "getInt" -> rs.getInt((args[0] as Int) + 1)
        "close" -> { val st = rs.statement; rs.close(); st.close() }
        else -> throw UnsupportedOperationException("JdbcSupportDb cursor: ${method.name}")
    }
} as Cursor
