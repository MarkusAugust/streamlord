import kotlinx.html.*
import no.sobernetics.streamlord.html.*

// An expression joined from literals with +: read as one, each finding, colour and completion in its own literal.
fun FORM.order() {
    attributes["data-on:datastar-fetch"] =
        "evt.detail.el === el && ['error', 'retries-failed'].includes(evt.detail.type) && " +
        "!el.querySelector('[aria-invalid=true]') && " +
        "(document.getElementById('order-errors').hidden = true)"
    attributes["data-on:click"] =
        "${'$'}questReward > 0 && " +
        "@pots('/quests')"
    button { dataOnClick("${'$'}questReward = 1; " + "@get('/more')") }
    button { dataOnClick($$"$questReward > 0 && " + "@post('/quests')") }
    button {
        dataOnClick(
            $$"$questReward > 0 && " +
                "@post('/quests')",
        )
    }
}
