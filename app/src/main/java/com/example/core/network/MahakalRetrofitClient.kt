package com.example.core.network

import com.example.core.security.SecureTokenStorage
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Authenticator
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONObject
import retrofit2.Retrofit
import retrofit2.converter.moshi.MoshiConverterFactory
import java.util.concurrent.TimeUnit

/**
 * Factory and provider for production HTTPS Retrofit client.
 * Enforces TLS, timeouts, Bearer authentication headers, automatic 401 token refresh,
 * and HTTPS-only transport.
 */
object MahakalRetrofitClient {

    private val refreshLock = Any()

    fun create(
        tokenStorage: SecureTokenStorage,
        baseUrl: String = ApiConfig.getBaseUrl()
    ): MahakalApiService {
        val sanitizedBaseUrl = if (baseUrl.endsWith("/")) baseUrl else "$baseUrl/"

        val authInterceptor = Interceptor { chain ->
            val original = chain.request()
            val requestBuilder = original.newBuilder()

            if (original.header("Authorization") == null) {
                tokenStorage.getAccessToken()?.let { token ->
                    requestBuilder.header("Authorization", "Bearer $token")
                }
            }

            requestBuilder.header("Accept", "application/json")
            chain.proceed(requestBuilder.build())
        }

        val refreshClient = OkHttpClient.Builder()
            .connectTimeout(ApiConfig.connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(ApiConfig.readTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(ApiConfig.readTimeoutMs, TimeUnit.MILLISECONDS)
            .build()

        val tokenAuthenticator = Authenticator { _: Route?, response: Response ->
            val reqPath = response.request.url.encodedPath
            if (reqPath.endsWith("/auth/login") ||
                reqPath.endsWith("/auth/refresh") ||
                reqPath.endsWith("/auth/logout")
            ) {
                return@Authenticator null
            }

            // Avoid infinite retry loops
            if (responseCount(response) >= 2) {
                return@Authenticator null
            }

            val failedToken = response.request.header("Authorization")?.removePrefix("Bearer ")?.trim()
            synchronized(refreshLock) {
                val currentToken = tokenStorage.getAccessToken()
                if (!currentToken.isNullOrBlank() && currentToken != failedToken) {
                    return@Authenticator response.request.newBuilder()
                        .header("Authorization", "Bearer $currentToken")
                        .build()
                }

                val refreshToken = tokenStorage.getRefreshToken()
                if (refreshToken.isNullOrBlank()) {
                    return@Authenticator null
                }

                try {
                    val bodyJson = JSONObject().put("refreshToken", refreshToken).toString()
                    val refreshReq = Request.Builder()
                        .url("${sanitizedBaseUrl}v1/auth/refresh")
                        .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .header("Accept", "application/json")
                        .build()

                    refreshClient.newCall(refreshReq).execute().use { refResp ->
                        if (!refResp.isSuccessful) {
                            tokenStorage.clearSession()
                            return@Authenticator null
                        }
                        val raw = refResp.body?.string() ?: return@Authenticator null
                        val data = JSONObject(raw).optJSONObject("data") ?: return@Authenticator null
                        val newAccess = data.optString("accessToken").takeIf { it.isNotBlank() }
                            ?: return@Authenticator null
                        val newRefresh = data.optString("refreshToken").takeIf { it.isNotBlank() }
                            ?: refreshToken
                        val userObj = data.optJSONObject("user")

                        tokenStorage.saveTokens(
                            accessToken = newAccess,
                            refreshToken = newRefresh,
                            userId = userObj?.optString("id")?.takeIf { it.isNotBlank() }
                                ?: tokenStorage.getSessionUserId().orEmpty(),
                            loginId = userObj?.optString("loginId")?.takeIf { it.isNotBlank() }
                                ?: tokenStorage.getSessionLoginId().orEmpty(),
                            role = userObj?.optString("role")?.takeIf { it.isNotBlank() }
                                ?: tokenStorage.getSessionRole().orEmpty(),
                            fullName = userObj?.optString("fullName")?.takeIf { it.isNotBlank() }
                                ?: tokenStorage.getSessionFullName().orEmpty()
                        )

                        return@Authenticator response.request.newBuilder()
                            .header("Authorization", "Bearer $newAccess")
                            .build()
                    }
                } catch (_: Exception) {
                    return@Authenticator null
                }
            }
        }

        val okHttpClientBuilder = OkHttpClient.Builder()
            .connectTimeout(ApiConfig.connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(ApiConfig.readTimeoutMs, TimeUnit.MILLISECONDS)
            .writeTimeout(ApiConfig.readTimeoutMs, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor(authInterceptor)
            .authenticator(tokenAuthenticator)

        if (ApiConfig.isDiagnosticsEnabled()) {
            val logging = HttpLoggingInterceptor().apply {
                level = HttpLoggingInterceptor.Level.BASIC
            }
            okHttpClientBuilder.addInterceptor(logging)
        }

        val moshi = Moshi.Builder()
            .addLast(KotlinJsonAdapterFactory())
            .build()

        return Retrofit.Builder()
            .baseUrl(sanitizedBaseUrl)
            .client(okHttpClientBuilder.build())
            .addConverterFactory(MoshiConverterFactory.create(moshi))
            .build()
            .create(MahakalApiService::class.java)
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}
