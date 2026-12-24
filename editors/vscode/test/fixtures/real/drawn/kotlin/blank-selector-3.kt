import no.sobernetics.streamlord.core.port.driving.DatastarStream
suspend fun DatastarStream.f() = removeElements(selector = "")
