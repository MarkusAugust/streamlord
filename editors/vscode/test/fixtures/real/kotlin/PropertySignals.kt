import kotlinx.html.*
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import no.sobernetics.streamlord.html.*

// Signals named by the property the server reads them into: declared for the page, refused where the codec renames.
@Serializable
data class QuestAddress(val city: String = "")

@Serializable
data class QuestSignals(
    val title: String = "",
    val reward: Int = 0,
    val open: Boolean = false,
    val address: QuestAddress = QuestAddress(),
    @SerialName("page_no") val page: Int = 0,
)

fun FlowContent.quest() {
    div {
        dataSignals(QuestSignals::reward, "0")
        input { dataBind(QuestSignals::title) }
        input { dataBind(QuestSignals::address then QuestAddress::city) }
        input { dataBind(QuestSignals::page) }
        span { dataText("${signal(QuestSignals::reward)} * 2") }
        button {
            dataOnClick(statements(set(QuestSignals::title, "Ride out"), increment(QuestSignals::reward), toggle(QuestSignals::open)))
            +"Ride out"
        }
    }
}
