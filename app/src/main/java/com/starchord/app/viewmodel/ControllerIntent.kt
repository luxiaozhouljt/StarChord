package com.starchord.app.viewmodel

/** Kept only while Media3 connects. The actual queue always comes from the latest UI state. */
internal class ControllerIntent {
    data class Action(val key: String, val play: Boolean, val resumeOnly: Boolean)
    private var pending: Action? = null

    fun select(key: String, play: Boolean, resumeOnly: Boolean = false) {
        pending = Action(key, play, resumeOnly && (pending?.takeIf { it.key == key }?.resumeOnly ?: true))
    }

    fun toggle(key: String) = select(key, pending?.takeIf { it.key == key }?.play != true, resumeOnly = true)

    fun seek(key: String) = select(key, pending?.takeIf { it.key == key }?.play ?: false)

    fun take(current: String?): Action? {
        val action = pending
        pending = null
        return action?.takeIf { it.key == current }
    }

    fun clear() { pending = null }
}
