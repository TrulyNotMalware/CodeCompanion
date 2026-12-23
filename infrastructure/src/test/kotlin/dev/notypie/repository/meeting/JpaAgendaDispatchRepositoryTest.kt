package dev.notypie.repository.meeting

import io.kotest.core.extensions.ApplyExtension
import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.extensions.spring.SpringExtension
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase
import java.time.LocalDate

private const val MARIADB_MODE_H2_URL =
    "jdbc:h2:mem:agenda_dispatch_mariadb;MODE=MariaDB;DB_CLOSE_DELAY=-1;DB_CLOSE_ON_EXIT=false"

@DataJpaTest(properties = ["spring.datasource.url=$MARIADB_MODE_H2_URL"])
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ApplyExtension(extensions = [SpringExtension::class])
class JpaAgendaDispatchRepositoryTest
    @Autowired
    constructor(
        private val repository: JpaAgendaDispatchRepository,
    ) : BehaviorSpec({
            afterSpec { repository.deleteAll() }

            given("agenda_dispatch claimAgenda, keyed by agenda_date") {
                val date = LocalDate.of(2026, 7, 14)

                `when`("two instances claim the same date and one claims the next day") {
                    val first = repository.claimAgenda(date = date)
                    val second = repository.claimAgenda(date = date)
                    val nextDay = repository.claimAgenda(date = date.plusDays(1))

                    then("exactly one claim per date wins") {
                        first shouldBe 1
                        second shouldBe 0
                        nextDay shouldBe 1
                        repository.findAll().map { it.agendaDate } shouldContainExactlyInAnyOrder
                            listOf(date, date.plusDays(1))
                    }
                }
            }
        })
