package integration

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json
import okhttp3.Dns
import org.apache.tika.Tika
import org.junit.jupiter.api.BeforeAll
import java.net.InetAddress

abstract class BaseIntegrationTest {
    companion object {
        private val deployment by lazy { KoniferIntegrationFixture().also { it.start() } }

        @JvmStatic
        @BeforeAll
        fun beforeAll() {
            deployment
        }
    }

    protected val client = deployment.createClient()

    protected val httpClient =
        HttpClient(OkHttp) {
            engine {
                // Needed for redirects
                dns =
                    Dns { hostname ->
                        if (hostname == "garage") {
                            InetAddress
                                .getAllByName(deployment.garage.host)
                                .toList()
                        } else {
                            Dns.SYSTEM.lookup(hostname)
                        }
                    }
            }
            install(ContentNegotiation) {
                json(
                    Json {
                        ignoreUnknownKeys = true
                        explicitNulls = false
                    },
                )
            }
            defaultRequest {
                url(deployment.baseUrl)
            }
        }

    protected val tika = Tika()
}
