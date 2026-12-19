import kotlinx.html.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import no.sobernetics.streamlord.html.*

// Signals named by the property the server reads them into: declared for the page, refused where the codec renames.
@Serializable
data class QuestAddress(val city: String = "")

@Serializable
data class QuestSignals(
    val questTitle: String = "",
    val questReward: Int = 0,
    val questOpen: Boolean = false,
    val questAddress: QuestAddress = QuestAddress(),
    @SerialName("page_no") val questPage: Int = 0,
)

fun FlowContent.quest() {
    div {
        dataSignals(QuestSignals::questReward, "0")
        input { dataBind(QuestSignals::questTitle) }
        input { dataBind(QuestSignals::questAddress then QuestAddress::city) }
        input { dataBind(QuestSignals::questPage) }
        span { dataText("${signal(QuestSignals::questReward)} * 2") }
        button {
            dataOnClick(statements(set(QuestSignals::questTitle, "Ride out"), increment(QuestSignals::questReward), toggle(QuestSignals::questOpen)))
            +"Ride out"
        }
    }
}
