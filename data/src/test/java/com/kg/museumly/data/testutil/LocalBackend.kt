package com.kg.museumly.data.testutil

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer

/** Routes the production Retrofit services to the local server only. */
fun localClientFor(server: MockWebServer): OkHttpClient {
    return OkHttpClient.Builder().addInterceptor { chain ->
        val target: HttpUrl = server.url(chain.request().url.encodedPath)
        chain.proceed(chain.request().newBuilder().url(target).build())
    }.build()
}

/** An error in the backend's format, as MockWebServer sends it. */
fun problemResponse(status: Int, code: String): MockResponse {
    return MockResponse().setResponseCode(status).setBody("""{"status":$status,"code":"$code"}""")
}
