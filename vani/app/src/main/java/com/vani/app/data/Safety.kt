package com.vani.app.data

object Safety {
    private val words = listOf("delete", "remove", "send", "pay", "purchase", "buy", "uninstall", "clear data", "clear storage", "transfer")

    fun riskyWords(name: String, steps: List<Step>): List<String> {
        val hay = (listOf(name) + steps.flatMap { listOfNotNull(it.value, it.target?.text, it.target?.contentDesc) }).joinToString(" ").lowercase()
        return words.filter { w -> Regex("\\b" + Regex.escape(w)).containsMatchIn(hay) }
    }
    fun isRisky(name: String, steps: List<Step>) = riskyWords(name, steps).isNotEmpty()
}
