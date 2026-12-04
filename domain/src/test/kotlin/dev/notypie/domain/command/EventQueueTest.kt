package dev.notypie.domain.command

import io.kotest.core.spec.style.BehaviorSpec
import io.kotest.matchers.shouldBe

class EventQueueTest :
    BehaviorSpec(body = {

        given("An empty event queue") {
            val eventQueue = createDomainEventQueue()

            then("should be empty") {
                eventQueue.isEmpty() shouldBe true
                eventQueue.size shouldBe 0
            }

            `when`("internal and external events are offered") {
                eventQueue.offer(event = createInternalTestEvent())
                eventQueue.offer(event = createExternalTestEvent())

                then("the queue holds both in offer order") {
                    eventQueue.isEmpty() shouldBe false
                    eventQueue.size shouldBe 2
                    eventQueue.map { it.name } shouldBe listOf(INTERNAL_EVENT_NAME, EXTERNAL_EVENT_NAME)
                }
            }

            `when`("more events are offered") {
                eventQueue.offer(event = createInternalTestEvent(name = "e1"))
                eventQueue.offer(event = createInternalTestEvent(name = "e2"))

                then("iteration keeps the offer order") {
                    eventQueue.map { it.name } shouldBe listOf(INTERNAL_EVENT_NAME, EXTERNAL_EVENT_NAME, "e1", "e2")
                }
            }
        }
    })
