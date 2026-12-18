package com.kg.museumly.data.remote.museumly

import com.kg.museumly.data.local.isJwtUsable
import com.kg.museumly.data.local.readJwtSubject
import com.kg.museumly.domain.AuthTokenStoreInterface
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import javax.inject.Inject

class AuthInterceptor @Inject constructor(
    private val authTokenStore: AuthTokenStoreInterface
) : Interceptor {
    private companion object {
        // Prefixes, not "contains": a later /me/artworks/... keeps normal auth.
        val PUBLIC_PREFIXES: List<String> = listOf("/auth/", "/artwork-lists/", "/artworks/")
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original : Request = chain.request()
        val path: String = original.url.encodedPath
        // None of these need the token, so a 401 there must not sign the user out.
        if(PUBLIC_PREFIXES.any { path.startsWith(it) })
        {
            return chain.proceed(original)
        }

        val token: String? = runBlocking {
            authTokenStore.token.first()
        }
        // Check the very token used for the Bearer header. The active account
        // may have changed since Room supplied the batch or snapshot version.
        val owner = original.tag(ExpectedOwner::class.java)
        if (owner != null) {
            if (token == null || !isJwtUsable(token, System.currentTimeMillis() / 1000)) {
                throw AccountChangedException()
            }
            if (readJwtSubject(token) != owner.userId) throw AccountChangedException()
        }
        if(token == null)
        {
            return chain.proceed(original)
        }

        val authorized: Request = original.newBuilder()
            .header("Authorization" , "Bearer $token")
            .build()
        val response: Response = chain.proceed(authorized)
        if(response.code == 401)
        {
            runBlocking {
                authTokenStore.clearIf(token)
            }
        }
        return response
    }

}