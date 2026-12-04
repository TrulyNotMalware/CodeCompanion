package dev.notypie.application.service.standup

import dev.notypie.domain.command.EventQueue
import dev.notypie.domain.command.entity.event.CommandEvent
import dev.notypie.domain.command.entity.event.EventPayload
import dev.notypie.domain.command.entity.event.EventPublisher
import dev.notypie.impl.command.event.OutboundMessageEnqueuedPayload
import dev.notypie.repository.outbox.CodecOutboundMessagePort
import dev.notypie.repository.outbox.MessageOutboxRepository
import dev.notypie.repository.outbox.OutboundMessagePort
import dev.notypie.repository.outbox.schema.OutboxMessage
import dev.notypie.repository.standup.JpaRoutineRepository
import dev.notypie.repository.standup.JpaSessionDispatchRepository
import dev.notypie.repository.standup.JpaStandupSessionRepository
import dev.notypie.repository.standup.StandupRepository
import dev.notypie.repository.standup.StandupRepositoryImpl
import dev.notypie.repository.standup.schema.StandupSessionSchema
import jakarta.persistence.EntityManagerFactory
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.context.annotation.Bean
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType
import org.springframework.orm.jpa.JpaTransactionManager
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter
import org.springframework.transaction.annotation.EnableTransactionManagement
import javax.sql.DataSource

@EnableTransactionManagement
@EnableJpaRepositories(basePackageClasses = [MessageOutboxRepository::class, StandupRepository::class])
class StandupOutboxJpaTestConfiguration {
    @Bean
    fun dataSource(): DataSource =
        EmbeddedDatabaseBuilder().setType(EmbeddedDatabaseType.H2).generateUniqueName(true).build()

    @Bean
    fun entityManagerFactory(dataSource: DataSource): LocalContainerEntityManagerFactoryBean =
        LocalContainerEntityManagerFactoryBean().apply {
            setDataSource(dataSource)
            setPackagesToScan(OutboxMessage::class.java.packageName, StandupSessionSchema::class.java.packageName)
            jpaVendorAdapter = HibernateJpaVendorAdapter().apply { setGenerateDdl(true) }
        }

    @Bean
    fun transactionManager(entityManagerFactory: EntityManagerFactory): JpaTransactionManager =
        JpaTransactionManager(entityManagerFactory)

    @Bean
    fun jdbcTemplate(dataSource: DataSource): JdbcTemplate = JdbcTemplate(dataSource)

    @Bean
    fun standupRepository(
        jpaRoutineRepository: JpaRoutineRepository,
        jpaStandupSessionRepository: JpaStandupSessionRepository,
        jpaSessionDispatchRepository: JpaSessionDispatchRepository,
    ): StandupRepository =
        StandupRepositoryImpl(
            jpaRoutineRepository = jpaRoutineRepository,
            jpaStandupSessionRepository = jpaStandupSessionRepository,
            jpaSessionDispatchRepository = jpaSessionDispatchRepository,
        )
}

class OutboxWritingEventPublisher(
    private val outboxRepository: MessageOutboxRepository,
    private val outboundMessagePort: OutboundMessagePort = CodecOutboundMessagePort(),
) : EventPublisher {
    override fun publishEvent(events: EventQueue<CommandEvent<EventPayload>>) =
        events.forEach { event ->
            val payload = event.payload as OutboundMessageEnqueuedPayload
            outboxRepository.save(
                outboundMessagePort.toRow(
                    message = payload.message,
                    basicInfo = payload.basicInfo,
                    continuation = payload.continuation,
                ),
            )
        }
}

fun createStandupOutboxJpaContext(): AnnotationConfigApplicationContext =
    AnnotationConfigApplicationContext(StandupOutboxJpaTestConfiguration::class.java)
