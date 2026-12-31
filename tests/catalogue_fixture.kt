// Offline fixture. The test runner inserts the provider methods unchanged.
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

object SystemClock {
    var now = 0L
    fun elapsedRealtime() = now
}
class Response(val text: String) {
    val headers = emptyMap<String, String>()
}
class FakeHttp {
    val calls = mutableListOf<String>()
    var reply: (String) -> String = { error("Unexpected request") }
    suspend fun get(url: String, headers: Map<String, String>, timeout: Long): Response {
        check(timeout in 1..20)
        calls.add(url)
        delay(2)
        return Response(reply(url))
    }
}
class SearchResponse(val name: String) { var posterUrl: String? = null }
enum class TvType { AsianDrama }
class Fixture {
    val app = FakeHttp()
    val USER_AGENT = "fixture"
    val MOVIM_UA = USER_AGENT
    val BASE_URL = "fixture"
    val API_KEY = "fixture"
    val RTDB_BASE = "fixture"
    val API_HOST = "fixture"
    val BACKEND_URL = "fixture"
    fun getHeaders() = emptyMap<String, String>()
    fun decryptBody(header: String?, body: String) = body
    fun parseDocToSearchResponse(doc: JSONObject): SearchResponse? = SearchResponse(doc.getString("name"))
    fun newTvSeriesSearchResponse(title: String, url: String, type: TvType, init: SearchResponse.() -> Unit) =
        SearchResponse(title).apply(init)

    // PROVIDER
    suspend fun test() = coroutineScope {
        // ASSERTIONS
    }
}
fun main() = runBlocking { Fixture().test(); Unit }
