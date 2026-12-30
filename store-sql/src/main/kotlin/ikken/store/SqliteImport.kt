package ikken.store

import io.paoloconte.itsok.Error
import io.paoloconte.itsok.ItsError
import io.paoloconte.itsok.Ok
import io.paoloconte.itsok.Result
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.jdbc.SchemaUtils
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import java.nio.file.Files
import java.nio.file.Path

sealed interface ImportError : ItsError<ImportError> {
    val message: String

    data class NoSuchFile(val file: Path) : ImportError {
        override val message get() = "There is no SQLite store at $file"
    }

    data class TargetNotEmpty(val table: String) : ImportError {
        override val message get() = "The target store is not empty (table $table has rows); import into an empty database"
    }
}

private const val BATCH = 500

/**
 * Copies every row of the SQLite store at [file] into [target], an empty store (ADR 0026). The file is migrated to the
 * current schema first, as a start of this version would do, so both sides have the same tables. The copy is one
 * transaction on the target: it lands whole or not at all. Secrets are copied as they are, still encrypted with the
 * master key, so the target must be run with the same key.
 *
 * Returns the number of rows copied per table.
 */
fun importSqlite(file: Path, target: SqlStore): Result<Map<String, Long>, ImportError> {
    if (!Files.isRegularFile(file)) return Error(ImportError.NoSuchFile(file))
    val source = SqlStore.openSqlite(file)
    val tables = SchemaUtils.sortTablesByReferences(allTables.toList())
    return transaction(target.database) {
        tables.firstOrNull { it.selectAll().count() > 0 }?.let { return@transaction Error(ImportError.TargetNotEmpty(it.tableName)) }
        transaction(source.database) {
            tables.associate { table ->
                var copied = 0L
                table.selectAll().asSequence().chunked(BATCH).forEach { rows ->
                    // Runs on the target: batchInsert takes the current transaction, and this block's is the source's.
                    transaction(target.database) {
                        table.batchInsert(rows, shouldReturnGeneratedValues = false) { row ->
                            @Suppress("UNCHECKED_CAST")
                            table.columns.forEach { column -> this[column as Column<Any?>] = row[column] }
                        }
                    }
                    copied += rows.size
                }
                table.tableName to copied
            }
        }.let(::Ok)
    }
}
