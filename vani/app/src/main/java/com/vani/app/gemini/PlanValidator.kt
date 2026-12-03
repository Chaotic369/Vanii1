package com.vani.app.gemini

import com.vani.app.data.*
import com.vani.app.data.Target

sealed interface PlanResult {
    data class Ok(val steps: List<Step>) : PlanResult
    data class Invalid(val errors: List<String>) : PlanResult
}

object PlanValidator {
    private val dirs = setOf("up", "down", "left", "right")
    private const val MAX_STEPS = 40

    fun validate(plan: Plan, installed: Set<String>): PlanResult {
        val errors = mutableListOf<String>()
        if (plan.steps.isEmpty()) errors += "The plan has no steps."
        if (plan.steps.size > MAX_STEPS) errors += "The plan has more than $MAX_STEPS steps."
        val steps = plan.steps.mapIndexedNotNull { i, p ->
            val n = i + 1
            val type = runCatching { StepType.valueOf(p.type.trim().uppercase().replace(Regex("[\\s-]+"), "_").replace(Regex("[^A-Z_]"), "")) }.getOrNull()
            if (type == null) { errors += "Step $n: unknown type \"${p.type}\"."; return@mapIndexedNotNull null }
            val target = Target(viewId = p.viewId?.takeIf { it.isNotBlank() }, text = p.text?.takeIf { it.isNotBlank() }, contentDesc = p.contentDesc?.takeIf { it.isNotBlank() })
            val hasTarget = target.viewId != null || target.text != null || target.contentDesc != null
            when (type) {
                StepType.LAUNCH -> {
                    val pkg = p.packageName ?: p.value
                    if (pkg.isNullOrBlank()) errors += "Step $n: LAUNCH needs packageName."
                    else if (pkg !in installed) errors += "Step $n: $pkg is not an app Vani knows about."
                    Step(type, value = pkg)
                }
                StepType.TAP, StepType.LONG_PRESS -> { if (!hasTarget) errors += "Step $n: ${type.name} needs a target."; Step(type, target) }
                StepType.SET_TEXT -> {
                    if (p.value == null) errors += "Step $n: SET_TEXT needs value."
                    Step(type, target, p.value)
                }
                StepType.SCROLL, StepType.SWIPE -> {
                                    val d = p.value?.lowercase()?.replace(Regex("[^a-z]"), "")
                                    if (d !in dirs) errors += "Step $n: direction must be up, down, left or right."
                                    Step(type, value = d)
                                }
                StepType.BACK -> Step(type)
                StepType.SUBMIT -> Step(type)
                StepType.OPEN_URL -> { if (p.value.isNullOrBlank()) errors += "Step $n: OPEN_URL needs value (the address)."; Step(type, value = p.value) }
                StepType.WEB_SEARCH -> { if (p.value.isNullOrBlank()) errors += "Step $n: WEB_SEARCH needs value (the query)."; Step(type, value = p.value) }
                StepType.WAIT -> { if (p.value?.toLongOrNull()?.let { it in 0..60_000 } != true) errors += "Step $n: WAIT needs 0-60000 ms."; Step(type, value = p.value) }
            }
        }
        return if (errors.isEmpty()) PlanResult.Ok(steps) else PlanResult.Invalid(errors)
    }
}
