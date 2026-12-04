package dev.notypie.domain.command

import dev.notypie.domain.command.entity.event.CommandEvent
import dev.notypie.domain.command.entity.event.EventPayload

interface EventQueue<T : CommandEvent<EventPayload>> : Iterable<T> {
    fun offer(event: T)

    fun isEmpty(): Boolean

    val size: Int
}

class DefaultEventQueue<T : CommandEvent<EventPayload>>(
    private val eventQueue: ArrayDeque<T> = ArrayDeque(),
) : EventQueue<T> {
    override fun iterator(): Iterator<T> = eventQueue.iterator()

    override fun offer(event: T) {
        eventQueue.addLast(event)
    }

    override fun isEmpty(): Boolean = eventQueue.isEmpty()

    override val size: Int
        get() = eventQueue.size
}
