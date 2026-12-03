package com.vani.app.assistant

import com.vani.app.data.*

sealed interface LocalIntent {
    data class RunAction(val action: ActionDef, val inputs: Map<String, String>) : LocalIntent
    data class NeedInputs(val action: ActionDef, val known: Map<String, String>, val missing: List<String>) : LocalIntent
    data class OpenApp(val app: AppDef) : LocalIntent
    /** "message <contact> <text>": [rest] still holds contact + text together; the Controller splits it using the phone's contacts. */
    data class Message(val packageName: String, val rest: String) : LocalIntent
    data class CallContact(val alias: ContactAlias) : LocalIntent
        /** "send photo to <contact>": [kind] is photo/video/screenshot..., [rest] is the contact name. */
        data class SendMedia(val kind: String, val rest: String) : LocalIntent
        /** "email <name or address> <text>". */
        data class Email(val rest: String) : LocalIntent
    data class NeedsSetup(val action: ActionDef) : LocalIntent
    data object None : LocalIntent
}

/** Local, AI-free matching: saved actions, "open <app>", and contact shortcuts. */
class IntentMatcher(
    private val apps: List<AppDef>, private val actions: List<ActionDef>, private val aliases: List<ContactAlias>,
) {
    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}\\{\\} ]"), " ").replace(Regex("\\s+"), " ").trim()
    /** Same cleanup as [norm] but keeps the user's capitalisation, so extracted inputs (names, message text) stay as typed. */
    private fun normKeep(s: String) = s.replace(Regex("[^\\p{L}\\p{N}\\{\\} ]"), " ").replace(Regex("\\s+"), " ").trim()
    private val fillers = Regex("^(vani|hey vani|ok vani|please|can you|could you)\\s+")
    private val rawFillers = Regex("""^(?:(?:hey |ok )?vani[,\s]+)?(?:(?:please|can you|could you)\s+)*""", RegexOption.IGNORE_CASE)
    private val messageRx = Regex("""^(?:(?:open|launch|start)\s+(\w+)\s+(?:and\s+)?)?(?:send\s+(?:(?:a\s+)?(?:message|msg|text)\s+)?(?:to\s+)?|(?:message|msg|text|whatsapp)\s+(?:to\s+)?)(.+)$""", RegexOption.IGNORE_CASE)
        private val mediaRx = Regex("""^(?:(?:open|launch|start)\s+\w+\s+(?:and\s+)?)?send\s+(?:(?:my|the|a|an|last|latest|recent|new)\s+)*(photo|picture|pic|image|video|screenshot|selfie)s?\s+(?:to\s+)?(.+)$""", RegexOption.IGNORE_CASE)
        private val emailRx = Regex("""^(?:send\s+(?:an?\s+)?)?(?:email|e-mail|mail|gmail)\s+(?:to\s+)?(.+)$""", RegexOption.IGNORE_CASE)

    fun match(raw: String): LocalIntent {
        var c = norm(raw)
        val c0Len = c.length
        val keepFull = normKeep(raw)
        while (fillers.containsMatchIn(c)) c = c.replace(fillers, "")
        if (c.isBlank()) return LocalIntent.None
        // original-case twin of c (only a prefix was removed, so it is the same-length suffix)
        val cKeep = if (keepFull.length == c0Len) keepFull.takeLast(c.length) else c

        // 1. contact shortcuts: "call mom"
        Regex("^(call|phone|ring)\\s+(.+)$").find(c)?.let { m ->
            val who = m.groupValues[2]
            val hit = aliases.firstOrNull { norm(it.alias) == who } ?: aliases.firstOrNull { norm(it.contactName) == who }
            if (hit != null) return LocalIntent.CallContact(hit)
        }
        // 2. saved actions: phrase or "<name> [on|in <app>]", extracting {inputs} from the remainder
        var best: Triple<ActionDef, Map<String, String>, Int>? = null
        for (a in actions) {
            val app = apps.firstOrNull { it.packageName == a.packageName }
            for (phrase in listOf(a.name) + a.phrases) {
                val p = norm(phrase)
                if (p.isBlank()) continue
                val (ok, inputs) = matchPhrase(p, c, cKeep, a, app)
                if (ok && (best == null || p.length > best.third)) best = Triple(a, inputs, p.length)
            }
        }
        best?.let { (a, known, _) ->
            if (!a.isDefined) return LocalIntent.NeedsSetup(a)
            val missing = a.inputs.filter { known[it].isNullOrBlank() }
            return if (missing.isEmpty()) LocalIntent.RunAction(a, known) else LocalIntent.NeedInputs(a, known, missing)
        }
        // 2b. built-in WhatsApp message (case of the text is kept): "message RCB hi", "open WhatsApp message RCB hi"
        val rawClean = raw.trim().replace(Regex("\\s+"), " ").replace(rawFillers, "")
        mediaRx.find(rawClean)?.let { m -> return LocalIntent.SendMedia(m.groupValues[1].lowercase(), m.groupValues[2].trim()) }
                emailRx.find(rawClean)?.let { m -> return LocalIntent.Email(m.groupValues[1].trim()) }
                messageRx.find(rawClean)?.let { m ->
                    val hint = m.groupValues[1].lowercase()
                    if (hint.isEmpty() || hint == "whatsapp" || hint == "wa") return LocalIntent.Message("com.whatsapp", m.groupValues[2].trim().replace(Regex("^(?:on\\s+)?(?:whatsapp|wa)\\s+(?:to\\s+)?", RegexOption.IGNORE_CASE), ""))
                }
        // 3. "open <app>"
        Regex("^(open|launch|start)\\s+(.+)$").find(c)?.let { m ->
            val q = m.groupValues[2]
            (apps.firstOrNull { norm(it.label) == q } ?: apps.firstOrNull { norm(it.label).startsWith(q) } ?: apps.firstOrNull { it.packageName == q })
                ?.let { return LocalIntent.OpenApp(it) }
        }
        return LocalIntent.None
    }

    private fun matchPhrase(p: String, c: String, cKeep: String, a: ActionDef, app: AppDef?): Pair<Boolean, Map<String, String>> {
        val vars = a.inputs
        if (vars.isEmpty()) {
            val suffix = app?.let { norm(it.label) }
            val ok = c == p || (suffix != null && (c == "$p on $suffix" || c == "$p in $suffix" || c == "$suffix $p"))
            return ok to emptyMap()
        }
        // Build a regex from the phrase: each {var} becomes a capture group; literal text must match.
        val parts = Regex("\\{([^}]+)\\}").split(p)
        val names = Regex("\\{([^}]+)\\}").findAll(p).map { it.groupValues[1].trim() }.toList()
        val rx = Regex("^" + parts.joinToString("(.+?)") { Regex.escape(it) } + "(?: (?:on|in) ${Regex.escape(app?.let { norm(it.label) } ?: "")})?$")
        val m = rx.find(c)
        if (m != null && names.isNotEmpty()) return true to names.indices.associate { i ->
            val g = m.groups[i + 1]!!
            names[i] to (if (cKeep.length == c.length) cKeep.substring(g.range.first, g.range.last + 1) else g.value).trim()
        }
        // action named without variables in the sentence ("send message"): match literal prefix, inputs missing
        val literal = parts.joinToString(" ").trim()
        if (literal.isNotBlank() && (c == literal || c.startsWith("$literal "))) return true to emptyMap()
        return false to emptyMap()
    }
}
