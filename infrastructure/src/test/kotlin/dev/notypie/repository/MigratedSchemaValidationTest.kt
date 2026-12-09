package dev.notypie.repository

import io.kotest.core.annotation.Condition
import io.kotest.core.annotation.EnabledIf
import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.Spec
import io.kotest.core.spec.style.StringSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import jakarta.persistence.Column
import jakarta.persistence.EntityManagerFactory
import jakarta.persistence.Table
import org.hibernate.engine.spi.SessionFactoryImplementor
import org.hibernate.persister.entity.EntityPersister
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import org.springframework.jdbc.core.JdbcTemplate
import kotlin.reflect.KClass

class MigratedSchemaConfigured : Condition {
    override fun evaluate(kclass: KClass<out Spec>): Boolean =
        !System.getenv("MIGRATED_SCHEMA_JDBC_URL").isNullOrBlank()
}

private const val REQUIRED_ON_INSERT =
    " AND IS_NULLABLE = 'NO' AND COLUMN_DEFAULT IS NULL AND EXTRA NOT LIKE '%auto_increment%'"

private data class ColumnRef(
    val table: String,
    val column: String,
) {
    override fun toString(): String = "$table.$column"
}

private data class IndexShape(
    val table: String,
    val name: String?,
    val columns: List<String>,
    val unique: Boolean,
) {
    fun isCoveredBy(actual: IndexShape): Boolean =
        table == actual.table &&
            columns == actual.columns &&
            (name == null || name.equals(other = actual.name, ignoreCase = true)) &&
            (actual.unique || !unique)
}

// Runs only against the MariaDB schema scripts/verify-migrations.sh has just built; every other run skips it.
// It reads INFORMATION_SCHEMA and writes nothing. ddl-auto=validate is not used: the scripts create CHAR(36),
// VARCHAR and TINYINT(1) columns where Hibernate would generate uuid, enum and bit, and its validator rejects
// CHAR(36) for a UUID property.
@DataJpaTest(
    properties = [
        "spring.datasource.url=\${MIGRATED_SCHEMA_JDBC_URL}",
        "spring.datasource.username=\${MIGRATED_SCHEMA_USERNAME}",
        "spring.datasource.password=\${MIGRATED_SCHEMA_PASSWORD}",
        "spring.jpa.hibernate.ddl-auto=none",
    ],
)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@EnabledIf(MigratedSchemaConfigured::class)
@ApplyExtension(extensions = [SpringExtension::class])
class MigratedSchemaValidationTest
    @Autowired
    constructor(
        private val jdbcTemplate: JdbcTemplate,
        private val entityManagerFactory: EntityManagerFactory,
    ) : StringSpec({
            fun entityPersisters(): List<EntityPersister> {
                val mappingMetamodel =
                    entityManagerFactory.unwrap(SessionFactoryImplementor::class.java).mappingMetamodel
                return entityManagerFactory.metamodel.entities.map {
                    mappingMetamodel.getEntityDescriptor(it.javaType)
                }
            }

            fun mappedColumns(): Set<ColumnRef> =
                entityPersisters()
                    .flatMap { persister ->
                        val table = persister.mappedTableDetails.tableName.lowercase()
                        val columns = mutableListOf<String>()
                        persister.identifierMapping.forEachSelectable { _, selectable ->
                            columns += selectable.selectionExpression
                        }
                        persister.forEachSelectable { _, selectable ->
                            if (!selectable.isFormula) columns += selectable.selectionExpression
                        }
                        columns.map { ColumnRef(table = table, column = it.lowercase()) }
                    }.toSet()

            fun migratedColumns(filter: String = ""): Set<ColumnRef> =
                jdbcTemplate
                    .queryForList(
                        "SELECT TABLE_NAME, COLUMN_NAME FROM INFORMATION_SCHEMA.COLUMNS " +
                            "WHERE TABLE_SCHEMA = DATABASE()$filter",
                    ).map { row ->
                        ColumnRef(
                            table = row["TABLE_NAME"].toString().lowercase(),
                            column = row["COLUMN_NAME"].toString().lowercase(),
                        )
                    }.toSet()

            fun declaredIndexes(): List<IndexShape> =
                entityPersisters().flatMap { persister ->
                    val table = persister.mappedTableDetails.tableName.lowercase()
                    val entityClass = persister.mappedClass
                    val tableAnnotation = entityClass.getAnnotation(Table::class.java)
                    val indexes =
                        tableAnnotation?.indexes.orEmpty().map { index ->
                            IndexShape(
                                table = table,
                                name = index.name,
                                columns =
                                    index.columnList.split(",").map {
                                        it.trim().substringBefore(delimiter = " ").lowercase()
                                    },
                                unique = index.unique,
                            )
                        }
                    val uniqueConstraints =
                        tableAnnotation?.uniqueConstraints.orEmpty().map { constraint ->
                            IndexShape(
                                table = table,
                                name = constraint.name,
                                columns = constraint.columnNames.map { it.lowercase() },
                                unique = true,
                            )
                        }
                    val uniqueColumns =
                        entityClass.declaredFields
                            .mapNotNull { it.getAnnotation(Column::class.java) }
                            .filter { it.unique }
                            .map {
                                IndexShape(
                                    table = table,
                                    name = null,
                                    columns = listOf(it.name.lowercase()),
                                    unique = true,
                                )
                            }
                    indexes + uniqueConstraints + uniqueColumns
                }

            fun migratedIndexes(): List<IndexShape> =
                jdbcTemplate
                    .queryForList(
                        "SELECT TABLE_NAME, INDEX_NAME, NON_UNIQUE, COLUMN_NAME FROM INFORMATION_SCHEMA.STATISTICS " +
                            "WHERE TABLE_SCHEMA = DATABASE() ORDER BY TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX",
                    ).groupBy { row -> row["TABLE_NAME"].toString() to row["INDEX_NAME"].toString() }
                    .map { (key, rows) ->
                        IndexShape(
                            table = key.first.lowercase(),
                            name = key.second,
                            columns = rows.map { it["COLUMN_NAME"].toString().lowercase() },
                            unique = (rows.first()["NON_UNIQUE"] as Number).toInt() == 0,
                        )
                    }

            "every mapped column exists in the schema the migration scripts build" {
                val mapped = mappedColumns()

                mapped.shouldNotBeEmpty()
                (mapped - migratedColumns()).shouldBeEmpty()
            }

            "every column an insert must fill there is a mapped column" {
                (migratedColumns(filter = REQUIRED_ON_INSERT) - mappedColumns()).shouldBeEmpty()
            }

            "every index and unique key the mappings declare exists there on the same columns" {
                val migrated = migratedIndexes()
                val declared = declaredIndexes()

                declared.shouldNotBeEmpty()
                declared.filterNot { index -> migrated.any { index.isCoveredBy(actual = it) } }.shouldBeEmpty()
            }
        })
